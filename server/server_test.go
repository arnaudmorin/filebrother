package main

import (
	"bytes"
	"encoding/json"
	"image"
	"image/color"
	"image/png"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"golang.org/x/crypto/bcrypt"
)

type testEnv struct {
	t          *testing.T
	tokensPath string
	root       string
	srv        *httptest.Server
	token      string
}

func newTestEnv(t *testing.T) *testEnv {
	t.Helper()
	root := t.TempDir()
	data := t.TempDir()
	h, _ := bcrypt.GenerateFromPassword([]byte("secret123"), bcrypt.MinCost)
	ts, err := loadTokenStore(filepath.Join(data, "tokens.json"))
	if err != nil {
		t.Fatal(err)
	}
	s, err := newServer(root, data, string(h), ts)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.close)
	hs := httptest.NewServer(s.routes())
	t.Cleanup(hs.Close)
	e := &testEnv{t: t, root: root, srv: hs, tokensPath: filepath.Join(data, "tokens.json")}

	resp := e.do("POST", "/api/login", `{"password":"secret123","device":"test"}`, "")
	if resp.StatusCode != 200 {
		t.Fatalf("login: %d", resp.StatusCode)
	}
	var out struct{ Token string }
	json.NewDecoder(resp.Body).Decode(&out)
	resp.Body.Close()
	e.token = out.Token
	return e
}

func (e *testEnv) do(method, url, body, token string) *http.Response {
	e.t.Helper()
	req, _ := http.NewRequest(method, e.srv.URL+url, strings.NewReader(body))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	return resp
}

func (e *testEnv) auth(method, url, body string) *http.Response {
	return e.do(method, url, body, e.token)
}

func expect(t *testing.T, resp *http.Response, code int) {
	t.Helper()
	defer resp.Body.Close()
	if resp.StatusCode != code {
		var b bytes.Buffer
		b.ReadFrom(resp.Body)
		t.Fatalf("%s %s: got %d want %d (%s)", resp.Request.Method, resp.Request.URL, resp.StatusCode, code, b.String())
	}
}

func TestAuth(t *testing.T) {
	e := newTestEnv(t)
	expect(t, e.do("GET", "/api/list?path=/", "", ""), 401)
	expect(t, e.do("GET", "/api/list?path=/", "", "bogus"), 401)
	expect(t, e.auth("GET", "/api/list?path=/", ""), 200)
	expect(t, e.do("POST", "/api/login", `{"password":"nope"}`, ""), 401)
	// Rate limited right after a failure.
	expect(t, e.do("POST", "/api/login", `{"password":"secret123"}`, ""), 429)
	expect(t, e.auth("POST", "/api/logout", ""), 204)
	expect(t, e.auth("GET", "/api/list?path=/", ""), 401)
}

func TestRevokeWhileRunning(t *testing.T) {
	e := newTestEnv(t)
	expect(t, e.auth("GET", "/api/list?path=/", ""), 200)
	// A second process (the -revoke-tokens command) rewrites the file.
	other, err := loadTokenStore(e.tokensPath)
	if err != nil {
		t.Fatal(err)
	}
	time.Sleep(20 * time.Millisecond) // make sure the mtime differs
	if err := other.revokeAll(); err != nil {
		t.Fatal(err)
	}
	expect(t, e.auth("GET", "/api/list?path=/", ""), 401)
}

func TestTraversal(t *testing.T) {
	e := newTestEnv(t)
	outside := t.TempDir()
	os.WriteFile(filepath.Join(outside, "secret.txt"), []byte("x"), 0o644)
	os.Symlink(outside, filepath.Join(e.root, "escape"))
	os.Symlink(filepath.Join(outside, "secret.txt"), filepath.Join(e.root, "escape.txt"))

	for _, p := range []string{
		"../../../../etc/passwd",
		"/../" + filepath.Base(outside) + "/secret.txt",
		"escape/secret.txt",
		"escape.txt",
	} {
		resp := e.auth("GET", "/api/file?path="+p, "")
		if resp.StatusCode == 200 {
			t.Errorf("read outside root via %q", p)
		}
		resp.Body.Close()
	}
	// Path cleaning keeps "../x" inside the root: it becomes "/x".
	os.WriteFile(filepath.Join(e.root, "x"), []byte("inside"), 0o644)
	expect(t, e.auth("GET", "/api/file?path=../x", ""), 200)
	// Upload through escaping symlink is refused.
	resp := e.auth("PUT", "/api/file?path=escape/new.txt", "data")
	if resp.StatusCode < 400 {
		t.Errorf("upload through symlink allowed: %d", resp.StatusCode)
	}
	resp.Body.Close()
	if _, err := os.Stat(filepath.Join(outside, "new.txt")); err == nil {
		t.Error("file written outside root")
	}
	// Escaping symlinks don't show in listings.
	resp = e.auth("GET", "/api/list?path=/", "")
	var l struct{ Entries []entry }
	json.NewDecoder(resp.Body).Decode(&l)
	resp.Body.Close()
	for _, en := range l.Entries {
		if en.Name == "escape" || en.Name == "escape.txt" {
			t.Errorf("escaping symlink %q listed", en.Name)
		}
	}
}

