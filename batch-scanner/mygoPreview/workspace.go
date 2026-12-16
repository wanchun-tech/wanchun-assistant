package main

import (
	"context"
	"embed"
	"errors"
	"fmt"
	"github.com/egoist/mygo"
	"github.com/egoist/mygo/ui"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"time"
	"wanchun.local/mygo-preview/internal/devices"
	"wanchun.local/mygo-preview/internal/documents"
	"wanchun.local/mygo-preview/internal/scanner"
	"wanchun.local/mygo-preview/internal/update"
)

//go:embed workspace/*
var workspaceAssets embed.FS

type payload = map[string]any
type workspaceCommand struct {
	Action, Floor, Name, ID, Code, Old, Raw, Mode, Note, State, Move string
	Codes                                                            []string
	Rows                                                             [][]string
	Continuous, Sound, Voice, Mute, HideChecks, Retry                bool
	Conc                                                             int
}
type workspaceSession struct {
	f             *field
	prefs         devices.ProvisionData
	scanTime      time.Time
	before, after []savedTable
	undoID        string
	nearby        map[string]string
	pending       *workbook
}

func (w *workspaceSession) load() error {
	f := w.f
	db, e := loadBook(f.root)
	if e != nil {
		return e
	}
	f.db = &db
	f.site = &db.Sites[slices.IndexFunc(db.Sites, func(s site) bool { return s.ID == db.Active })]
	f.store = tableStore(filepath.Join(siteRoot(f.root, db.Active), "offline_tables"))
	tables, e := f.store.load()
	if e != nil {
		return e
	}
	f.tables.Set(tables)
	w.nearby = nil
	w.before = nil
	w.after = nil
	w.pending = nil
	return w.history()
}
func (w *workspaceSession) history() error {
	data, e := devices.ReadProvisionData(context.Background(), w.f.site.ID)
	if e == nil {
		w.prefs = data
		if data.Latest == nil {
			data.Latest = data.History
		}
		w.f.records.Set(data.Latest)
	}
	return e
}
func (w *workspaceSession) snapshot() payload {
	f := w.f
	s := f.site
	sites := []payload{}
	for _, v := range f.db.Sites {
		sites = append(sites, payload{"id": v.ID, "name": v.Name, "archived": v.Archived})
	}
	ver := appVersion()
	build, _ := appBuildNumber(ver)
	return payload{"name": s.Name, "id": s.ID, "sites": sites, "tables": f.tables.Get(), "checks": s.Checks, "issues": s.Issues, "trash": f.binSummary(), "history": w.prefs.History, "results": f.results(), "log": s.Log, "version": ver, "build": build, "networks": w.prefs.Networks, "wifi": w.prefs.SSID,
		"set": payload{"continuous": s.Continuous, "voice": s.Voice, "sound": s.Sound, "mute": s.MuteVibration, "hideChecks": s.HideChecks, "conc": max(1, min(5, w.prefs.Concurrency)), "retry": w.prefs.RetryOnce}}
}
func (w *workspaceSession) register(c workspaceCommand) error {
	f := w.f
	tables := f.tables.Get()
	ti, si, mi, mj := -1, -1, -1, -1
	code := normalizedCode(c.Code)
	if (code == "" && c.Mode != "undo") || strings.ContainsAny(code, "\t\n,，;；<>") || len(code) > 512 {
		return errors.New("设备编码无效")
	}
	for i, t := range tables {
		for j, r := range t.Slots {
			id := fmt.Sprintf("%d-%d", i, j)
			if id == c.ID {
				ti, si = i, j
			}
			if code != "" && normalizedCode(r.Code) == code {
				if id != c.Move {
					return errors.New("编码已登记，请先核对位置")
				}
				mi, mj = i, j
			}
		}
	}
	if ti < 0 || tables[ti].Slots[si].Code != c.Old {
		return errors.New("位置已变化，请重新打开表格")
	}
	if c.Move != "" && mi < 0 {
		return errors.New("原位置已变化，请重新扫码")
	}
	before := tables
	stamp := time.Now().UnixMilli()
	if c.Mode == "undo" {
		if w.undoID != c.ID || code != "" || !reflect.DeepEqual(w.after, tables) {
			return errors.New("记录已变化，不能撤销")
		}
		if err := f.store.save(w.before); err != nil {
			return err
		}
		f.tables.Set(w.before)
		w.before = nil
		w.after = nil
		return nil
	} else if c.Old != "" {
		return errors.New("该位置已登记")
	}
	if mi >= 0 {
		tables = updateSlot(tables, mi, mj, "", "", 0)
	}
	tables = updateSlot(tables, ti, si, code, registrationRaw(code, c.Raw), stamp)
	tables[ti].Slots[si].Since = stamp
	if mi >= 0 {
		tables[ti].Slots[si].Since = before[mi].Slots[mj].Since
	}
	if err := f.store.save(tables); err != nil {
		return err
	}
	w.before, w.after, w.undoID = before, tables, c.ID
	f.tables.Set(tables)
	return nil
}
func (w *workspaceSession) transfer(importing bool) error {
	f := w.f
	dir, e := os.MkdirTemp(f.root, "transfer")
	if e != nil {
		return e
	}
	defer os.RemoveAll(dir)
	p := filepath.Join(dir, "project-"+time.Now().Format("20060102-150405")+".wanchun")
	ctx := context.Background()
	if importing {
		name, e := documents.PickWorkbook(ctx, p, 80<<20, false)
		if e != nil {
			return e
		}
		if name == "" {
			return errors.New("已取消")
		}
		data, e := os.ReadFile(p)
		if e != nil {
			return e
		}
		site, e := unpack(f.root, data)
		if e != nil {
			return e
		}
		f.db.Sites = append(f.db.Sites, site)
		f.db.Active = site.ID
		return saveBook(f.root, f.db)
	}
	data, e := f.packHistory(w.prefs.History)
	if e != nil {
		return e
	}
	if e = writeAtomic(p, data); e != nil {
		return e
	}
	_, e = documents.SaveWorkbook(ctx, p, false)
	return e
}
func (w *workspaceSession) apply(c workspaceCommand, out payload) error {
	f := w.f
	s := f.site
	ctx := context.Background()
	id := fmt.Sprint(operationSequence.Add(1))
	floor := cleanFloor(c.Floor)
	if (c.Action == "floor" || c.Action == "import" && floor != "") && (reservedFloor(floor) || len([]rune(floor)) > 40 || strings.ContainsAny(floor, "<>\"'&|\r\n")) {
		return errors.New("请填写有效楼层")
	}
	switch c.Action {
	case "floor":
		tables := slices.Clone(f.tables.Get())
		i := slices.IndexFunc(tables, func(t savedTable) bool { return t.ID == c.Old })
		if i < 0 || fmt.Sprint(i) != c.ID {
			return errors.New("表格已变更，请重新打开")
		}
		tables[i].Slots = slices.Clone(tables[i].Slots)
		for j := range tables[i].Slots {
			tables[i].Slots[j].Floor = floor
		}
		if err := f.store.save(tables); err != nil {
			return err
		}
		f.tables.Set(tables)
		return nil
	case "reload":
		return w.load()
	case "manage":
		db := *f.db
		db.Sites = slices.Clone(db.Sites)
		i := slices.IndexFunc(db.Sites, func(v site) bool { return v.ID == c.ID })
		if i < 0 {
			return errors.New("机构不存在")
		}
		switch c.Mode {
		case "rename":
			name := strings.TrimSpace(c.Name)
			if name == "" {
				return errors.New("请填写机构名称")
			}
			db.Sites[i].Name = name
		case "archive":
			if c.ID == s.ID {
				return errors.New("请先切换到其他机构")
			}
			db.Sites[i].Archived = true
		case "restore":
			db.Sites[i].Archived = false
		default:
			return errors.New("未知操作")
		}
		if err := saveBook(f.root, &db); err != nil {
			return err
		}
		f.db = &db
		f.site = &db.Sites[slices.IndexFunc(db.Sites, func(v site) bool { return v.ID == db.Active })]
		return nil
	case "site":
		if c.ID == "" {
			name := strings.TrimSpace(c.Name)
			if name == "" {
				return errors.New("请填写机构名称")
			}
			c.ID = uid()
			f.db.Sites = append(f.db.Sites, site{ID: c.ID, Name: name})
		}
		if !slices.ContainsFunc(f.db.Sites, func(v site) bool { return v.ID == c.ID && !v.Archived }) {
			return errors.New("无法切换机构")
		}
		f.db.Active = c.ID
		if e := saveBook(f.root, f.db); e != nil {
			return e
		}
		return w.load()
	case "search":
		hits := []payload{}
		q := normalizedCode(c.Code)
		if q != "" {
			for _, other := range f.db.Sites {
				if other.ID == s.ID || other.Archived {
					continue
				}
				st := tableStore(filepath.Join(siteRoot(f.root, other.ID), "offline_tables"))
				data, e := os.ReadFile(filepath.Join(string(st), "index.json"))
				if e != nil {
					continue
				}
				tables, e := parseIndex(data)
				if e != nil {
					continue
				}
				for _, t := range tables {
					for _, slot := range t.Slots {
						if strings.Contains(normalizedCode(slot.Code), q) {
							hits = append(hits, payload{"id": other.ID, "name": other.Name, "room": slot.Room, "code": slot.Code})
							if len(hits) >= 40 {
								out["hits"] = hits
								return nil
							}
						}
					}
				}
			}
		}
		out["hits"] = hits
		return nil
	case "package":
		if e := w.transfer(c.Mode == "import"); e != nil {
			return e
		}
		return w.load()
	case "pick":
		var e error
		w.pending, e = pickMapped(c.Mode == "saved", mapping{Mixed: true})
		if e != nil {
			return e
		}
		if w.pending == nil {
			return errors.New("已取消")
		}
		rows := [][]string{}
		for _, r := range w.pending.slots {
			rows = append(rows, []string{r.building, r.floor, r.room, r.bed, r.code, r.device})
		}
		out["rows"] = rows
		out["name"] = w.pending.name
		out["columns"] = w.pending.detected
		out["sheet"] = w.pending.sheet
		return nil
	case "create", "import":
		book := w.pending
		if c.Action == "import" && book != nil && len(c.Codes) > 0 {
			var err error
			book, err = remapImport(book, c.Codes)
			if err != nil {
				return err
			}
		}
		if c.Action == "create" {
			if len(c.Rows) == 0 || len(c.Rows) > 20000 {
				return errors.New("请确认位置数量")
			}
			rows := [][]string{{"楼层", "房间号", "床位号", "设备编码", "设备型号"}}
			for _, r := range c.Rows {
				if len(r) != 5 || r[3] != "" {
					return errors.New("位置格式不正确")
				}
				rows = append(rows, r)
			}
			var e error
			book, e = makeRows(strings.TrimSuffix(c.Name, ".xlsx"), nil, nil, rows)
			if e != nil {
				return e
			}
		}
		if book == nil {
			return errors.New("请先选择表格")
		}
		if c.Action == "import" && floor != "" {
			copyBook := *book
			copyBook.slots = slices.Clone(book.slots)
			for j := range copyBook.slots {
				copyBook.slots[j].floor = floor
			}
			book = &copyBook
		}
		tables, e := f.store.add(f.tables.Get(), book)
		if e != nil {
			return e
		}
		f.tables.Set(tables)
		w.pending = nil
		return nil
	case "tables":
		return f.manage(c)
	case "edit", "delete", "row", "insert":
		return w.editTable(c)
	case "exportHistory":
		rows := [][]string{{"设备编码", "房间号", "结果", "说明", "WiFi", "时间"}}
		for _, r := range w.prefs.History {
			state := "失败"
			if r.OK {
				state = "成功"
			} else if needsReview(r.Message) {
				state = "待复查"
			}
			rows = append(rows, []string{r.Code, r.Label, state, r.Message, r.SSID, time.UnixMilli(r.Time).Format("2006-01-02 15:04")})
		}
		if len(rows) == 1 {
			return errors.New("暂无配网记录")
		}
		book, err := makeRows("配网记录", nil, nil, rows)
		if err != nil {
			return err
		}
		_, err = saveWorkbook(book, false, false)
		return err
	case "export":
		for i, t := range f.tables.Get() {
			if fmt.Sprint(i) == c.ID {
				book, e := f.store.open(t)
				if e != nil {
					return e
				}
				if book.detected.Floor > 0 {
					target := *book
					target.slots = slices.Clone(book.slots)
					for j, r := range t.Slots {
						target.slots[j].floor = r.Floor
					}
					if patched := preserved(book, &target); patched != nil {
						book = patched
					} else {
						return errors.New("楼层无法写回原表，请核对楼层列")
					}
				}
				_, e = saveWorkbook(book, c.Mode == "share", c.Mode == "dl")
				return e
			}
		}
		return errors.New("表格不存在")
	case "parse":
		out["code"] = deviceCode(c.Raw)
		return nil
	case "image":
		raw, choices, e := scanner.ReadImage(ctx)
		if e != nil {
			return e
		}
		list := []string{}
		if raw != "" {
			list = append(list, raw)
		}
		for _, v := range choices {
			list = append(list, v.Text)
		}
		out["codes"] = list
		return nil
	case "register":
		return w.register(c)
	case "replace":
		return f.replace(normalizedCode(c.Old), normalizedCode(c.Code), c.Note)
	case "mark", "issue":
		spots := f.spots()
		results := f.results()
		for i, k := range c.Codes {
			k = normalizedCode(k)
			c.Codes[i] = k
			if _, ok := spots[k]; !ok || c.Action == "mark" && results[k] != "成功" {
				return errors.New("请重新确认设备配网状态")
			}
		}
		if c.State == "待核对" {
			c.State = ""
		}
		f.mark(c.Codes, c.State, c.Note, c.Action == "issue")
		return saveBook(f.root, f.db)
	case "preferences":
		if e := mygo.Native("wanchun_preview_devices").Call(ctx, "preferences", payload{"Site": s.ID, "concurrency": max(1, min(5, c.Conc)), "retryOnce": c.Retry}, nil); e != nil {
			return e
		}
		return w.history()
	case "settings":
		s.Continuous = c.Continuous
		s.Sound = c.Sound
		s.Voice = c.Voice
		s.MuteVibration = c.Mute
		s.HideChecks = c.HideChecks
		return saveBook(f.root, f.db)
	case "update":
		if strings.Contains(string(manifestJSON), "com.piliang.batch.acceptance") {
			return errors.New("本地验收版本通过安装包更新")
		}
		result, e := update.Run(ctx, c.Mode == "install")
		out["update"] = result
		return e
	case "wifi":
		var result struct{ Names []string }
		args := payload{"Site": s.ID, "id": id, "mode": c.Mode, "name": c.Name, "password": c.Code}
		if err := mygo.Native("wanchun_preview_devices").Call(ctx, "wifi", args, &result); err != nil {
			return err
		}
		out["names"] = result.Names
		return w.history()
	case "clear":
		if e := devices.ClearHistory(ctx, s.ID); e != nil {
			return e
		}
		return w.history()
	case "scan":
		w.nearby = map[string]string{}
		items, e := devices.Scan(ctx, id)
		if e != nil {
			return e
		}
		for _, v := range items {
			w.nearby[v.Address] = normalizedCode(v.Name)
		}
		w.scanTime = time.Now()
		out["nearby"] = items
		positions := map[string]string{}
		for k, l := range f.spots() {
			positions[k] = l.label(k)
		}
		out["positions"] = positions
		return nil
	case "run":
		if time.Since(w.scanTime) > 90*time.Second {
			return errors.New("蓝牙扫描已过期，请重新扫描")
		}
		spots := f.spots()
		labels := map[string]string{}
		var addresses []string
		codes := map[string]string{}
		if len(c.Codes) != len(c.Rows) {
			return errors.New("请重新确认设备关联")
		}
		seen := map[string]bool{}
		for i, code := range c.Codes {
			k := normalizedCode(code)
			if len(c.Rows[i]) != 2 {
				return errors.New("请重新扫描")
			}
			a := c.Rows[i][0]
			name, found := w.nearby[a]
			l, ok := spots[k]
			if !found || !ok || k == "" || a == "" || l.kind == "位置冲突" || seen[k] || codes[a] != "" {
				return errors.New("设备或位置重复、已变更或未发现，请重扫")
			}
			if _, reserved := spots[name]; reserved && name != k {
				return errors.New("广播名已对应其他表格设备，请核对")
			}
			if c.Rows[i][1] != l.label(k) {
				return errors.New("位置已变化，请重扫")
			}
			seen[k] = true
			codes[a] = k
			labels[a] = l.label(k)
			addresses = append(addresses, a)
		}
		if len(addresses) == 0 {
			return errors.New("没有可配网的设备")
		}
		progress, stop := context.WithCancel(ctx)
		defer stop()
		go streamWorkspaceProgress(progress, id)
		reports, e := devices.Provision(ctx, devices.ProvisionRequest{Site: s.ID, ID: id, Batch: true, TableCodes: codes, Addresses: addresses, Labels: labels, RetryOnce: c.Retry, Concurrency: max(1, min(5, c.Conc))})
		stop()
		out["reports"] = reports
		err := w.history()
		if e != nil {
			return e
		}
		return err
	}
	return errors.New("不支持该操作")
}

