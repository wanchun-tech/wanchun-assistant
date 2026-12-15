package main

import (
	"archive/zip"
	"bytes"
	"encoding/xml"
	"errors"
	"fmt"
	"regexp"
	"slices"
	"strings"
	"unicode"
)

// exportName keeps Android and desktop clients on the same XLSX naming contract.
func exportName(name string) string {
	base := name
	if index := strings.LastIndexByte(base, '.'); index >= 0 {
		base = base[:index]
	}
	base = strings.Map(func(ch rune) rune {
		if strings.ContainsRune("\\/:*?\"<>|", ch) || unicode.IsControl(ch) {
			return '_'
		}
		return ch
	}, strings.TrimSpace(base))
	if runes := []rune(base); len(runes) > 60 {
		base = string(runes[:60])
	}
	base = strings.TrimSpace(base)
	if base == "" {
		base = "批量入库"
	}
	return base + "-已填写.xlsx"
}

// 从原始开始标签中逐个提取完整属性，包括引号内的空格和大于号。
var attribute = regexp.MustCompile(`[ \t\r\n]+([^ \t\r\n=]+)[ \t\r\n]*=[ \t\r\n]*("[^"]*"|'[^']*')`)

type sheetEdit struct {
	from, to int
	text     string
}

func (e *element) qname(raw []byte) string {
	name := raw[e.start+1 : e.openEnd]
	return string(name[:bytes.IndexAny(name, " \t\r\n/>")])
}

func prefix(qname string) string {
	if p, _, ok := strings.Cut(qname, ":"); ok {
		return p + ":"
	}
	return ""
}

func columnName(column int) string {
	var result string
	for column > 0 {
		column--
		result = string(rune('A'+column%26)) + result
		column /= 26
	}
	return result
}

func codeXML(qname, attrs string, slot slot) string {
	var text bytes.Buffer
	_ = xml.EscapeText(&text, []byte(slot.code))
	p := prefix(qname)
	return fmt.Sprintf(`<%s%s r="%s%d" t="inlineStr"><%sis><%st xml:space="preserve">%s</%st></%sis></%s>`,
		qname, attrs, columnName(slot.column), slot.row, p, p, text.String(), p, p, qname)
}

func replaceCode(raw []byte, row *element, slot slot) (sheetEdit, error) {
	cells := row.sheetChildren("c")
	for index, cell := range cells {
		if cellColumn(cell, index) != slot.column {
			continue
		}
		qname := cell.qname(raw)
		attrs := raw[cell.start+1+len(qname) : cell.openEnd-1]
		var keep strings.Builder
		for _, match := range attribute.FindAllSubmatch(attrs, -1) {
			name := string(match[1])
			if name != "r" && name != "t" {
				keep.Write(match[0])
			}
		}
		return sheetEdit{cell.start, cell.end, codeXML(qname, keep.String(), slot)}, nil
	}
	qname := row.qname(raw)
	replacement := codeXML(prefix(qname)+"c", "", slot)
	at := row.closeStart
	for index, cell := range cells {
		if cellColumn(cell, index) > slot.column {
			at = cell.start
			break
		}
	}
	for _, cell := range cells {
		if cell.start >= at && cell.attr("", "r") == "" {
			return sheetEdit{}, errors.New("插入编码会移动后续隐式列，无法保持表格位置")
		}
	}
	if bytes.HasSuffix(raw[row.start:row.openEnd], []byte("/>")) {
		return sheetEdit{row.openEnd - 2, row.openEnd, ">" + replacement + "</" + qname + ">"}, nil
	}
	return sheetEdit{at, at, replacement}, nil
}

func updateSheet(raw []byte, slots []slot) ([]byte, error) {
	page, err := parseXML(raw)
	if err != nil {
		return nil, err
	}
	data := page.sheetChild("sheetData")
	if data == nil {
		return nil, errors.New("工作表缺少 sheetData")
	}
	rows := make(map[int]*element)
	for index, row := range data.sheetChildren("row") {
		rows[rowNumber(row, index)] = row
	}
	var edits []sheetEdit
	for _, slot := range slots {
		if !slot.changed {
			continue
		}
		row := rows[slot.row]
		if row == nil {
			return nil, fmt.Errorf("找不到待填写的第 %d 行", slot.row)
		}
		edit, err := replaceCode(raw, row, slot)
		if err != nil {
			return nil, fmt.Errorf("第 %d 行：%w", slot.row, err)
		}
		edits = append(edits, edit)
	}
	slices.SortFunc(edits, func(a, b sheetEdit) int { return a.from - b.from })
	var edited bytes.Buffer
	from := 0
	for _, edit := range edits {
		edited.Write(raw[from:edit.from])
		edited.WriteString(edit.text)
		from = edit.to
	}
	edited.Write(raw[from:])
	return edited.Bytes(), nil
}

func (w *workbook) export() ([]byte, error) {
	if !slices.ContainsFunc(w.slots, func(s slot) bool { return s.changed }) {
		return w.source, nil
	}
	reader, files, err := openZIP(w.source)
	if err != nil {
		return nil, err
	}
	raw, err := part(files[w.sheetPath])
	if err != nil {
		return nil, err
	}
	modified, err := updateSheet(raw, w.slots)
	if err != nil {
		return nil, err
	}
	var output bytes.Buffer
	writer := zip.NewWriter(&output)
	if err := writer.SetComment(reader.Comment); err != nil {
		return nil, err
	}
	for _, file := range reader.File {
		if file.Name != w.sheetPath {
			if err := writer.Copy(file); err != nil {
				return nil, err
			}
			continue
		}
		header := file.FileHeader
		// 原目标部件可能带有依赖原长度的 ZIP64 扩展字段。
		header.Extra = nil
		header.Method = zip.Deflate
		out, err := writer.CreateHeader(&header)
		if err != nil {
			return nil, err
		}
		if _, err = out.Write(modified); err != nil {
			return nil, err
		}
	}
	if err := writer.Close(); err != nil {
		return nil, err
	}
	return output.Bytes(), nil
}

func (w *workbook) verifyExport(name string, data []byte) error {
	reread, err := mappedWorkbook(name, data, w.mapping)
	if err != nil {
		return err
	}
	if reread.sheetPath != w.sheetPath || reread.sheet != w.sheet || len(reread.slots) != len(w.slots) {
		return errors.New("重读后的工作表或登记位置发生变化")
	}
	for index, before := range w.slots {
		before.changed = false
		before.originalCode = before.code
		if reread.slots[index] != before {
			return fmt.Errorf("第 %d 行重读结果不一致", before.row)
		}
	}
	return nil
}
