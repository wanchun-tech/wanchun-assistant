package main

import (
	"archive/zip"
	"bytes"
	"encoding/xml"
	"fmt"
	"strconv"
	"strings"
	"unicode"
)

const maxTableRows = 10_000

type numberingRule struct {
	prefix, start, width, suffix string
	skipFour                     bool
	replaceFour                  string
}

func (rule numberingRule) labels(count int) ([]string, error) {
	for _, affix := range []string{rule.prefix, rule.suffix} {
		if len([]rune(affix)) > 32 || strings.ContainsFunc(affix, unicode.IsControl) {
			return nil, fmt.Errorf("编号前后缀各限 32 字，不能包含控制字符")
		}
	}
	number, err := strconv.Atoi(strings.TrimSpace(rule.start))
	if err != nil || number < 0 || number > 999_999_999 {
		return nil, fmt.Errorf("起始序号须在 0 到 999999999 之间")
	}
	width, err := strconv.Atoi(strings.TrimSpace(rule.width))
	if err != nil || width < 0 || width > 9 {
		return nil, fmt.Errorf("补零位数须在 0 到 9 之间")
	}
	replacement := strings.TrimSpace(rule.replaceFour)
	if rule.replaceFour != "" && (replacement == "" || strings.ContainsAny(replacement, "4 \r\n\t") || len([]rune(replacement)) > 8 || strings.ContainsFunc(replacement, unicode.IsControl)) {
		return nil, fmt.Errorf("替代内容须为 1–8 字，不能含 4 或空格")
	}
	seen := map[string]bool{}
	labels := make([]string, 0, count)
	for len(labels) < count {
		if digits := strconv.Itoa(number); rule.skipFour {
			if at := strings.IndexByte(digits, '4'); at >= 0 {
				number, _ = strconv.Atoi(digits[:at] + "5" + strings.Repeat("0", len(digits)-at-1))
			}
		}
		digits := fmt.Sprintf("%0*d", width, number)
		if replacement != "" {
			digits = strings.ReplaceAll(digits, "4", replacement)
		}
		label := strings.TrimSpace(rule.prefix) + digits + strings.TrimSpace(rule.suffix)
		if seen[label] {
			return nil, fmt.Errorf("替代后编号 %s 重复，请调整替代内容", label)
		}
		seen[label] = true
		labels = append(labels, label)
		number++
	}
	return labels, nil
}

func tableCount(input string) (int, error) {
	count, err := strconv.Atoi(strings.TrimSpace(input))
	if err != nil || count < 1 || count > maxTableRows {
		return 0, fmt.Errorf("数量须在 1 到 %d 之间", maxTableRows)
	}
	return count, nil
}

func makeWorkbook(name string, rooms, beds []string) (*workbook, error) {
	name = strings.TrimSpace(name)
	if strings.HasSuffix(strings.ToLower(name), ".xlsx") {
		name = strings.TrimSpace(name[:len(name)-5])
	}
	if name == "" || len([]rune(name)) > 80 || strings.ContainsAny(name, "\\/:*?\"<>|") || strings.ContainsFunc(name, unicode.IsControl) {
		return nil, fmt.Errorf("请输入 1 至 80 字的有效表名")
	}
	if len(rooms) == 0 || len(rooms)*max(1, len(beds)) > maxTableRows {
		return nil, fmt.Errorf("一张表须有 1 到 %d 个登记位置", maxTableRows)
	}
	return makeRows(name, rooms, beds, nil)
}
func makeRows(name string, rooms, beds []string, custom [][]string) (*workbook, error) {
	var sheet bytes.Buffer
	fmt.Fprintf(&sheet, `<worksheet xmlns="%s"><sheetData>`, mainNS)
	row := 0
	writeRow := func(values ...string) {
		row++
		fmt.Fprintf(&sheet, `<row r="%d">`, row)
		for index, value := range values {
			fmt.Fprintf(&sheet, `<c r="%c%d" t="inlineStr"><is><t xml:space="preserve">`, 'A'+index, row)
			_ = xml.EscapeText(&sheet, []byte(value))
			sheet.WriteString("</t></is></c>")
		}
		sheet.WriteString("</row>")
	}
	if custom != nil {
		for _, r := range custom {
			writeRow(r...)
		}
	} else if len(beds) == 0 {
		writeRow("房间号", "设备编码")
		for _, room := range rooms {
			writeRow(room, "")
		}
	} else {
		writeRow("房间号", "床位号", "设备编码")
		for _, room := range rooms {
			for _, bed := range beds {
				writeRow(room, bed, "")
			}
		}
	}
	sheet.WriteString("</sheetData></worksheet>")

	var data bytes.Buffer
	writer := zip.NewWriter(&data)
	parts := []struct{ path, content string }{
		{"[Content_Types].xml", `<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>`},
		{"_rels/.rels", fmt.Sprintf(`<Relationships xmlns="%s"><Relationship Id="rId1" Type="%s/officeDocument" Target="xl/workbook.xml"/></Relationships>`, packageNS, officeNS)},
		{"xl/workbook.xml", fmt.Sprintf(`<workbook xmlns="%s" xmlns:r="%s"><sheets><sheet name="设备登记" sheetId="1" r:id="rId1"/></sheets></workbook>`, mainNS, officeNS)},
		{"xl/_rels/workbook.xml.rels", fmt.Sprintf(`<Relationships xmlns="%s"><Relationship Id="rId1" Type="%s/worksheet" Target="worksheets/sheet1.xml"/></Relationships>`, packageNS, officeNS)},
		{"xl/worksheets/sheet1.xml", sheet.String()},
	}
	for _, part := range parts {
		entry, err := writer.Create(part.path)
		if err != nil {
			return nil, err
		}
		if _, err := entry.Write([]byte(part.content)); err != nil {
			return nil, err
		}
	}
	if err := writer.Close(); err != nil {
		return nil, err
	}
	return mappedWorkbook(name+".xlsx", data.Bytes(), mapping{Mixed: custom != nil})
}