func streamWorkspaceProgress(ctx context.Context, id string) {
	tick := time.NewTicker(650 * time.Millisecond)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			items, e := devices.ReadProgress(ctx, id)
			if e == nil && len(items) > 0 {
				mygo.Native("wanchun_preview_devices").Call(ctx, "workspace", payload{"progress": payload{"progress": items}}, nil)
			}
		}
	}
}

func (w *workspaceSession) editTable(c workspaceCommand) error {
	f := w.f
	tables := f.tables.Get()
	i := slices.IndexFunc(tables, func(t savedTable) bool { return t.ID == c.Old })
	if i < 0 || fmt.Sprint(i) != c.ID {
		return errors.New("表格已变化，请重新打开")
	}
	if c.Action == "delete" {
		c.Mode = "trash"
		c.Codes = []string{c.Old}
		return f.manage(c)
	}
	insertAt := -1
	if c.Action == "insert" || c.Action == "row" {
		if (c.Action == "insert") != (c.Mode == "above" || c.Mode == "below") {
			return errors.New("插行操作不匹配")
		}
		t := tables[i]
		c.Name = t.Name
		rows := make([][]string, 0, len(t.Slots)+1)
		index := -1
		for j, r := range t.Slots {
			if fmt.Sprint(j) == c.State {
				index = j
			}
			rows = append(rows, []string{r.Building, r.Floor, r.Room, r.Bed, r.Code, r.Model})
		}
		if c.Mode != "add" && (index < 0 || t.Slots[index].Code != c.Code) {
			return errors.New("记录已变化，请重新打开")
		}
		if c.Mode == "remove" {
			if len(rows) == 1 {
				return errors.New("表格需保留一个位置，可清空编码或删除整表")
			}
			rows = slices.Delete(rows, index, index+1)
		} else {
			if len(c.Rows) != 1 || len(c.Rows[0]) != 6 {
				return errors.New("记录格式有误")
			}
			r := c.Rows[0]
			if len(r[4]) > 512 || strings.ContainsAny(r[4], "\t\n,，;；<>") {
				return errors.New("设备编码无效")
			}
			switch c.Mode {
			case "above", "below":
				if c.Mode == "below" {
					index++
				}
				insertAt = index
				rows = slices.Insert(rows, index, r)
			case "add":
				rows = append(rows, r)
			case "save":
				rows[index] = r
			default:
				return errors.New("未知记录操作")
			}
		}
		c.Rows = rows
	}
	name := strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(c.Name), ".xlsx"))
	if name == "" || len([]rune(name)) > 80 || strings.ContainsAny(name, "\\/:*?\"<>|\r\n") {
		return errors.New("请输入有效表名")
	}
	if len(c.Rows) == 0 || len(c.Rows) > 20000 {
		return errors.New("请确认位置数量")
	}
	seen, allowed := map[string]int{}, map[string]int{}
	for j, t := range tables {
		for _, r := range t.Slots {
			k := normalizedCode(r.Code)
			allowed[k]++
			if j != i {
				seen[k]++
			}
		}
	}
	for j, row := range c.Rows {
		if len(row) != 6 || strings.TrimSpace(row[2]) == "" {
			return fmt.Errorf("第 %d 个位置缺少房间号", j+1)
		}
		key := normalizedCode(row[4])
		seen[key]++
		if key != "" && seen[key] > max(1, allowed[key]) {
			return fmt.Errorf("第 %d 个位置的设备编码重复", j+1)
		}
	}
	rows := append([][]string{{"楼栋", "楼层", "房间号", "床位号", "设备编码", "设备型号"}}, c.Rows...)
	book, err := makeRows(name, nil, nil, rows)
	if err != nil {
		return err
	}
	if len(book.slots) != len(c.Rows) {
		return errors.New("位置数量不一致，未保存")
	}
	if insertAt >= 0 {
		if len(book.slots) != len(tables[i].Slots)+1 {
			return errors.New("插入行数不符，原表未修改")
		}
		for j, old := range tables[i].Slots {
			k := j
			if j >= insertAt {
				k++
			}
			v := book.slots[k]
			if v.building != old.Building || v.floor != old.Floor || v.room != old.Room || v.bed != old.Bed || v.code != old.Code || v.device != old.Model {
				return errors.New("插行会改变原记录，已取消保存")
			}
		}
	}
	source, err := f.store.open(tables[i])
	if err != nil {
		return err
	}
	if keep := preserved(source, book); keep != nil {
		book = keep
	} else {
		if err = f.archive([]savedTable{tables[i]}, "格式转换备份"); err != nil {
			return err
		}
	}
	updated, err := f.store.put(tables, book, i)
	if err != nil {
		return err
	}
	f.tables.Set(updated)
	return nil
}

