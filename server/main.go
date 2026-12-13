// Command filebrother-server serves a directory over HTTPS to the FileBrother Android app.
package main

import (
	"bufio"
	"crypto/tls"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/crypto/bcrypt"
	"golang.org/x/term"
)

var version = "dev"

type config struct {
	PasswordHash string `json:"passwordHash"`
}

func main() {
	home, _ := os.UserHomeDir()
	addr := flag.String("addr", ":8080", "listen address (host:port)")
	root := flag.String("root", ".", "directory to serve")
	dataDir := flag.String("data", filepath.Join(home, ".filebrother"), "directory for certificate, password, tokens and thumbnails")
	setPassword := flag.Bool("set-password", false, "prompt for a new password, store it and exit")
	revoke := flag.Bool("revoke-tokens", false, "log out every device and exit")
	showVersion := flag.Bool("version", false, "print version and exit")
	flag.Parse()

	if *showVersion {
		fmt.Println(version)
		return
	}
	if err := os.MkdirAll(*dataDir, 0o700); err != nil {
		log.Fatalf("create data dir: %v", err)
	}
	cfgPath := filepath.Join(*dataDir, "config.json")

	if *setPassword {
		if err := promptPassword(cfgPath); err != nil {
			log.Fatal(err)
		}
		fmt.Println("Password saved. Existing devices stay logged in; use -revoke-tokens to log them out.")
		return
	}
	tokens, err := loadTokenStore(filepath.Join(*dataDir, "tokens.json"))
	if err != nil {
		log.Fatal(err)
	}
	if *revoke {
		if err := tokens.revokeAll(); err != nil {
			log.Fatal(err)
		}
		fmt.Println("All devices logged out.")
		return
	}

	cfg, err := loadConfig(cfgPath)
	if err != nil {
		log.Fatal(err)
	}
	if cfg.PasswordHash == "" {
		if env := os.Getenv("FILEBROTHER_PASSWORD"); env != "" {
			if err := savePassword(cfgPath, env); err != nil {
				log.Fatal(err)
			}
			cfg, _ = loadConfig(cfgPath)
		} else {
			log.Fatal("no password set: run with -set-password first (or set FILEBROTHER_PASSWORD)")
		}
	}

	absRoot, err := filepath.Abs(*root)
	if err != nil {
		log.Fatal(err)
	}
	srv, err := newServer(absRoot, *dataDir, cfg.PasswordHash, tokens)
	if err != nil {
		log.Fatal(err)
	}
	defer srv.close()

	cert, fingerprint, err := loadOrCreateCert(*dataDir)
	if err != nil {
		log.Fatalf("certificate: %v", err)
	}

	httpSrv := &http.Server{
		Addr:              *addr,
		Handler:           logRequests(srv.routes()),
		ReadHeaderTimeout: 15 * time.Second,
		IdleTimeout:       2 * time.Minute,
		TLSConfig: &tls.Config{
			MinVersion:   tls.VersionTLS13,
			Certificates: []tls.Certificate{cert},
		},
	}
	log.Printf("FileBrother %s serving %s on https://%s", version, absRoot, *addr)
	log.Printf("Certificate SHA-256 fingerprint:\n    %s", formatFingerprint(fingerprint))
	log.Fatal(httpSrv.ListenAndServeTLS("", ""))
}

func loadConfig(path string) (config, error) {
	var c config
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return c, nil
	}
	if err != nil {
		return c, err
	}
	return c, json.Unmarshal(b, &c)
}

func savePassword(path, password string) error {
	if len(password) < 6 {
		return errors.New("password must be at least 6 characters")
	}
	h, err := bcrypt.GenerateFromPassword([]byte(password), 12)
	if err != nil {
		return err
	}
	b, _ := json.MarshalIndent(config{PasswordHash: string(h)}, "", "  ")
	return writeFileAtomic(path, b, 0o600)
}

func promptPassword(path string) error {
	read := func(prompt string) (string, error) {
		fmt.Print(prompt)
		if term.IsTerminal(int(os.Stdin.Fd())) {
			b, err := term.ReadPassword(int(os.Stdin.Fd()))
			fmt.Println()
			return string(b), err
		}
		line, err := bufio.NewReader(os.Stdin).ReadString('\n')
		return strings.TrimRight(line, "\r\n"), err
	}
	p1, err := read("New password: ")
	if err != nil {
		return err
	}
	if term.IsTerminal(int(os.Stdin.Fd())) {
		p2, err := read("Repeat password: ")
		if err != nil {
			return err
		}
		if p1 != p2 {
			return errors.New("passwords do not match")
		}
	}
	return savePassword(path, p1)
}

func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	tmp, err := os.CreateTemp(filepath.Dir(path), ".tmp-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Chmod(perm); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

func (r *statusRecorder) Unwrap() http.ResponseWriter { return r.ResponseWriter }

func logRequests(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		rec := &statusRecorder{ResponseWriter: w, status: 200}
		h.ServeHTTP(rec, r)
		log.Printf("%s %s %s %d %s", r.RemoteAddr, r.Method, r.URL.Path, rec.status, time.Since(start).Round(time.Millisecond))
	})
}