func TestFileOps(t *testing.T) {
	e := newTestEnv(t)
	expect(t, e.auth("POST", "/api/mkdir", `{"path":"/docs"}`), 201)
	expect(t, e.auth("POST", "/api/mkdir", `{"path":"/docs"}`), 409)
	expect(t, e.auth("PUT", "/api/file?path=/docs/a.txt", "hello world"), 201)
	expect(t, e.auth("PUT", "/api/file?path=/docs/a.txt", "again"), 409)
	expect(t, e.auth("PUT", "/api/file?path=/docs/a.txt&overwrite=1", "hello again"), 201)

	req, _ := http.NewRequest("GET", e.srv.URL+"/api/file?path=/docs/a.txt", nil)
	req.Header.Set("Authorization", "Bearer "+e.token)
	req.Header.Set("Range", "bytes=0-4")
	resp, _ := http.DefaultClient.Do(req)
	var b bytes.Buffer
	b.ReadFrom(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 206 || b.String() != "hello" {
		t.Fatalf("range: %d %q", resp.StatusCode, b.String())
	}

	expect(t, e.auth("POST", "/api/move", `{"from":"/docs/a.txt","to":"/docs/b.txt"}`), 204)
	expect(t, e.auth("POST", "/api/move", `{"from":"/docs","to":"/docs/inner"}`), 400)
	expect(t, e.auth("PUT", "/api/file?path=/c.txt", "c"), 201)
	expect(t, e.auth("POST", "/api/move", `{"from":"/c.txt","to":"/docs/b.txt"}`), 409)
	expect(t, e.auth("DELETE", "/api/file?path=/docs", ""), 204)
	expect(t, e.auth("GET", "/api/list?path=/docs", ""), 404)
	expect(t, e.auth("DELETE", "/api/file?path=/", ""), 400)

	// Deleted item is in the trash, which is hidden and unreachable.
	matches, _ := filepath.Glob(filepath.Join(e.root, trashDir, "*", "docs", "b.txt"))
	if len(matches) != 1 {
		t.Fatalf("trash: %v", matches)
	}
	expect(t, e.auth("GET", "/api/list?path=/"+trashDir, ""), 400)
	resp = e.auth("GET", "/api/list?path=/", "")
	var l struct{ Entries []entry }
	json.NewDecoder(resp.Body).Decode(&l)
	resp.Body.Close()
	if len(l.Entries) != 1 || l.Entries[0].Name != "c.txt" {
		t.Fatalf("listing: %+v", l.Entries)
	}
}

func TestThumb(t *testing.T) {
	e := newTestEnv(t)
	img := image.NewRGBA(image.Rect(0, 0, 800, 400))
	for x := 0; x < 800; x++ {
		img.Set(x, 10, color.RGBA{255, 0, 0, 255})
	}
	var buf bytes.Buffer
	png.Encode(&buf, img)
	expect(t, e.auth("PUT", "/api/file?path=/pic.png", buf.String()), 201)
	resp := e.auth("GET", "/api/thumb?path=/pic.png&size=200", "")
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatalf("thumb: %d", resp.StatusCode)
	}
	cfg, format, err := image.DecodeConfig(resp.Body)
	if err != nil || format != "jpeg" || cfg.Width != 200 || cfg.Height != 100 {
		t.Fatalf("thumb: %v %s %dx%d", err, format, cfg.Width, cfg.Height)
	}
}

func TestFuzzy(t *testing.T) {
	cases := []struct {
		q, better, worse string
	}{
		{"hol", "holidays", "school"},
		{"img", "IMG_2024.jpg", "big_image.png"},
		{"vac24", "vacation_2024", "various_archive_2_4"},
		{"tax", "tax-2024.pdf", "the_annex.txt"},
	}
	for _, c := range cases {
		s1, _, ok1 := fuzzyMatch(c.q, c.better)
		s2, _, ok2 := fuzzyMatch(c.q, c.worse)
		if !ok1 || !ok2 {
			t.Errorf("%q: expected both to match (%v %v)", c.q, ok1, ok2)
			continue
		}
		if s1 <= s2 {
			t.Errorf("%q: %q (%d) should beat %q (%d)", c.q, c.better, s1, c.worse, s2)
		}
	}
	if _, _, ok := fuzzyMatch("xyz", "holidays"); ok {
		t.Error("non-subsequence matched")
	}
	_, pos, _ := fuzzyMatch("vac", "my vacation")
	if len(pos) != 3 || pos[0] != 3 || pos[2] != 5 {
		t.Errorf("positions: %v", pos)
	}
}

func TestSearch(t *testing.T) {
	e := newTestEnv(t)
	os.MkdirAll(filepath.Join(e.root, "photos", "summer"), 0o755)
	os.WriteFile(filepath.Join(e.root, "photos", "summer", "beach.jpg"), nil, 0o644)
	os.WriteFile(filepath.Join(e.root, "notes.txt"), nil, 0o644)
	resp := e.auth("GET", "/api/search?path=/&q=bch", "")
	var out struct{ Results []searchHit }
	json.NewDecoder(resp.Body).Decode(&out)
	resp.Body.Close()
	if len(out.Results) != 1 || out.Results[0].Path != "/photos/summer/beach.jpg" {
		t.Fatalf("search: %+v", out.Results)
	}
	resp = e.auth("GET", "/api/search?path=/&q=sum/bea", "")
	json.NewDecoder(resp.Body).Decode(&out)
	resp.Body.Close()
	if len(out.Results) == 0 || out.Results[0].Path != "/photos/summer/beach.jpg" {
		t.Fatalf("path search: %+v", out.Results)
	}
}
