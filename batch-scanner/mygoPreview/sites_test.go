package main

import (
	"encoding/json"
	"github.com/egoist/mygo/ui"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"wanchun.local/mygo-preview/internal/devices"
)

func fixtureField(t *testing.T) *field {
	root := t.TempDir()
	b, e := loadBook(root)
	if e != nil {
		t.Fatal(e)
	}
	return &field{root: root, db: &b, site: &b.Sites[0], store: tableStore(filepath.Join(root, "offline_tables")), tables: ui.NewSignalFunc([]savedTable(nil), nil), records: ui.NewSignalFunc([]devices.Record(nil), nil), busy: ui.NewSignal(false), radio: ui.NewSignal(false), rev: ui.NewSignal(0), status: ui.NewSignal("")}
}
func TestPortableSite(t *testing.T) {
	f := fixtureField(t)
	f.site.Name = "岱岳颐养服务中心"
	raw, e := os.ReadFile("catalog.txt")
	if e != nil {
		t.Fatal(e)
	}
	rows := [][]string{{"楼层", "房间号", "床位号", "设备编码"}}
	for _, line := range strings.Split(strings.TrimSpace(string(raw)), "\n") {
		rows = append(rows, strings.Split(strings.TrimSuffix(line, "\r"), "\t"))
	}
	w, e := makeRows("岱岳设备", nil, nil, rows)
	if e != nil {
		t.Fatal(e)
	}
	tables, e := f.store.add(nil, w)
	if e != nil {
		t.Fatal(e)
	}
	f.tables.Set(tables)
	if len(f.spots()) != 266 {
		t.Fatalf("%d", len(f.spots()))
	}
	for _, row := range rows[1:] {
		v := f.spots()[row[3]]
		if v.floor != row[0] || v.room != row[1] || v.bed != row[2] {
			t.Fatal("location mismatch")
		}
	}
	v, e := f.pack()
	if e != nil {
		t.Fatal(e)
	}
	s, e := unpack(f.root, v)
	if e != nil {
		t.Fatal(e)
	}
	st := tableStore(filepath.Join(siteRoot(f.root, s.ID), "offline_tables"))
	restored, e := st.load()
	if e != nil || len(restored) != 1 || len(restored[0].Slots) != 266 {
		t.Fatal("restore", e)
	}
	var b bundle
	json.Unmarshal(v, &b)
	b.Tables[0].ID = "../bad"
	bad, _ := json.Marshal(b)
	if _, e := unpack(f.root, bad); e == nil {
		t.Fatal("unsafe id")
	}
	if p := os.Getenv("WC_PACKAGE_OUT"); p != "" {
		if e = os.WriteFile(p, v, 0600); e != nil {
			t.Fatal(e)
		}
	}
}
func TestMappingRecoveryAndReplacement(t *testing.T) {
	f := fixtureField(t)
	w, e := makeRows("custom", nil, nil, [][]string{{"房间号", "设备编码", "楼层"}, {"001", "X1_ABC", "6楼"}})
	if e != nil {
		t.Fatal(e)
	}
	w, e = mappedWorkbook(w.name, w.source, mapping{Room: 1, Code: 2, Floor: 3, Header: 1, Sheet: w.sheet})
	if e != nil {
		t.Fatal(e)
	}
	tables, e := f.store.add(nil, w)
	if e != nil {
		t.Fatal(e)
	}
	f.tables.Set(tables)
	f.records.Set([]devices.Record{{Code: "X1_ABC", OK: true, Time: 11}, {Code: "X1_ABC", Time: 9}, {Code: "X1_X", Time: 10, Message: "待复查"}})
	if f.results()["X1_ABC"] != "成功" || f.results()["X1_X"] != "待复查" {
		t.Fatal("restore")
	}
	f.reopen = func(int) {}
	if e = f.replace("X1_ABC", "X1_NEW", "换机"); e != nil {
		t.Fatal(e)
	}
	t1, _ := f.store.load()
	x, e := f.store.open(t1[0])
	if e != nil || x.slots[0].code != "X1_NEW" || x.slots[0].room != "001" || x.slots[0].floor != "6楼" {
		t.Fatal("replace", e)
	}
	out, e := x.export()
	if e != nil || x.verifyExport(x.name, out) != nil {
		t.Fatal("export", e)
	}
}
func TestSitePanel(t *testing.T) {
	f := fixtureField(t)
	v := ui.NewTester(func() { ui.Column().Children(func() { f.projectPage(func() {}, func(string) {}, func() {}) }) }, 390, 1300)
	v.Frame()
	if _, ok := v.Find("空间剖面"); !ok {
		t.Fatal("missing progress")
	}
}

func TestSiteIsolation(t *testing.T) {
	f := fixtureField(t)
	id := uid()
	f.db.Sites = append(f.db.Sites, site{ID: id, Name: "乙院"})
	f.db.Active = id
	if e := saveBook(f.root, f.db); e != nil {
		t.Fatal(e)
	}
	b, e := loadBook(f.root)
	if e != nil || b.Active != id {
		t.Fatal(e)
	}
	for i, s := range b.Sites {
		st := tableStore(filepath.Join(siteRoot(f.root, s.ID), "offline_tables"))
		w, e := makeWorkbook("同名", []string{"001"}, nil)
		if e != nil {
			t.Fatal(e)
		}
		ts, e := st.add(nil, w)
		if e != nil {
			t.Fatal(e)
		}
		if e := st.save(updateSlot(ts, 0, 0, []string{"X1_A", "X1_B"}[i], "", 2)); e != nil {
			t.Fatal(e)
		}
	}
	for i, s := range b.Sites {
		st := tableStore(filepath.Join(siteRoot(f.root, s.ID), "offline_tables"))
		ts, e := st.load()
		if e != nil || len(ts) != 1 || ts[0].Slots[0].Code != []string{"X1_A", "X1_B"}[i] {
			t.Fatal("site isolation", e)
		}
	}
}
func TestRecoverySummary(t *testing.T) {
	if !strings.Contains(batchSummary([]devices.Result{{Message: "超时"}, {OK: true}}, 2), "待复查 1") {
		t.Fatal("timeout classification")
	}
}

func TestDashboardFloors(t *testing.T) {
	f := fixtureField(t)
	f.tables.Set([]savedTable{{Slots: []savedSlot{{Floor: "3楼", Code: "X1_1"}, {Floor: "3楼"}, {Floor: "5楼", Code: "X1_2"}, {}}}})
	stats := summarize(f.tables.Get(), map[string]string{"X1_1": "成功"}, map[string]check{"X1_1": {State: "已核对"}})
	if len(stats) != 4 || stats[0] != (floorStats{"", 4, 2, 1, 1}) {
		t.Fatal(stats)
	}
	scope := ""
	v := ui.NewTester(func() {
		ui.Column().Children(func() { f.projectPage(func() {}, func(v string) { scope = v }, func() {}) })
	}, 390, 1600)
	v.Frame()
	if err := v.Click("3楼"); err != nil {
		t.Fatal(err)
	}
	v.Frame()
	if _, ok := v.Find("1/2"); !ok {
		t.Fatal("missing selected floor count")
	}
	v.Click("批量配网")
	if scope != "3楼" {
		t.Fatal(scope)
	}
}