// One request at a time keeps native writes serialized.
func serveWorkspace(root string) bool {
	f := &field{root: root, tables: ui.NewSignalFunc([]savedTable(nil), nil), records: ui.NewSignalFunc([]devices.Record(nil), nil), rev: ui.NewSignal(0), status: ui.NewSignal(""), reopen: func(int) {}}
	w := workspaceSession{f: f}
	if w.load() != nil {
		return true
	}
	assets := map[string]string{}
	for _, name := range []string{"index.html", "app.js", "styles.css"} {
		b, e := workspaceAssets.ReadFile("workspace/" + name)
		if e != nil {
			return true
		}
		assets[name] = string(b)
	}
	args := payload{"assets": assets, "data": payload{"snapshot": w.snapshot()}}
	for {
		var c workspaceCommand
		if e := mygo.Native("wanchun_preview_devices").Call(context.Background(), "workspace", args, &c); e != nil {
			return true
		}
		if c.Action == "closed" {
			return false
		}

		out := payload{}
		if e := w.apply(c, out); e != nil {
			out["error"] = e.Error()
			if c.Action == "site" || c.Action == "package" || c.Action == "mark" || c.Action == "issue" || c.Action == "replace" || c.Action == "settings" {
				if w.load() != nil {
					out["error"] = "数据无法重新读取，请重新启动应用"
				}
			}
		}
		if c.Action != "parse" && c.Action != "search" && c.Action != "image" && c.Action != "pick" {
			out["snapshot"] = w.snapshot()
		}
		args = payload{"data": out}
	}
}

