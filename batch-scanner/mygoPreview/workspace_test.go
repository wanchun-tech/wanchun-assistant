package main

import (
	"encoding/json"
	"testing"
	"wanchun.local/mygo-preview/internal/devices"
)

func TestWorkspacePersistence(t *testing.T) {
	f := fixtureField(t)
	w := workspaceSession{f: f}
	rows := [][]string{{"3楼", "301", "1", "", "X1"}, {"3楼", "301", "", "", "L4P"}}
	if e := w.apply(workspaceCommand{Action: "create", Name: "三楼", Rows: rows}, payload{}); e != nil {
		t.Fatal(e)
	}
	tables, e := f.store.load()
	if e != nil || len(tables) != 1 || len(tables[0].Slots) != 2 {
		t.Fatal(e, tables)
	}
	if s := tables[0].Slots[1]; s.Model != "L4P" || s.Floor != "3楼" || s.Room != "301" {
		t.Fatalf("wrong location %+v", s)
	}
	c := workspaceCommand{Action: "register", ID: "0-0", Code: "X1_TEST", Raw: "X1_TEST"}
	if e = w.register(c); e != nil {
		t.Fatal(e)
	}
	c.ID = "0-1"
	if w.register(c) == nil {
		t.Fatal("duplicate accepted")
	}
	c.Move = "0-0"
	if e = w.register(c); e != nil {
		t.Fatal(e)
	}
	tables, e = f.store.load()
	if e != nil || tables[0].Slots[0].Code != "" || tables[0].Slots[1].Code != "X1_TEST" {
		t.Fatal(e, tables)
	}
	if e = w.register(workspaceCommand{Mode: "undo", ID: "0-1", Old: "X1_TEST"}); e != nil {
		t.Fatal(e)
	}
	tables, e = f.store.load()
	if e != nil || tables[0].Slots[1].Code != "" {
		t.Fatal(e, tables)
	}
}
func TestWorkspaceChecks(t *testing.T) {
	f := fixtureField(t)
	w := workspaceSession{f: f}
	f.tables.Set([]savedTable{{Slots: []savedSlot{{Code: "X1_1", Floor: "2楼"}}}})
	c := workspaceCommand{Action: "mark", Codes: []string{"X1_1"}, State: "已核对"}
	if w.apply(c, payload{}) == nil {
		t.Fatal("unprovisioned device was marked online")
	}
	f.records.Set([]devices.Record{{Code: "X1_1", OK: true}})
	if e := w.apply(c, payload{}); e != nil {
		t.Fatal(e)
	}
	db, e := loadBook(f.root)
	if e != nil || db.Sites[0].Checks["X1_1"].State != "已核对" {
		t.Fatal(e, db)
	}
	b, e := json.Marshal(w.snapshot())
	if e != nil || len(b) == 0 {
		t.Fatal(e)
	}
}

func TestWorkspaceImportMapping(t *testing.T) {
	w, e := makeRows("示例", nil, nil, [][]string{{"楼层", "房间号", "床位号", "设备编码", "设备型号"}, {"2楼", "201", "1", "X1_1", "X1"}, {"2楼", "201", "", "L4P_2", "L4P"}})
	if e != nil {
		t.Fatal(e)
	}
	roles := []string{"不导入", "楼层", "房间", "床位", "编码", "型号"}
	book, e := remapImport(w, roles)
	if e != nil || len(book.slots) != 2 || book.slots[1].code != "L4P_2" {
		t.Fatal(e)
	}
	roles[1] = "房间"
	if _, e = remapImport(w, roles); e == nil {
		t.Fatal("duplicate mapping accepted")
	}
	roles[1] = "不导入"
	book, e = remapImport(w, roles)
	if e != nil || book.slots[0].floor != "" {
		t.Fatal(e)
	}
	roles[4] = "不导入"
	if _, e = remapImport(w, roles); e == nil {
		t.Fatal("missing device ID mapping accepted")
	}
}
