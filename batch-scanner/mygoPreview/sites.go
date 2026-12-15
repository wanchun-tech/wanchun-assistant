package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/egoist/mygo"
	"github.com/egoist/mygo/ui"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
	"wanchun.local/mygo-preview/internal/devices"
	"wanchun.local/mygo-preview/internal/documents"
)

type check struct{ State, Note, At string }
type site struct {
	ID, Name                                                      string
	Archived, HideChecks, Continuous, Voice, Sound, MuteVibration bool
	Checks, Issues                                                map[string]check
	Log                                                           []string
	Queue                                                         string
	Mapping                                                       mapping
	Reset                                                         map[string]int64
}
type book struct {
	Active string
	Sites  []site
}
type field struct {
	scanTarget  *ui.Signal[string]
	window      func() *mygo.Window
	visible     func() bool
	root        string
	db          *book
	site        *site
	store       tableStore
	tables      *ui.Signal[[]savedTable]
	records     *ui.Signal[[]devices.Record]
	busy, radio *ui.Signal[bool]
	rev         *ui.Signal[int]
	status      *ui.Signal[string]
	refresh     func()
	reopen      func(int)
}

func uid() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b[:])
}
func siteRoot(root, id string) string {
	if id == "legacy" {
		return root
	}
	return filepath.Join(root, "sites", id)
}
func saveBook(root string, b *book) error {
	v, e := json.Marshal(b)
	if e != nil {
		return e
	}
	return writeAtomic(filepath.Join(root, "sites.json"), v)
}
func loadBook(root string) (book, error) {
	b := book{}
	v, e := os.ReadFile(filepath.Join(root, "sites.json"))
	if errors.Is(e, os.ErrNotExist) {
		b = book{"legacy", []site{{ID: "legacy", Name: "默认项目 · 旧版数据"}}}
		return b, saveBook(root, &b)
	}
	if e != nil {
		return b, e
	}
	if e = json.Unmarshal(v, &b); e != nil {
		return b, e
	}
	seen := map[string]bool{}
	for _, s := range b.Sites {
		_, err := hex.DecodeString(s.ID)
		if seen[s.ID] || s.ID != "legacy" && (err != nil || len(s.ID) != 32) {
			return b, errors.New("项目索引异常")
		}
		seen[s.ID] = true
	}
	if !seen[b.Active] {
		return b, errors.New("找不到当前项目")
	}
	return b, nil
}
func (f *field) persist() {
	f.rev.Set(f.rev.Get() + 1)
	if e := saveBook(f.root, f.db); e != nil {
		f.status.Set("保存失败 " + e.Error())
	}
}
func (f *field) locked() bool { return f.busy.Get() || f.radio.Get() }
func (f *field) change(b book) {
	if f.locked() {
		return
	}
	if e := saveBook(f.root, &b); e != nil {
		f.status.Set(e.Error())
		return
	}
	f.refresh()
}
func (f *field) spots() map[string]location {
	m := map[string]location{}
	for _, t := range f.tables.Get() {
		for _, s := range t.Slots {
			k := normalizedCode(s.Code)
			if k == "" {
				continue
			}
			l := location{s.Floor, s.Room, s.Bed, model(k), s.Building}
			if old, ok := m[k]; ok && old != l {
				l.kind = "位置冲突"
			}
			m[k] = l
		}
	}
	return m
}
func model(code string) string {
	v, tail, _ := strings.Cut(normalizedCode(code), "_")
	if tail != "" && (v == "X1" || v == "L4P") {
		return v
	}
	return "仅登记"
}
func (f *field) results() map[string]string {
	f.rev.Get()
	m := map[string]string{}
	for _, r := range f.records.Get() {
		k := normalizedCode(r.Code)
		if m[k] != "" || (f.site.Reset[k] > 0 && r.Time <= f.site.Reset[k]) {
			continue
		}
		m[k] = "失败"
		if r.OK {
			m[k] = "成功"
		} else if needsReview(r.Message) {
			m[k] = "待复查"
		}
	}
	return m
}
func (f *field) codes() []string {
	var out []string
	for _, t := range f.tables.Get() {
		for _, s := range t.Slots {
			if s.Code != "" {
				out = append(out, s.Code)
			}
		}
	}
	return out
}
func now() string { return time.Now().Format("2006-01-02 15:04") }
func (f *field) mark(keys []string, state, note string, issue bool) {
	s := f.site
	if s.Checks == nil {
		s.Checks = map[string]check{}
	}
	if s.Issues == nil {
		s.Issues = map[string]check{}
	}
	dst := s.Checks
	if issue {
		dst = s.Issues
	}
	for _, k := range keys {
		dst[k] = check{state, note, now()}
		s.Log = append(s.Log, now()+" "+k+" "+state+" "+note)
	}
	f.status.Set(fmt.Sprintf("已标记 %d 台", len(keys)))
	f.persist()
}

type bundle struct {
	Version int
	Site    site
	Tables  []savedTable
	Sources map[string][]byte
	History []devices.Record
}