func remapImport(w *workbook, roles []string) (*workbook, error) {
	d := w.detected
	columns := []int{d.Building, d.Floor, d.Room, d.Bed, d.Code, d.Model}
	if len(roles) != len(columns) {
		return nil, errors.New("请核对导入列")
	}
	m := mapping{Header: d.Header, Sheet: w.sheet, Building: -1, Floor: -1, Room: -1, Bed: -1, Code: -1, Model: -1, Mixed: true}
	fields := map[string]*int{"楼栋": &m.Building, "楼层": &m.Floor, "房间": &m.Room, "床位": &m.Bed, "编码": &m.Code, "型号": &m.Model}
	for i, role := range roles {
		if role == "不导入" || columns[i] == 0 {
			continue
		}
		dst := fields[role]
		if dst == nil || *dst != -1 {
			return nil, errors.New("对应关系重复，请重新选择：" + role)
		}
		*dst = columns[i]
	}
	if m.Code < 1 || m.Room < 1 {
		return nil, errors.New("必须保留房间和编码列")
	}
	if m.Code == d.Code && m.Room == d.Room && max(m.Building, 0) == d.Building && max(m.Floor, 0) == d.Floor && max(m.Model, 0) == d.Model && max(m.Bed, 0) == d.Bed {
		return w, nil
	}
	return mappedWorkbook(w.name, w.source, m)
}
