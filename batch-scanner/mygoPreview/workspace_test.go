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
	if e != nil || tables[0].Slots[0].Code != "X1_TEST" || tables[0].Slots[1].Code != "" {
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
func TestEditorRoundTrip(t *testing.T) {
	f := fixtureField(t)
	w := workspaceSession{f: f}
	if err := w.apply(workspaceCommand{Action: "create", Name: "初始", Rows: [][]string{{"2楼", "201", "1", "", "X1"}}}, payload{}); err != nil {
		t.Fatal(err)
	}
	if err := w.register(workspaceCommand{ID: "0-0", Code: "X1_TEST", Raw: "scan-source"}); err != nil {
		t.Fatal(err)
	}
	old := f.tables.Get()[0]
	c := workspaceCommand{Action: "edit", ID: "0", Old: old.ID, Name: "改名", Rows: [][]string{{"东楼", "3楼", "301", "2", "X1_TEST", "X1"}, {"东楼", "3楼", "302", "", "X1_TEST", "L4P"}}}
	if w.apply(c, payload{}) == nil {
		t.Fatal("duplicate accepted")
	}
	c.Rows[1][4] = ""
	if err := w.apply(c, payload{}); err != nil {
		t.Fatal(err)
	}
	tables, err := f.store.load()
	if err != nil || len(tables) != 1 || len(tables[0].Slots) != 2 || tables[0].Name != "改名.xlsx" {
		t.Fatal(tables, err)
	}
	r := tables[0].Slots[0]
	if r.Raw != old.Slots[0].Raw || r.CreatedAt != old.Slots[0].CreatedAt || r.Room != "301" || r.Building != "东楼" || r.Model != "X1" || r.Bed != "2" {
		t.Fatal(r)
	}
	if _, err = f.store.open(tables[0]); err != nil {
		t.Fatal(err)
	}
	if w.apply(c, payload{}) == nil {
		t.Fatal("stale write")
	}
	c.Action = "delete"
	c.Old = tables[0].ID
	if err = w.apply(c, payload{}); err != nil {
		t.Fatal(err)
	}
	if tables, err = f.store.load(); err != nil || len(tables) != 0 {
		t.Fatal(err)
	}
}

func TestWorkspaceSingleRecord(t *testing.T) {
	f := fixtureField(t)
	w := workspaceSession{f: f}
	if err := w.apply(workspaceCommand{Action: "create", Name: "单行", Rows: [][]string{{"1楼", "101", "", "", "X1"}}}, payload{}); err != nil {
		t.Fatal(err)
	}
	apply := func(mode, state, code string, row ...string) error {
		action := "row"
		if mode == "above" || mode == "below" {
			action = "insert"
		}
		return w.apply(workspaceCommand{Action: action, ID: "0", Old: f.tables.Get()[0].ID, Mode: mode, State: state, Code: code, Rows: [][]string{row}}, payload{})
	}
	if err := apply("add", "", "", "A", "1楼", "102", "2", "X1_TWO", "X1"); err != nil {
		t.Fatal(err)
	}
	for _, mode := range []string{"above", "below"} {
		if err := apply(mode, "1", "X1_TWO", "A", "1楼", "103", "", "X1_INSERT", "X1"); err != nil {
			t.Fatal(err)
		}
		index := "1"
		if mode == "below" {
			index = "2"
		}
		saved, err := f.store.load()
		if err != nil || len(saved[0].Slots) != 3 {
			t.Fatal(err)
		}
		wb, err := f.store.open(saved[0])
		if err != nil {
			t.Fatal(err)
		}
		data, err := wb.export()
		if err != nil {
			t.Fatal(err)
		}
		wb, err = mappedWorkbook("test.xlsx", data, saved[0].Mapping)
		if err != nil {
			t.Fatal(err)
		}
		original := 1
		if mode == "above" {
			original = 2
		}
		if len(wb.slots) != 3 || wb.slots[original].code != "X1_TWO" || wb.slots[original].room != "102" || wb.slots[3-original].code != "X1_INSERT" {
			t.Fatal(wb.slots)
		}
		if err := apply("remove", index, "X1_INSERT"); err != nil {
			t.Fatal(err)
		}
	}
	if err := apply("save", "0", "", "B", "2楼", "201", "1", "X1_TWO", "X1"); err == nil {
		t.Fatal("duplicate accepted")
	}
	if err := apply("save", "0", "", "B", "2楼", "201", "1", "X1_ONE", "X1"); err != nil {
		t.Fatal(err)
	}
	if err := apply("remove", "0", ""); err == nil {
		t.Fatal("stale delete accepted")
	}
	if err := apply("remove", "1", "X1_TWO"); err != nil {
		t.Fatal(err)
	}
	if err := apply("remove", "0", "X1_ONE"); err == nil {
		t.Fatal("removed last row")
	}
	tables, err := f.store.load()
	if err != nil || len(tables) != 1 || len(tables[0].Slots) != 1 {
		t.Fatal(err)
	}
	row := tables[0].Slots[0]
	if row.Room != "201" || row.Code != "X1_ONE" || row.Building != "B" {
		t.Fatal(row)
	}
}
func TestFloorAssignment(t *testing.T) {
	f := fixtureField(t)
	b, e := makeRows("原表", nil, nil, [][]string{{"房间号", "设备编码"}, {"301", "X1_TEST"}, {"302", ""}})
	if e != nil {
		t.Fatal(e)
	}
	w := workspaceSession{f: f, pending: b}
	if e = w.apply(workspaceCommand{Action: "import", Floor: "3楼"}, payload{}); e != nil {
		t.Fatal(e)
	}
	table := f.tables.Get()[0]
	if table.Slots[1].Floor != "3楼" || b.slots[0].floor != "" {
		t.Fatal(table)
	}
	if e = w.apply(workspaceCommand{Action: "floor", ID: "0", Old: table.ID, Floor: "东区"}, payload{}); e != nil {
		t.Fatal(e)
	}
	saved, e := f.store.load()
	if e != nil || saved[0].Slots[0].Floor != "东区" || saved[0].Slots[0].Code != "X1_TEST" || saved[0].Slots[1].Floor != "东区" {
		t.Fatal(saved, e)
	}
}

func TestFreshRegistration(t *testing.T) {
	f := fixtureField(t)
	w := workspaceSession{f: f}
	if e := w.apply(workspaceCommand{Action: "create", Name: "test", Rows: [][]string{{"6楼", "601", "", "", "X1"}}}, payload{}); e != nil {
		t.Fatal(e)
	}
	f.records.Set([]devices.Record{{Code: "X1_B", OK: true, Time: 1}})
	if e := w.register(workspaceCommand{ID: "0-0", Code: "X1_B"}); e != nil {
		t.Fatal(e)
	}
	if f.results()["X1_B"] != "" {
		t.Fatal("stale success")
	}
	if !reservedFloor("ALL") || cleanFloor("6") != "6楼" || cleanFloor("6F") != "6楼" {
		t.Fatal("floor")
	}
}
