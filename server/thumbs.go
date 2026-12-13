package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"image"
	"image/jpeg"
	"io"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"runtime"
	"strings"
	"sync"

	_ "image/gif"
	_ "image/png"

	"golang.org/x/image/draw"
	_ "golang.org/x/image/webp"
)

var errTooLarge = errors.New("image too large to thumbnail")

const maxPixels = 80_000_000

// errUndecodable marks files that aren't images we can read (corrupt, or e.g.
// a HEIC photo with a .jpg name). They get a 415, not a 500.
var errUndecodable = errors.New("cannot decode image")

type thumbnailer struct {
	dir string
	sem chan struct{}
	mu  sync.Mutex
	inF map[string]*job // in-flight generations, to dedupe
}

type job struct {
	done chan struct{}
	err  error
}

func newThumbnailer(dir string) (*thumbnailer, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	// Each job holds a decoded photo (about 50 MB for 12 MP), so cap the parallelism.
	n := min(max(runtime.NumCPU(), 2), 6)
	return &thumbnailer{dir: dir, sem: make(chan struct{}, n), inF: map[string]*job{}}, nil
}

func thumbable(name string) bool {
	switch strings.ToLower(path.Ext(name)) {
	case ".jpg", ".jpeg", ".png", ".gif", ".webp":
		return true
	}
	return false
}

// get returns the path of a cached JPEG thumbnail of rel, creating it if needed.
func (t *thumbnailer) get(ctx context.Context, root *os.Root, rel string, st fs.FileInfo, size int) (string, error) {
	key := sha256.Sum256(fmt.Appendf(nil, "%s|%d|%d|%d", rel, st.ModTime().UnixNano(), st.Size(), size))
	out := filepath.Join(t.dir, hex.EncodeToString(key[:16])+".jpg")
	if _, err := os.Stat(out); err == nil {
		return out, nil
	}

	t.mu.Lock()
	j, running := t.inF[out]
	if !running {
		j = &job{done: make(chan struct{})}
		t.inF[out] = j
	}
	t.mu.Unlock()

	if !running {
		// The generation runs to completion even if this client goes away (the app
		// cancels thumbnails that scroll off screen): the result is cached and will
		// be asked for again.
		go func() {
			j.err = t.generate(root, rel, size, out)
			t.mu.Lock()
			delete(t.inF, out)
			t.mu.Unlock()
			close(j.done)
		}()
	}
	select {
	case <-j.done:
		return out, j.err
	case <-ctx.Done():
		return "", ctx.Err()
	}
}

func (t *thumbnailer) generate(root *os.Root, rel string, size int, out string) error {
	t.sem <- struct{}{}
	defer func() { <-t.sem }()

	f, err := root.Open(rel)
	if err != nil {
		return err
	}
	defer f.Close()
	cfg, _, err := image.DecodeConfig(bufio.NewReader(f))
	if err != nil {
		return fmt.Errorf("%w: %v", errUndecodable, err)
	}
	if cfg.Width*cfg.Height > maxPixels {
		return errTooLarge
	}
	orientation := 1
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return err
	}
	if ext := strings.ToLower(path.Ext(rel)); ext == ".jpg" || ext == ".jpeg" {
		orientation = jpegOrientation(f)
		if _, err := f.Seek(0, io.SeekStart); err != nil {
			return err
		}
	}
	src, _, err := image.Decode(bufio.NewReader(f))
	if err != nil {
		return fmt.Errorf("%w: %v", errUndecodable, err)
	}
	final := orient(resize(src, size), orientation)

	tmp, err := os.CreateTemp(t.dir, ".thumb-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := jpeg.Encode(tmp, final, &jpeg.Options{Quality: 82}); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), out)
}

// resize fits src within size×size. Reductions of 2× or more first average k×k
// blocks, which is cheap and avoids aliasing, so the expensive filter then only
// sees an image less than twice the final size.
func resize(src image.Image, size int) *image.RGBA {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	scale := min(1, float64(size)/float64(max(w, h)))
	dw, dh := max(1, int(float64(w)*scale)), max(1, int(float64(h)*scale))

	dst := image.NewRGBA(image.Rect(0, 0, dw, dh))
	if k := max(w, h) / size; k >= 2 {
		rgba := image.NewRGBA(image.Rect(0, 0, w, h))
		draw.Draw(rgba, rgba.Bounds(), src, b.Min, draw.Src)
		mid := boxShrink(rgba, k)
		draw.CatmullRom.Scale(dst, dst.Bounds(), mid, mid.Bounds(), draw.Src, nil)
	} else {
		// Reductions under 2× (typically the full-screen viewer size): plain
		// bilinear interpolation is plenty and several times faster.
		draw.ApproxBiLinear.Scale(dst, dst.Bounds(), src, b, draw.Src, nil)
	}
	return dst
}

