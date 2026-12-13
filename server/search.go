package main

import (
	"io/fs"
	"net/http"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

const (
	searchMaxResults = 200
	searchMaxEntries = 200_000
	searchMaxTime    = 2 * time.Second
)

// fuzzyMatch scores how well query matches target as a case-insensitive
// subsequence, fzf-style. It returns ok=false when not every query rune is
// found in order. Matched rune indices (into target) are returned for
// highlighting. Higher scores are better.
func fuzzyMatch(query, target string) (score int, positions []int, ok bool) {
	q := []rune(strings.ToLower(query))
	t := []rune(target)
	tl := []rune(strings.ToLower(target))
	if len(q) == 0 {
		return 0, nil, true
	}
	if len(q) > len(t) {
		return 0, nil, false
	}

	// Quick reject: ensure q is a subsequence at all.
	qi := 0
	for _, c := range tl {
		if qi < len(q) && c == q[qi] {
			qi++
		}
	}
	if qi < len(q) {
		return 0, nil, false
	}

	// Dynamic programming: best[i][j] = best score matching q[:i+1] with q[i] at t[j].
	const neg = -1 << 30
	n, m := len(q), len(t)
	best := make([][]int, n)
	from := make([][]int, n)
	for i := range best {
		best[i] = make([]int, m)
		from[i] = make([]int, m)
		for j := range best[i] {
			best[i][j] = neg
			from[i][j] = -1
		}
	}
	bonus := func(j int) int {
		if j == 0 {
			return 10 // start of string
		}
		prev, cur := t[j-1], t[j]
		switch {
		case prev == '/' || prev == '\\':
			return 9
		case prev == ' ' || prev == '_' || prev == '-' || prev == '.':
			return 8
		case unicode.IsLower(prev) && unicode.IsUpper(cur):
			return 7 // camelCase
		case !unicode.IsLetter(prev) && !unicode.IsDigit(prev) && (unicode.IsLetter(cur) || unicode.IsDigit(cur)):
			return 6
		}
		return 0
	}
	for j := 0; j < m; j++ {
		if tl[j] == q[0] {
			best[0][j] = 16 + bonus(j) - min(j, 15)/3
		}
	}
	for i := 1; i < n; i++ {
		runMax, runIdx := neg, -1
		for j := 1; j < m; j++ {
			// Track best predecessor among k < j, with gap penalty applied lazily.
			k := j - 1
			if best[i-1][k] > neg {
				if cand := best[i-1][k] + j - 1; cand > runMax { // add j to cancel the -j below
					runMax, runIdx = cand, k
				}
			}
			if tl[j] != q[i] {
				continue
			}
			s := neg
			fromIdx := -1
			// Consecutive match bonus.
			if best[i-1][j-1] > neg {
				s = best[i-1][j-1] + 16 + bonus(j) + 8
				fromIdx = j - 1
			}
			// Gapped match: penalty grows with gap length.
			if runIdx >= 0 {
				gap := runMax - (j - 1) // best[i-1][k] + k - j + 1 → score minus gap
				g := gap - 3 + 16 + bonus(j)
				if g > s {
					s, fromIdx = g, -2 // resolve later
				}
			}
			if s > neg {
				best[i][j] = s
				if fromIdx == -2 {
					fromIdx = runIdx
				}
				from[i][j] = fromIdx
			}
		}
	}
	endJ, endScore := -1, neg
	for j := 0; j < m; j++ {
		if best[n-1][j] > endScore {
			endScore, endJ = best[n-1][j], j
		}
	}
	if endJ < 0 {
		return 0, nil, false
	}
	positions = make([]int, n)
	j := endJ
	for i := n - 1; i >= 0; i-- {
		positions[i] = j
		j = from[i][j]
	}
	// Prefer shorter targets slightly.
	endScore -= m / 8
	return endScore, positions, true
}

type searchHit struct {
	entry
	Path      string `json:"path"`
	Score     int    `json:"score"`
	Positions []int  `json:"positions"` // rune indices into Name
}

func (s *server) handleSearch(w http.ResponseWriter, r *http.Request) {
	base, ok := s.cleanPath(w, r.URL.Query().Get("path"))
	if !ok {
		return
	}
	query := strings.TrimSpace(r.URL.Query().Get("q"))
	if query == "" || utf8.RuneCountInString(query) > 64 {
		writeJSON(w, map[string]any{"results": []searchHit{}, "truncated": false})
		return
	}
	deadline := time.Now().Add(searchMaxTime)
	ctx := r.Context()
	var hits []searchHit
	visited, truncated := 0, false
	nameOnlyQuery := !strings.Contains(query, "/")

	err := fs.WalkDir(s.root.FS(), base, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil // skip unreadable entries
		}
		if p == base {
			return nil
		}
		visited++
		if visited > searchMaxEntries || time.Now().After(deadline) || ctx.Err() != nil {
			truncated = true
			return fs.SkipAll
		}
		if d.IsDir() && strings.HasPrefix(d.Name(), ".") && d.Name() != "." {
			return fs.SkipDir
		}
		name := d.Name()
		score, pos, ok := fuzzyMatch(query, name)
		if !ok && !nameOnlyQuery {
			rel := strings.TrimPrefix(p, base+"/")
			if base == "." {
				rel = p
			}
			var relPos []int
			score, relPos, ok = fuzzyMatch(query, rel)
			if ok {
				// Map rel positions onto the name part only, for highlighting.
				off := utf8.RuneCountInString(rel) - utf8.RuneCountInString(name)
				for _, x := range relPos {
					if x >= off {
						pos = append(pos, x-off)
					}
				}
				score -= 5
			}
		}
		if !ok {
			return nil
		}
		info, err := d.Info()
		if err != nil {
			return nil
		}
		if d.IsDir() {
			score += 2
		}
		hits = append(hits, searchHit{
			entry:     toEntry(info),
			Path:      "/" + p,
			Score:     score,
			Positions: pos,
		})
		return nil
	})
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	sort.SliceStable(hits, func(i, j int) bool {
		if hits[i].Score != hits[j].Score {
			return hits[i].Score > hits[j].Score
		}
		return len(hits[i].Path) < len(hits[j].Path)
	})
	if len(hits) > searchMaxResults {
		hits = hits[:searchMaxResults]
	}
	if hits == nil {
		hits = []searchHit{}
	}
	writeJSON(w, map[string]any{"results": hits, "truncated": truncated})
}