func (f *field) pack() ([]byte, error) {
	b := bundle{1, *f.site, f.tables.Get(), map[string][]byte{}, f.records.Get()}
	total := 0
	for _, t := range b.Tables {
		data, e := os.ReadFile(filepath.Join(string(f.store), "sources", t.ID+".xlsx"))
		if e != nil {
			return nil, e
		}
		total += len(data)
		if total > 48<<20 {
			return nil, errors.New("项目源文件过大")
		}
		b.Sources[t.ID] = data
	}
	v, e := json.Marshal(b)
	if len(v) > 80<<20 {
		return nil, errors.New("项目包超过 80 MB")
	}
	return v, e
}
func unpack(root string, v []byte) (site, error) {
	var b bundle
	if e := json.Unmarshal(v, &b); e != nil {
		return site{}, e
	}
	if b.Version != 1 || strings.TrimSpace(b.Site.Name) == "" {
		return site{}, errors.New("无效的项目包")
	}
	index, _ := json.Marshal(b.Tables)
	if _, e := parseIndex(index); e != nil {
		return site{}, e
	}
	s := b.Site
	s.ID = uid()
	s.Archived = false
	s.Name += " · 导入"
	base := siteRoot(root, s.ID)
	st := tableStore(filepath.Join(base, "offline_tables"))
	ok := false
	defer func() {
		if !ok {
			os.RemoveAll(base)
		}
	}()
	for _, t := range b.Tables {
		if e := writeAtomic(filepath.Join(string(st), "sources", t.ID+".xlsx"), b.Sources[t.ID]); e != nil {
			return site{}, e
		}
		if _, e := st.open(t); e != nil {
			return site{}, e
		}
	}
	if e := st.save(b.Tables); e != nil {
		return site{}, e
	}
	if len(b.History) > 0 {
		h, _ := json.Marshal(b.History)
		if e := writeAtomic(filepath.Join(base, "provision", "history.json"), h); e != nil {
			return site{}, e
		}
	}
	ok = true
	return s, nil
}
func (f *field) transfer(importing bool) {
	if f.locked() {
		return
	}
	var data []byte
	var err error
	if !importing {
		data, err = f.pack()
		if err != nil {
			f.status.Set(err.Error())
			return
		}
	}
	f.busy.Set(true)
	view := ui.Current()
	var s site
	go func() {
		e := func() error {
			dir, e := os.MkdirTemp(f.root, "transfer")
			if e != nil {
				return e
			}
			defer os.RemoveAll(dir)
			p := filepath.Join(dir, "project-"+time.Now().Format("20060102-150405")+".wanchun")
			if importing {
				name, e := documents.PickWorkbook(context.Background(), p, 80<<20, false)
				if e != nil {
					return e
				}
				if name == "" {
					return errors.New("已取消")
				}
				v, e := os.ReadFile(p)
				if e != nil {
					return e
				}
				s, e = unpack(f.root, v)
				return e
			}
			if e = writeAtomic(p, data); e != nil {
				return e
			}
			_, e = documents.SaveWorkbook(context.Background(), p, false)
			return e
		}()
		view.Post(func() {
			f.busy.Set(false)
			if e != nil {
				f.status.Set(e.Error())
				return
			}
			if importing {
				f.change(book{s.ID, append(slices.Clone(f.db.Sites), s)})
			} else {
				f.status.Set("已导出，不含 WiFi 密码")
			}
		})
	}()
}
func fieldApp(window func() *mygo.Window) {
	root := ui.NewSignal("")
	msg := ui.NewSignal("正在读取项目")
	gen := ui.NewSignal(0)
	view := ui.Current()
	loading := ui.NewSignal(false)
	load := func() {
		if loading.Get() {
			return
		}
		loading.Set(true)
		msg.Set("正在读取项目")
		go func() {
			for attempt := 0; attempt < 2; attempt++ {
				ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
				dir, err := devices.FilesDirectory(ctx)
				cancel()
				if err == nil && filepath.IsAbs(dir) {
					view.Post(func() { msg.Set("正在打开工作台…") })
					if serveWorkspace(dir) {
						view.Post(func() { root.Set(dir); loading.Set(false) })
					}
					return
				}
				if attempt == 0 {
					view.Post(func() { msg.Set("正在重新连接应用存储…") })
				}
			}
			view.Post(func() { msg.Set("暂时无法读取应用存储，请重试。"); loading.Set(false) })
		}()
	}
	load()
	ui.Show(func() bool { return root.Get() == "" }, func() {
		sectionCard("万椿设备调试助手", func() {
			ui.Text(msg)
			ui.Show(func() bool { return !loading.Get() }, func() { primaryAction("重新读取项目").OnClick(load) })
		})
	})
	ui.For(func() []int {
		if root.Get() == "" {
			return nil
		}
		return []int{gen.Get()}
	}, func(i int) int { return i }, func(i int) {
		b, e := loadBook(root.Get())
		if e != nil {
			ui.Text(e.Error())
			return
		}
		s := &b.Sites[slices.IndexFunc(b.Sites, func(s site) bool { return s.ID == b.Active })]
		f := &field{scanTarget: ui.NewSignal(""), root: root.Get(), db: &b, site: s, store: tableStore(filepath.Join(siteRoot(root.Get(), s.ID), "offline_tables")), tables: ui.NewSignalFunc([]savedTable(nil), nil), records: ui.NewSignalFunc([]devices.Record(nil), nil), busy: ui.NewSignal(false), radio: ui.NewSignal(false), rev: ui.NewSignal(0), status: ui.NewSignal(""), refresh: func() { gen.Set(i + 1) }}
		panels(window, f)
	})
}