// boxShrink averages each k×k block of src into one pixel.
func boxShrink(src *image.RGBA, k int) *image.RGBA {
	w, h := src.Rect.Dx()/k, src.Rect.Dy()/k
	dst := image.NewRGBA(image.Rect(0, 0, w, h))
	n := uint32(k * k)
	sums := make([]uint32, w*4)
	for y := 0; y < h; y++ {
		clear(sums)
		for yy := y * k; yy < (y+1)*k; yy++ {
			row := src.Pix[yy*src.Stride:]
			for x := 0; x < w; x++ {
				p := row[x*k*4 : (x+1)*k*4]
				s := sums[x*4 : x*4+4]
				for i := 0; i < len(p); i += 4 {
					s[0] += uint32(p[i])
					s[1] += uint32(p[i+1])
					s[2] += uint32(p[i+2])
					s[3] += uint32(p[i+3])
				}
			}
		}
		out := dst.Pix[y*dst.Stride:]
		for i := 0; i < w*4; i++ {
			out[i] = uint8(sums[i] / n)
		}
	}
	return dst
}

// jpegOrientation reads the EXIF orientation tag (1-8) from a JPEG stream.
// It returns 1 when absent or unparsable.
func jpegOrientation(r io.Reader) int {
	br := bufio.NewReader(r)
	var marker [2]byte
	if _, err := io.ReadFull(br, marker[:]); err != nil || marker != [2]byte{0xFF, 0xD8} {
		return 1
	}
	for {
		if _, err := io.ReadFull(br, marker[:]); err != nil || marker[0] != 0xFF {
			return 1
		}
		if marker[1] == 0xDA || marker[1] == 0xD9 { // start of scan / end
			return 1
		}
		var l [2]byte
		if _, err := io.ReadFull(br, l[:]); err != nil {
			return 1
		}
		n := int(binary.BigEndian.Uint16(l[:])) - 2
		if n < 0 {
			return 1
		}
		if marker[1] != 0xE1 {
			if _, err := br.Discard(n); err != nil {
				return 1
			}
			continue
		}
		seg := make([]byte, n)
		if _, err := io.ReadFull(br, seg); err != nil {
			return 1
		}
		if len(seg) < 14 || string(seg[:6]) != "Exif\x00\x00" {
			continue
		}
		tiff := seg[6:]
		var bo binary.ByteOrder
		switch string(tiff[:2]) {
		case "II":
			bo = binary.LittleEndian
		case "MM":
			bo = binary.BigEndian
		default:
			return 1
		}
		off := int(bo.Uint32(tiff[4:8]))
		if off+2 > len(tiff) {
			return 1
		}
		count := int(bo.Uint16(tiff[off:]))
		for i := 0; i < count; i++ {
			e := off + 2 + i*12
			if e+12 > len(tiff) {
				return 1
			}
			if bo.Uint16(tiff[e:]) == 0x0112 {
				v := int(bo.Uint16(tiff[e+8:]))
				if v >= 1 && v <= 8 {
					return v
				}
				return 1
			}
		}
		return 1
	}
}

// orient applies an EXIF orientation transform.
func orient(src *image.RGBA, o int) image.Image {
	if o <= 1 || o > 8 {
		return src
	}
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	dw, dh := w, h
	if o >= 5 {
		dw, dh = h, w
	}
	dst := image.NewRGBA(image.Rect(0, 0, dw, dh))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			var nx, ny int
			switch o {
			case 2:
				nx, ny = w-1-x, y
			case 3:
				nx, ny = w-1-x, h-1-y
			case 4:
				nx, ny = x, h-1-y
			case 5:
				nx, ny = y, x
			case 6:
				nx, ny = h-1-y, x
			case 7:
				nx, ny = h-1-y, w-1-x
			case 8:
				nx, ny = y, w-1-x
			}
			dst.SetRGBA(nx, ny, src.RGBAAt(x, y))
		}
	}
	return dst
}
