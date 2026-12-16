package main

import (
	"bytes"
	"testing"
)

func TestManagementCycle(t *testing.T) {
	f := fixtureField(t)
	w := workspaceSession{f: f}
	for _, name := range []string{"甲", "乙"} {
		if e := w.apply(workspaceCommand{Action: "create", Name: name, Rows: [][]string{{"2楼", "201", "1", "", "X1"}}}, payload{}); e != nil {
			t.Fatal(e)
		}
	}
	ids := []string{f.tables.Get()[0].ID, f.tables.Get()[1].ID}
	apply := func(mode string, keys []string) {
		if e := w.apply(workspaceCommand{Action: "tables", Mode: mode, Codes: keys, Floor: "东翼", Name: "新表"}, payload{}); e != nil {
			t.Fatal(e)
		}
	}
	apply("rename", ids[:1])
	apply("floor", ids)
	apply("trash", ids)
	if len(f.tables.Get()) != 0 || len(f.binSummary()) != 2 {
		t.Fatal("trash")
	}
	apply("restore", ids[:1])
	apply("purge", ids[1:])
	tables, e := f.store.load()
	if e != nil || len(tables) != 1 || tables[0].Name != "新表.xlsx" || tables[0].Slots[0].Floor != "东翼" || len(f.binSummary()) != 0 {
		t.Fatal(tables, e)
	}
	if _, e = f.store.open(tables[0]); e != nil {
		t.Fatal(e)
	}
}
func TestPreserveExtrasWithDuplicate(t *testing.T) {
	f := fixtureField(t)
	b, e := makeRows("原表", nil, nil, [][]string{{"楼栋", "楼层", "房间号", "床位号", "设备编码", "设备型号", "备注"}, {"东", "2楼", "201", "1", "X1_TEST", "X1", "KEEP_EXTRA"}, {"东", "2楼", "202", "2", "X1_TEST", "X1", "ZZ"}})
	if e != nil {
		t.Fatal(e)
	}
	tables, e := f.store.add(nil, b)
	if e != nil {
		t.Fatal(e)
	}
	f.tables.Set(tables)
	w := workspaceSession{f: f}
	if e = w.editTable(workspaceCommand{Action: "row", ID: "0", State: "0", Mode: "save", Code: "X1_TEST", Old: tables[0].ID, Rows: [][]string{{"东", "2楼", "205", "1", "X1_TEST", "X1"}}}); e != nil {
		t.Fatal(e)
	}
	book, e := f.store.open(f.tables.Get()[0])
	if e != nil {
		t.Fatal(e)
	}
	_, files, e := openZIP(book.source)
	if e != nil {
		t.Fatal(e)
	}
	data, e := part(files[book.sheetPath])
	if e != nil || !bytes.Contains(data, []byte("KEEP_EXTRA")) || book.slots[0].room != "205" {
		t.Fatal("lost custom cell", e)
	}
}
