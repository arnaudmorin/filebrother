package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"log"
	"mime"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// trashDir lives inside the served root (so deletes are a cheap same-filesystem
// rename) and is hidden from listings and search.
const trashDir = ".filebrother-trash"

type server struct {
	root         *os.Root
	rootPath     string
	dataDir      string
	passwordHash string
	tokens       *tokenStore
	limiter      *loginLimiter
	thumbs       *thumbnailer
}

func newServer(rootPath, dataDir, passwordHash string, tokens *tokenStore) (*server, error) {
	root, err := os.OpenRoot(rootPath)
	if err != nil {
		return nil, err
	}
	th, err := newThumbnailer(filepath.Join(dataDir, "thumbs"))
	if err != nil {
		root.Close()
		return nil, err
	}
	return &server{
		root:         root,
		rootPath:     rootPath,
		dataDir:      dataDir,
		passwordHash: passwordHash,
		tokens:       tokens,
		limiter:      newLoginLimiter(),
		thumbs:       th,
	}, nil
}

func (s *server) close() { s.root.Close() }

func (s *server) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/info", s.handleInfo)
	mux.HandleFunc("POST /api/login", s.handleLogin)
	mux.HandleFunc("POST /api/logout", s.requireAuth(s.handleLogout))
	mux.HandleFunc("GET /api/list", s.requireAuth(s.handleList))
	mux.HandleFunc("GET /api/file", s.requireAuth(s.handleDownload))
	mux.HandleFunc("PUT /api/file", s.requireAuth(s.handleUpload))
	mux.HandleFunc("DELETE /api/file", s.requireAuth(s.handleDelete))
	mux.HandleFunc("POST /api/mkdir", s.requireAuth(s.handleMkdir))
	mux.HandleFunc("POST /api/move", s.requireAuth(s.handleMove))
	mux.HandleFunc("GET /api/thumb", s.requireAuth(s.handleThumb))
	mux.HandleFunc("GET /api/search", s.requireAuth(s.handleSearch))
	return mux
}

// ---- helpers ----

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, code int, msg string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": msg})
}

func itoa(i int) string { return strconv.Itoa(i) }

// toRel converts a client path ("/photos/2024") into a root-relative path
// ("photos/2024", or "." for the root). os.Root enforces that the result
// cannot escape the served directory, including through symlinks.
func toRel(p string) (string, bool) {
	if strings.ContainsRune(p, 0) || strings.Contains(p, "\\") {
		return "", false
	}
	c := path.Clean("/" + p)
	rel := strings.TrimPrefix(c, "/")
	if rel == "" {
		return ".", true
	}
	if rel == trashDir || strings.HasPrefix(rel, trashDir+"/") {
		return "", false
	}
	return rel, true
}

func (s *server) cleanPath(w http.ResponseWriter, p string) (string, bool) {
	rel, ok := toRel(p)
	if !ok {
		writeError(w, http.StatusBadRequest, "invalid path")
	}
	return rel, ok
}

func fsError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, fs.ErrNotExist):
		writeError(w, http.StatusNotFound, "not found")
	case errors.Is(err, fs.ErrExist):
		writeError(w, http.StatusConflict, "already exists")
	case errors.Is(err, fs.ErrPermission):
		writeError(w, http.StatusForbidden, "permission denied")
	default:
		// os.Root reports escapes as "path escapes from parent".
		if strings.Contains(err.Error(), "escapes") {
			writeError(w, http.StatusBadRequest, "invalid path")
			return
		}
		writeError(w, http.StatusInternalServerError, err.Error())
	}
}

func validName(name string) bool {
	return name != "" && name != "." && name != ".." && !strings.ContainsAny(name, "/\\\x00") && len(name) <= 255 && name != trashDir
}

type entry struct {
	Name  string `json:"name"`
	IsDir bool   `json:"isDir"`
	Size  int64  `json:"size"`
	Mtime int64  `json:"mtime"` // unix millis
	Mime  string `json:"mime"`
}

func mimeFor(name string, isDir bool) string {
	if isDir {
		return "inode/directory"
	}
	ext := strings.ToLower(path.Ext(name))
	if m := mime.TypeByExtension(ext); m != "" {
		if i := strings.IndexByte(m, ';'); i >= 0 {
			m = m[:i]
		}
		return m
	}
	switch ext {
	case ".md", ".log", ".ini", ".conf", ".yaml", ".yml", ".toml", ".go", ".kt", ".py", ".sh", ".rs", ".c", ".h", ".java", ".srt":
		return "text/plain"
	case ".heic":
		return "image/heic"
	case ".mkv":
		return "video/x-matroska"
	case ".flac":
		return "audio/flac"
	}
	return "application/octet-stream"
}

