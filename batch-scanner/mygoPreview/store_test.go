package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestLegacyTableRoundTrip(t *testing.T) {
	source, err := os.ReadFile("../rustApp/tests/fixtures/demo.xlsx")
	if err != nil {
		t.Fatal(err)
	}
	root := tableStore(t.TempDir())
	if err := writeAtomic(filepath.Join(string(root), "sources", "legacy.xlsx"), source); err != nil {
		t.Fatal(err)
	}
	legacy := `[{"id":"legacy","name":"demo.xlsx","sheetName":"Sheet1","sheetPath":"xl/worksheets/sheet1.xml","hasBeds":true,"importedAt":100,"slots":[
		{"row":2,"column":3,"room":"01","bed":"01床","deviceId":"X1_OLD0001"},
		{"row":3,"column":3,"room":"01","bed":"02床","deviceId":"X1_OLD0002"},
		{"row":4,"column":3,"room":"02","bed":"01床","deviceId":"000042","raw":"000042","createdAt":200},
		{"row":5,"column":3,"room":"02","bed":"02床"}
	]}]`
	if err := writeAtomic(filepath.Join(string(root), "index.json"), []byte(legacy)); err != nil {
		t.Fatal(err)
	}
	tables, err := root.load()
	if err != nil {
		t.Fatal(err)
	}
	w, err := root.open(tables[0])
	if err != nil {
		t.Fatal(err)
	}
	if got := w.slots[2]; got.code != "000042" || !got.changed {
		t.Fatalf("legacy registration: %+v", got)
	}
	exported, err := w.export()
	if err != nil {
		t.Fatal(err)
	}
	if err := w.verifyExport("demo-已填写.xlsx", exported); err != nil {
		t.Fatal(err)
	}
	undo := lastRegistration(tables[0])
	if undo != 2 {
		t.Fatalf("last registration = %d", undo)
	}
	updated := updateSlot(tables, 0, undo, "", "", 0)
	if err := root.save(updated); err != nil {
		t.Fatal(err)
	}
	restarted, err := root.load()
	if err != nil {
		t.Fatal(err)
	}
	w, err = root.open(restarted[0])
	if err != nil {
		t.Fatal(err)
	}
	if w.slots[0].code != "X1_OLD0001" || w.slots[2].code != "" || lastRegistration(restarted[0]) != -1 {
		t.Fatalf("restart after undo: %+v", w.slots)
	}
}

func TestCreateAndPersistMultipleTables(t *testing.T) {
	roomRule := numberingRule{start: "03", width: "2", skipFour: true}
	rooms, err := roomRule.labels(2)
	if err != nil {
		t.Fatal(err)
	}
	w, err := makeWorkbook("护理点.xlsx", rooms, []string{"01床", "02床"})
	if err != nil {
		t.Fatal(err)
	}
	if w.sheet != "设备登记" {
		t.Fatalf("sheet: %q", w.sheet)
	}
	if len(w.slots) != 4 || w.slots[2].room != "05" || w.slots[2].bed != "01床" {
		t.Fatalf("generated registration slots: %+v", w.slots)
	}
	root := tableStore(t.TempDir())
	tables, err := root.add(nil, w)
	if err != nil {
		t.Fatal(err)
	}
	w.name = "第二张.xlsx"
	tables, err = root.add(tables, w)
	if err != nil {
		t.Fatal(err)
	}
	if err := root.save(updateSlot(tables, 1, 0, "000042", "000042", 200)); err != nil {
		t.Fatal(err)
	}
	restarted, err := root.load()
	if err != nil {
		t.Fatal(err)
	}
	for i, expected := range []string{"", "000042"} {
		w, err := root.open(restarted[i])
		if err != nil {
			t.Fatal(err)
		}
		if w.slots[0].code != expected {
			t.Fatalf("table %d: got %q, want %q", i, w.slots[0].code, expected)
		}
	}
}

func TestBrokenIndexRecovery(t *testing.T) {
	for _, contents := range []string{"{", "[{}]", "[{\"id\":\"dup\"},{\"id\":\"dup\"}]"} {
		t.Run(contents, func(t *testing.T) {
			root := tableStore(t.TempDir())
			path := filepath.Join(string(root), "index.json")
			if err := os.WriteFile(path, []byte(contents), 0o600); err != nil {
				t.Fatal(err)
			}
			tables, err := root.load()
			if err != nil || len(tables) != 0 {
				t.Fatalf("recovery = %v, %v", tables, err)
			}
			got, err := os.ReadFile(path + ".broken")
			if err != nil || string(got) != contents {
				t.Fatalf("backup = %q, %v", got, err)
			}
			w, err := makeWorkbook("recovered.xlsx", []string{"01"}, []string{"01床"})
			if err != nil {
				t.Fatal(err)
			}
			if _, err := root.add(tables, w); err != nil {
				t.Fatal(err)
			}
			if loaded, err := root.load(); err != nil || len(loaded) != 1 {
				t.Fatalf("relaunch = %v, %v", loaded, err)
			}
		})
	}
}
