package main

import (
	"errors"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

func fieldsOf(s slot) [6]string {
	return [6]string{s.building, s.floor, s.room, s.bed, s.code, s.device}
}

// Only replace mapped cells. Read back to catch inferred, merged and mixed columns.
func preserved(src, target *workbook) *workbook {
	if len(src.slots) != len(target.slots) {
		return nil
	}
	m := src.detected
	cols := [6]int{m.Building, m.Floor, m.Room, m.Bed, m.Code, m.Model}
	var edits []slot
	for i, r := range src.slots {
		before := fieldsOf(r)
		for j, v := range fieldsOf(target.slots[i]) {
			if v == before[j] && !(j == 4 && r.changed) {
				continue
			}
			if cols[j] <= 0 {
				return nil
			}
			edits = append(edits, slot{row: r.row, column: cols[j], changed: true, code: v})
		}
	}
	clone := *src
	clone.slots = edits
	data, e := clone.export()
	if e != nil {
		return nil
	}
	w, e := mappedWorkbook(target.name, data, src.mapping)
	if e != nil || len(w.slots) != len(target.slots) || w.sheetPath != src.sheetPath {
		return nil
	}
	for i, r := range w.slots {
		if fieldsOf(r) != fieldsOf(target.slots[i]) {
			return nil
		}
	}
	return w
}
func (root tableStore) bin() tableStore { return tableStore(filepath.Join(string(root), "trash")) }
func (root tableStore) archived(id string) bool {
	list, e := root.bin().load()
	return e != nil || slices.ContainsFunc(list, func(t savedTable) bool { return t.ID == id })
}
func (f *field) inactive() ([]savedTable, error) {
	list, e := f.store.bin().load()
	active := map[string]bool{}
	for _, t := range f.tables.Get() {
		active[t.ID] = true
	}
	return slices.DeleteFunc(list, func(t savedTable) bool { return active[t.ID] }), e
}
func (f *field) archive(items []savedTable, reason string) error {
	for i := range items {
		items[i].ArchiveReason = reason
		items[i].ArchivedAt = time.Now().UnixMilli()
	}
	list, e := f.inactive()
	if e != nil {
		return e
	}
	return f.store.bin().save(append(items, list...))
}
func (f *field) binSummary() []payload {
	list, _ := f.inactive()
	var out []payload
	for _, t := range list {
		n := 0
		for _, r := range t.Slots {
			if r.Code != "" {
				n++
			}
		}
		out = append(out, payload{"reason": t.ArchiveReason, "time": t.ArchivedAt, "uid": t.ID, "name": t.Name, "count": n, "total": len(t.Slots)})
	}
	return out
}
func (f *field) manage(c workspaceCommand) error {
	ids := map[string]bool{}
	for _, k := range c.Codes {
		ids[k] = true
	}
	if len(ids) == 0 {
		return errors.New("请先选择表格")
	}
	active := slices.Clone(f.tables.Get())
	pool := active
	trash, e := f.inactive()
	if e != nil {
		return e
	}
	restore := c.Mode == "restore" || c.Mode == "purge"
	if restore {
		pool = trash
	}
	var chosen, rest []savedTable
	for _, t := range pool {
		if ids[t.ID] {
			chosen = append(chosen, t)
		} else {
			rest = append(rest, t)
		}
	}
	if len(chosen) != len(ids) {
		return errors.New("表格已变化，请重新选择")
	}
	switch c.Mode {
	case "trash":
		if e = f.archive(chosen, "手动删除"); e != nil {
			return e
		}
		active = rest
	case "restore":
		for _, t := range chosen {
			if _, e = f.store.open(t); e != nil {
				return e
			}
		}
		active = append(active, chosen...)
	case "purge":
		if e = f.store.bin().save(rest); e != nil {
			return e
		}
		for _, t := range chosen {
			if e = os.Remove(filepath.Join(string(f.store), "sources", t.ID+".xlsx")); e != nil {
				return e
			}
		}
		return nil
	case "rename":
		name := strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(c.Name), ".xlsx"))
		if len(ids) != 1 || name == "" || len([]rune(name)) > 80 || strings.ContainsAny(name, "\\/:*?\"<>|\r\n") {
			return errors.New("请输入有效表名")
		}
		for i, t := range active {
			if ids[t.ID] {
				active[i].Name = name + ".xlsx"
			}
		}
	case "floor":
		floor := cleanFloor(c.Floor)
		if reservedFloor(floor) || len([]rune(floor)) > 40 || strings.ContainsAny(floor, "<>\"'&|\r\n") {
			return errors.New("楼层名称无效")
		}
		for i, t := range active {
			if ids[t.ID] {
				t.Slots = slices.Clone(t.Slots)
				for j := range t.Slots {
					t.Slots[j].Floor = floor
				}
				active[i] = t
			}
		}
	default:
		return errors.New("操作无效")
	}
	if e = f.store.save(active); e != nil {
		return e
	}
	f.tables.Set(active)
	if restore {
		return f.store.bin().save(rest)
	}
	return nil
}

func cleanFloor(v string) string {
	v = strings.TrimSpace(v)
	n := strings.TrimSuffix(strings.TrimSuffix(strings.TrimSuffix(v, "楼"), "F"), "f")
	if n != "" && strings.Trim(n, "0123456789") == "" {
		return n + "楼"
	}
	return v
}
func reservedFloor(v string) bool {
	return v == "" || strings.EqualFold(v, "ALL") || v == "全部" || v == "未分楼层"
}
