package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

// Keep the Rust and Kotlin index and immutable source format.
type savedSlot struct {
	Since                  int64 `json:"since,omitempty"`
	Building, Floor, Model string
	Sheet                  string `json:"sheet"`
	Row                    int    `json:"row"`
	Column                 int    `json:"column"`
	Room                   string `json:"room"`
	Bed                    string `json:"bed"`
	Code                   string `json:"deviceId"`
	Raw                    string `json:"raw"`
	CreatedAt              int64  `json:"createdAt"`
}

type savedTable struct {
	ArchiveReason string `json:"archiveReason,omitempty"`
	ArchivedAt    int64  `json:"archivedAt,omitempty"`
	Mapping       mapping
	ID            string      `json:"id"`
	Name          string      `json:"name"`
	Sheet         string      `json:"sheetName"`
	SheetPath     string      `json:"sheetPath"`
	HasBeds       bool        `json:"hasBeds"`
	ImportedAt    int64       `json:"importedAt"`
	Slots         []savedSlot `json:"slots"`
}

type tableStore string

func (root tableStore) load() ([]savedTable, error) {
	path := filepath.Join(string(root), "index.json")
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	tables, err := parseIndex(data)
	if err == nil {
		return tables, nil
	}
	backup := path + ".broken"
	if _, statErr := os.Lstat(backup); !errors.Is(statErr, os.ErrNotExist) {
		backup += "." + fmt.Sprint(time.Now().UnixNano())
	}
	if moveErr := os.Rename(path, backup); moveErr != nil {
		return nil, fmt.Errorf("备份损坏的表格索引失败：%w", errors.Join(err, moveErr))
	}
	return nil, nil
}

func parseIndex(data []byte) ([]savedTable, error) {
	var tables []savedTable
	if err := json.Unmarshal(data, &tables); err != nil {
		return nil, fmt.Errorf("读取表格索引失败：%w", err)
	}
	ids := make(map[string]bool)
	for _, table := range tables {
		if table.ID == "" || table.ID == "." || table.ID == ".." ||
			strings.ContainsAny(table.ID, "/\\:") || ids[table.ID] {
			return nil, errors.New("表格索引包含无效或重复的标识")
		}
		ids[table.ID] = true
	}
	return tables, nil
}

func (root tableStore) open(table savedTable) (*workbook, error) {
	file, err := os.Open(filepath.Join(string(root), "sources", table.ID+".xlsx"))
	if err != nil {
		return nil, err
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, fileLimit+1))
	if err != nil {
		return nil, err
	}
	w, err := mappedWorkbook(table.Name, data, table.Mapping)
	if err != nil {
		return nil, err
	}
	if w.sheetPath != table.SheetPath || len(w.slots) != len(table.Slots) {
		return nil, errors.New("索引与源工作表不一致")
	}
	for i := range w.slots {
		slot := &w.slots[i]
		saved := table.Slots[i]
		if slot.row != saved.Row || slot.column != saved.Column {
			return nil, errors.New("索引与源登记位置不一致")
		}
		slot.changed = slot.code != saved.Code
		slot.code = saved.Code
	}
	return w, nil
}

func (root tableStore) add(tables []savedTable, w *workbook) ([]savedTable, error) {
	return root.put(tables, w, -1)
}

func (root tableStore) put(tables []savedTable, w *workbook, index int) ([]savedTable, error) {
	var token [16]byte
	if _, err := rand.Read(token[:]); err != nil {
		return nil, err
	}
	table := savedTable{Mapping: w.mapping,
		ID: hex.EncodeToString(token[:]), Name: w.name, Sheet: w.sheet,
		SheetPath: w.sheetPath, ImportedAt: time.Now().UnixMilli(),
		Slots: make([]savedSlot, 0, len(w.slots)),
	}
	for _, slot := range w.slots {
		table.HasBeds = table.HasBeds || slot.bed != ""
		table.Slots = append(table.Slots, savedSlot{
			Sheet: w.sheet, Row: slot.row, Column: slot.column,
			Building: slot.building, Floor: slot.floor, Model: slot.device, Room: slot.room, Bed: slot.bed, Code: slot.code,
		})
	}
	source := filepath.Join(string(root), "sources", table.ID+".xlsx")
	if err := writeAtomic(source, w.source); err != nil {
		return nil, err
	}
	updated := slices.Clone(tables)
	if index < 0 {
		updated = append(updated, table)
	} else {
		previous := map[string][]savedSlot{}
		for _, r := range tables[index].Slots {
			k := normalizedCode(r.Code)
			previous[k] = append(previous[k], r)
		}
		for i, r := range table.Slots {
			if r.Code == "" {
				continue
			}
			k := normalizedCode(r.Code)
			if list := previous[k]; len(list) > 0 {
				old := list[0]
				previous[k] = list[1:]
				table.Slots[i].Since = old.Since
				table.Slots[i].Raw = old.Raw
				table.Slots[i].CreatedAt = old.CreatedAt
			} else {
				table.Slots[i].Since = table.ImportedAt
				table.Slots[i].Raw = r.Code
				table.Slots[i].CreatedAt = table.ImportedAt
			}
		}
		updated[index] = table
	}
	if err := root.save(updated); err != nil {
		_ = os.Remove(source)
		return nil, err
	}
	if index >= 0 && !root.archived(tables[index].ID) {
		_ = os.Remove(filepath.Join(string(root), "sources", tables[index].ID+".xlsx"))
	}
	return updated, nil
}

func (root tableStore) save(tables []savedTable) error {
	data, err := json.Marshal(tables)
	if err != nil {
		return err
	}
	return writeAtomic(filepath.Join(string(root), "index.json"), data)
}

func writeAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	file, err := os.CreateTemp(dir, ".wanchun-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	if _, err = file.Write(data); err == nil {
		err = file.Sync()
	}
	closeErr := file.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(file.Name(), path)
}

func updateSlot(tables []savedTable, tableIndex, slotIndex int, code, raw string, timestamp int64) []savedTable {
	updated := slices.Clone(tables)
	table := &updated[tableIndex]
	table.Slots = slices.Clone(table.Slots)
	slot := &table.Slots[slotIndex]
	slot.Since = 0
	slot.Code, slot.Raw, slot.CreatedAt = code, raw, timestamp
	return updated
}

func lastRegistration(table savedTable) int {
	index := -1
	var latest int64
	for i, slot := range table.Slots {
		if slot.Code != "" && slot.CreatedAt > 0 && slot.CreatedAt >= latest {
			latest, index = slot.CreatedAt, i
		}
	}
	return index
}
