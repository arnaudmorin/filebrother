package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/bcrypt"
)

// tokenStore keeps SHA-256 hashes of issued bearer tokens on disk so devices
// stay logged in across server restarts.
type tokenStore struct {
	mu      sync.Mutex
	path    string
	tokens  map[string]tokenInfo // key: hex sha256(token)
	modTime time.Time            // of the file when last read or written
}

type tokenInfo struct {
	Device  string    `json:"device"`
	Created time.Time `json:"created"`
}

func loadTokenStore(path string) (*tokenStore, error) {
	ts := &tokenStore{path: path, tokens: map[string]tokenInfo{}}
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return ts, nil
	}
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(b, &ts.tokens); err != nil {
		return nil, err
	}
	if st, err := os.Stat(path); err == nil {
		ts.modTime = st.ModTime()
	}
	return ts, nil
}

// reloadIfChangedLocked picks up edits made by another process, such as
// "filebrother-server -revoke-tokens" run while the server is up.
func (ts *tokenStore) reloadIfChangedLocked() {
	st, err := os.Stat(ts.path)
	if err != nil || st.ModTime().Equal(ts.modTime) {
		return
	}
	b, err := os.ReadFile(ts.path)
	if err != nil {
		return
	}
	fresh := map[string]tokenInfo{}
	if json.Unmarshal(b, &fresh) == nil {
		ts.tokens = fresh
		ts.modTime = st.ModTime()
	}
}

func hashToken(t string) string {
	s := sha256.Sum256([]byte(t))
	return hex.EncodeToString(s[:])
}

func (ts *tokenStore) saveLocked() error {
	b, _ := json.MarshalIndent(ts.tokens, "", "  ")
	if err := writeFileAtomic(ts.path, b, 0o600); err != nil {
		return err
	}
	if st, err := os.Stat(ts.path); err == nil {
		ts.modTime = st.ModTime()
	}
	return nil
}

func (ts *tokenStore) issue(device string) (string, error) {
	raw := make([]byte, 32)
	if _, err := rand.Read(raw); err != nil {
		return "", err
	}
	tok := base64.RawURLEncoding.EncodeToString(raw)
	ts.mu.Lock()
	defer ts.mu.Unlock()
	ts.tokens[hashToken(tok)] = tokenInfo{Device: device, Created: time.Now()}
	return tok, ts.saveLocked()
}

func (ts *tokenStore) valid(tok string) bool {
	if tok == "" {
		return false
	}
	ts.mu.Lock()
	defer ts.mu.Unlock()
	ts.reloadIfChangedLocked()
	_, ok := ts.tokens[hashToken(tok)]
	return ok
}

func (ts *tokenStore) revoke(tok string) error {
	ts.mu.Lock()
	defer ts.mu.Unlock()
	delete(ts.tokens, hashToken(tok))
	return ts.saveLocked()
}

func (ts *tokenStore) revokeAll() error {
	ts.mu.Lock()
	defer ts.mu.Unlock()
	ts.tokens = map[string]tokenInfo{}
	return ts.saveLocked()
}

// loginLimiter slows down password guessing: after a failure from an IP, the
// next attempt from that IP must wait an exponentially growing delay.
type loginLimiter struct {
	mu    sync.Mutex
	state map[string]*limitState
}

type limitState struct {
	failures int
	until    time.Time
}

func newLoginLimiter() *loginLimiter { return &loginLimiter{state: map[string]*limitState{}} }

func (l *loginLimiter) wait(ip string) time.Duration {
	l.mu.Lock()
	defer l.mu.Unlock()
	if s, ok := l.state[ip]; ok {
		if d := time.Until(s.until); d > 0 {
			return d
		}
	}
	return 0
}

func (l *loginLimiter) fail(ip string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	s, ok := l.state[ip]
	if !ok {
		s = &limitState{}
		l.state[ip] = s
	}
	s.failures++
	d := time.Second << min(s.failures-1, 9) // 1s .. ~8.5min
	s.until = time.Now().Add(d)
}

func (l *loginLimiter) success(ip string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.state, ip)
}

func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func bearer(r *http.Request) string {
	h := r.Header.Get("Authorization")
	if t, ok := strings.CutPrefix(h, "Bearer "); ok {
		return strings.TrimSpace(t)
	}
	return ""
}

func (s *server) handleLogin(w http.ResponseWriter, r *http.Request) {
	ip := clientIP(r)
	if d := s.limiter.wait(ip); d > 0 {
		w.Header().Set("Retry-After", itoa(int(d.Seconds())+1))
		writeError(w, http.StatusTooManyRequests, "too many attempts, retry later")
		return
	}
	var req struct {
		Password string `json:"password"`
		Device   string `json:"device"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&req); err != nil {
		writeError(w, http.StatusBadRequest, "bad request")
		return
	}
	if bcrypt.CompareHashAndPassword([]byte(s.passwordHash), []byte(req.Password)) != nil {
		s.limiter.fail(ip)
		writeError(w, http.StatusUnauthorized, "wrong password")
		return
	}
	s.limiter.success(ip)
	tok, err := s.tokens.issue(req.Device)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "could not issue token")
		return
	}
	writeJSON(w, map[string]string{"token": tok})
}

func (s *server) handleLogout(w http.ResponseWriter, r *http.Request) {
	_ = s.tokens.revoke(bearer(r))
	w.WriteHeader(http.StatusNoContent)
}

func (s *server) requireAuth(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !s.tokens.valid(bearer(r)) {
			writeError(w, http.StatusUnauthorized, "not logged in")
			return
		}
		h(w, r)
	}
}