func toEntry(info fs.FileInfo) entry {
	e := entry{
		Name:  info.Name(),
		IsDir: info.IsDir(),
		Mtime: info.ModTime().UnixMilli(),
		Mime:  mimeFor(info.Name(), info.IsDir()),
	}
	if !info.IsDir() {
		e.Size = info.Size()
	}
	return e
}

// ---- handlers ----

func (s *server) handleInfo(w http.ResponseWriter, r *http.Request) {
	host, _ := os.Hostname()
	writeJSON(w, map[string]string{"app": "FileBrother", "version": version, "host": host})
}

func (s *server) handleList(w http.ResponseWriter, r *http.Request) {
	rel, ok := s.cleanPath(w, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	f, err := s.root.Open(rel)
	if err != nil {
		fsError(w, err)
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		fsError(w, err)
		return
	}
	if !st.IsDir() {
		writeError(w, http.StatusBadRequest, "not a directory")
		return
	}
	des, err := f.ReadDir(-1)
	if err != nil {
		fsError(w, err)
		return
	}
	entries := make([]entry, 0, len(des))
	for _, d := range des {
		if rel == "." && d.Name() == trashDir {
			continue
		}
		var info fs.FileInfo
		if d.Type()&fs.ModeSymlink != 0 {
			// Follow the link, but only if it stays inside the root.
			info, err = s.root.Stat(path.Join(rel, d.Name()))
			if err != nil {
				continue
			}
			info = renamedInfo{info, d.Name()}
		} else {
			info, err = d.Info()
			if err != nil {
				continue
			}
		}
		entries = append(entries, toEntry(info))
	}
	sort.Slice(entries, func(i, j int) bool {
		if entries[i].IsDir != entries[j].IsDir {
			return entries[i].IsDir
		}
		return strings.ToLower(entries[i].Name) < strings.ToLower(entries[j].Name)
	})
	writeJSON(w, map[string]any{"path": "/" + strings.TrimPrefix(rel, "."), "entries": entries})
}

type renamedInfo struct {
	fs.FileInfo
	name string
}

func (r renamedInfo) Name() string { return r.name }

func (s *server) handleDownload(w http.ResponseWriter, r *http.Request) {
	rel, ok := s.cleanPath(w, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	f, err := s.root.Open(rel)
	if err != nil {
		fsError(w, err)
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		fsError(w, err)
		return
	}
	if st.IsDir() {
		writeError(w, http.StatusBadRequest, "is a directory")
		return
	}
	w.Header().Set("Content-Type", mimeFor(st.Name(), false))
	w.Header().Set("Content-Disposition", mime.FormatMediaType("attachment", map[string]string{"filename": st.Name()}))
	http.ServeContent(w, r, st.Name(), st.ModTime(), f)
}

func randomSuffix() string {
	b := make([]byte, 6)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func (s *server) handleUpload(w http.ResponseWriter, r *http.Request) {
	rel, ok := s.cleanPath(w, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	if rel == "." || !validName(path.Base(rel)) {
		writeError(w, http.StatusBadRequest, "invalid file name")
		return
	}
	overwrite := r.URL.Query().Get("overwrite") == "1"
	dir := path.Dir(rel)
	if st, err := s.root.Stat(dir); err != nil {
		fsError(w, err)
		return
	} else if !st.IsDir() {
		writeError(w, http.StatusBadRequest, "parent is not a directory")
		return
	}
	existing, err := s.root.Lstat(rel)
	if err == nil {
		if existing.IsDir() {
			writeError(w, http.StatusConflict, "a folder with that name exists")
			return
		}
		if !overwrite {
			writeError(w, http.StatusConflict, "file exists")
			return
		}
	}

	tmp := path.Join(dir, ".fbupload-"+randomSuffix())
	f, err := s.root.OpenFile(tmp, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o644)
	if err != nil {
		fsError(w, err)
		return
	}
	n, err := io.Copy(f, r.Body)
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		_ = s.root.Remove(tmp)
		writeError(w, http.StatusInternalServerError, "upload failed: "+err.Error())
		return
	}
	if r.ContentLength >= 0 && n != r.ContentLength {
		_ = s.root.Remove(tmp)
		writeError(w, http.StatusBadRequest, "incomplete upload")
		return
	}
	if mt := r.Header.Get("X-Mtime"); mt != "" {
		if ms, err := strconv.ParseInt(mt, 10, 64); err == nil && ms > 0 {
			t := time.UnixMilli(ms)
			_ = s.root.Chtimes(tmp, t, t)
		}
	}
	if !overwrite {
		if _, err := s.root.Lstat(rel); err == nil {
			_ = s.root.Remove(tmp)
			writeError(w, http.StatusConflict, "file exists")
			return
		}
	}
	if err := s.root.Rename(tmp, rel); err != nil {
		_ = s.root.Remove(tmp)
		fsError(w, err)
		return
	}
	st, err := s.root.Stat(rel)
	if err != nil {
		fsError(w, err)
		return
	}
	w.WriteHeader(http.StatusCreated)
	writeJSON(w, toEntry(st))
}

func (s *server) handleMkdir(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Path string `json:"path"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&req); err != nil {
		writeError(w, http.StatusBadRequest, "bad request")
		return
	}
	rel, ok := s.cleanPath(w, req.Path)
	if !ok {
		return
	}
	if rel == "." || !validName(path.Base(rel)) {
		writeError(w, http.StatusBadRequest, "invalid folder name")
		return
	}
	if err := s.root.Mkdir(rel, 0o755); err != nil {
		fsError(w, err)
		return
	}
	w.WriteHeader(http.StatusCreated)
	writeJSON(w, map[string]string{"path": "/" + rel})
}

func (s *server) handleMove(w http.ResponseWriter, r *http.Request) {
	var req struct {
		From string `json:"from"`
		To   string `json:"to"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&req); err != nil {
		writeError(w, http.StatusBadRequest, "bad request")
		return
	}
	from, ok := s.cleanPath(w, req.From)
	if !ok {
		return
	}
	to, ok := s.cleanPath(w, req.To)
	if !ok {
		return
	}
	if from == "." || to == "." || !validName(path.Base(to)) {
		writeError(w, http.StatusBadRequest, "invalid path")
		return
	}
	if from == to {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if strings.HasPrefix(to+"/", from+"/") {
		writeError(w, http.StatusBadRequest, "cannot move a folder into itself")
		return
	}
	if _, err := s.root.Lstat(from); err != nil {
		fsError(w, err)
		return
	}
	// Allow case-only renames on case-insensitive filesystems.
	if _, err := s.root.Lstat(to); err == nil && !strings.EqualFold(from, to) {
		writeError(w, http.StatusConflict, "destination exists")
		return
	}
	if err := s.root.Rename(from, to); err != nil {
		fsError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *server) handleDelete(w http.ResponseWriter, r *http.Request) {
	rel, ok := s.cleanPath(w, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	if rel == "." {
		writeError(w, http.StatusBadRequest, "cannot delete the root")
		return
	}
	if _, err := s.root.Lstat(rel); err != nil {
		fsError(w, err)
		return
	}
	bucket := path.Join(trashDir, time.Now().Format("2006-01-02_150405")+"-"+randomSuffix())
	if err := s.root.MkdirAll(bucket, 0o700); err != nil {
		fsError(w, err)
		return
	}
	if err := s.root.Rename(rel, path.Join(bucket, path.Base(rel))); err != nil {
		_ = s.root.Remove(bucket)
		fsError(w, err)
		return
	}
	// Record where it came from so it can be restored by hand.
	_ = s.root.WriteFile(path.Join(bucket, ".origin"), []byte("/"+rel+"\n"), 0o600)
	w.WriteHeader(http.StatusNoContent)
}

func (s *server) handleThumb(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	rel, ok := s.cleanPath(w, q.Get("path"))
	if !ok {
		return
	}
	size, _ := strconv.Atoi(q.Get("size"))
	if size <= 0 {
		size = 256
	}
	size = min(size, 4096)
	st, err := s.root.Stat(rel)
	if err != nil {
		fsError(w, err)
		return
	}
	if st.IsDir() || !thumbable(st.Name()) {
		writeError(w, http.StatusUnsupportedMediaType, "no thumbnail for this file")
		return
	}
	cachePath, err := s.thumbs.get(r.Context(), s.root, rel, st, size)
	switch {
	case err == nil:
	case r.Context().Err() != nil:
		return // the app no longer wants it (scrolled away); nothing to report
	case errors.Is(err, errTooLarge), errors.Is(err, errUndecodable):
		log.Printf("thumbnail %s: %v", rel, err)
		writeError(w, http.StatusUnsupportedMediaType, err.Error())
		return
	default:
		log.Printf("thumbnail %s: %v", rel, err)
		fsError(w, err)
		return
	}
	w.Header().Set("Cache-Control", "private, max-age=86400")
	w.Header().Set("Content-Type", "image/jpeg")
	http.ServeFile(w, r, cachePath)
}
