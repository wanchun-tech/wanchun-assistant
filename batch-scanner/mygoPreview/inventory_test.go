package main

import (
	"archive/zip"
	"bytes"
	"os"
	"strings"
	"testing"
)

func TestLegacySampleRoundTrip(t *testing.T) {
	source, err := os.ReadFile("testdata/sample_blank.xlsx")
	if err != nil {
		t.Fatal(err)
	}
	w, err := readWorkbook("sample_blank.xlsx", source)
	if err != nil {
		t.Fatal(err)
	}
	slotIndex := -1
	for i := range w.slots {
		if w.slots[i].code == "" {
			slotIndex = i
			break
		}
	}
	if slotIndex < 0 {
		t.Fatal("legacy sample has no blank registration slot")
	}
	w.slots[slotIndex].code, w.slots[slotIndex].changed = "000123", true
	data, err := w.export()
	if err != nil {
		t.Fatal(err)
	}
	if err := w.verifyExport("sample_blank.xlsx", data); err != nil {
		t.Fatal(err)
	}
	_, originalParts, err := openZIP(source)
	if err != nil {
		t.Fatal(err)
	}
	_, newParts, err := openZIP(data)
	if err != nil {
		t.Fatal(err)
	}
	for name, original := range originalParts {
		if name == w.sheetPath {
			continue
		}
		before, err := part(original)
		if err != nil {
			t.Fatal(err)
		}
		after, err := part(newParts[name])
		if err != nil || !bytes.Equal(before, after) {
			t.Errorf("unexpected change to %s: %v", name, err)
		}
	}
}

func TestDeviceCode(t *testing.T) {
	for _, tc := range []struct{ raw, want string }{
		{"  000042  ", "000042"},
		{`{"deviceId":" 0012 ","sn":"other"}`, "0012"},
		{`{"device_id":9007199254740993}`, "9007199254740993"},
		{`{"SN":true}`, "true"},
		{"https://example.test/?sn=X1%5F001+Z", "X1_001 Z"},
		{"https://example.test/?id=%ZZ", "%ZZ"},
		{"  ", ""},
	} {
		if got := deviceCode(tc.raw); got != tc.want {
			t.Errorf("%q = %q, want %q", tc.raw, got, tc.want)
		}
	}
}

func TestScanPositionExpiresWhenTargetChanges(t *testing.T) {
	w := &workbook{slots: []slot{
		{row: 4, room: "302", bed: "02", device: "床旁终端"},
		{row: 5, room: "302", bed: "03"},
	}}
	position := &scanPosition{table: w, index: 0}
	if !position.matches(w) || position.label() != "第 4 行 · 第 1/2 项\n房间 302 · 床位 02\n设备 床旁终端" {
		t.Fatalf("unexpected scan position: %s", position.label())
	}
	other := *w
	if position.matches(&other) || position.matches(nil) {
		t.Fatal("scan position survived a table change")
	}
	w.slots[0].code = "000042"
	if position.matches(w) {
		t.Fatal("scan position survived filling its slot")
	}
}

func TestExportName(t *testing.T) {
	for _, tc := range []struct{ name, want string }{
		{" 原始:表.XLSX", "原始_表-已填写.xlsx"},
		{".xlsx", "批量入库-已填写.xlsx"},
		{strings.Repeat("表", 61) + ".xlsx", strings.Repeat("表", 60) + "-已填写.xlsx"},
	} {
		if got := exportName(tc.name); got != tc.want {
			t.Errorf("%q = %q, want %q", tc.name, got, tc.want)
		}
	}
}

func TestExportPreservesOtherPartsAndCellStyle(t *testing.T) {
	fixtures := map[string]string{
		"xl/workbook.xml":            `<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="设备登记" r:id="rId1"/><sheet name="其他" r:id="rId2"/></sheets></workbook>`,
		"xl/_rels/workbook.xml.rels": `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Id="rId1" Target="worksheets/sheet1.xml"/><Relationship Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Id="rId2" Target="worksheets/sheet2.xml"/></Relationships>`,
		"xl/worksheets/sheet1.xml":   `<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row><row r="2"><c r="A2" t="inlineStr"><is><t>01</t></is></c><c r="B2" s="7"/></row></sheetData></worksheet>`,
		"xl/worksheets/sheet2.xml":   `<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>2</v></c></row></sheetData></worksheet>`,
		"xl/sharedStrings.xml":       `<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>房间号</t></si><si><t>设备编码</t></si><si><t>保留</t></si></sst>`,
		"xl/styles.xml":              `<styleSheet/>`,
	}
	var source bytes.Buffer
	zipWriter := zip.NewWriter(&source)
	for name, content := range fixtures {
		part, err := zipWriter.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := part.Write([]byte(content)); err != nil {
			t.Fatal(err)
		}
	}
	if err := zipWriter.Close(); err != nil {
		t.Fatal(err)
	}
	w, err := readWorkbook("test.xlsx", source.Bytes())
	if err != nil {
		t.Fatal(err)
	}
	w.slots[0].code, w.slots[0].changed = "000123", true
	data, err := w.export()
	if err != nil {
		t.Fatal(err)
	}
	if err := w.verifyExport("test.xlsx", data); err != nil {
		t.Fatal(err)
	}
	_, files, err := openZIP(data)
	if err != nil {
		t.Fatal(err)
	}
	for name, original := range fixtures {
		content, err := part(files[name])
		if err != nil {
			t.Fatal(err)
		}
		if name == w.sheetPath {
			if !strings.Contains(string(content), `s="7"`) || !strings.Contains(string(content), "000123") {
				t.Fatalf("edited cell: %s", content)
			}
		} else if string(content) != original {
			t.Errorf("%s was changed", name)
		}
	}
}
