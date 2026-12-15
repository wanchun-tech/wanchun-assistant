package main

import (
	"archive/zip"
	"bytes"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
)

const (
	mainNS       = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
	strictMainNS = "http://purl.oclc.org/ooxml/spreadsheetml/main"
	officeNS     = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
	strictOffice = "http://purl.oclc.org/ooxml/officeDocument/relationships"
	packageNS    = "http://schemas.openxmlformats.org/package/2006/relationships"
	fileLimit    = 32 << 20
	xmlLimit     = 16 << 20
)

type element struct {
	xml.StartElement
	start, openEnd, closeStart, end int
	children                        []*element
	text                            strings.Builder
}

// 解析使用展开后的命名空间，导出使用原始字节区间保留前缀及旁支内容。
func parseXML(data []byte) (*element, error) {
	decoder := xml.NewDecoder(bytes.NewReader(data))
	var root *element
	var stack []*element
	for {
		start := int(decoder.InputOffset())
		token, err := decoder.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, err
		}
		end := int(decoder.InputOffset())
		switch value := token.(type) {
		case xml.StartElement:
			node := &element{StartElement: value.Copy(), start: start, openEnd: end}
			if len(stack) == 0 {
				if root != nil {
					return nil, errors.New("XML 含多个根元素")
				}
				root = node
			} else {
				parent := stack[len(stack)-1]
				parent.children = append(parent.children, node)
			}
			if len(stack) >= 128 {
				return nil, errors.New("XML 嵌套过深")
			}
			stack = append(stack, node)
		case xml.EndElement:
			node := stack[len(stack)-1]
			node.closeStart, node.end = start, end
			stack = stack[:len(stack)-1]
		case xml.CharData:
			if len(stack) != 0 {
				stack[len(stack)-1].text.Write(value)
			}
		}
	}
	if root == nil {
		return nil, errors.New("XML 缺少根元素")
	}
	return root, nil
}

func (e *element) attr(space, name string) string {
	for _, attr := range e.Attr {
		if attr.Name == (xml.Name{Space: space, Local: name}) {
			return attr.Value
		}
	}
	return ""
}

func (e *element) isSheetElement(name string) bool {
	return e.Name.Local == name && (e.Name.Space == mainNS || e.Name.Space == strictMainNS)
}

func (e *element) sheetChildren(name string) []*element {
	var children []*element
	for _, child := range e.children {
		if child.isSheetElement(name) {
			children = append(children, child)
		}
	}
	return children
}

func (e *element) sheetChild(name string) *element {
	for _, child := range e.children {
		if child.isSheetElement(name) {
			return child
		}
	}
	return nil
}

func (e *element) appendText(name string, text *strings.Builder) {
	if e.isSheetElement(name) {
		text.WriteString(e.text.String())
	}
	for _, child := range e.children {
		child.appendText(name, text)
	}
}

func part(file *zip.File) ([]byte, error) {
	if file == nil {
		return nil, errors.New("缺少 XLSX 部件")
	}
	if file.UncompressedSize64 > xmlLimit {
		return nil, fmt.Errorf("XLSX 部件过大（%s）", file.Name)
	}
	in, err := file.Open()
	if err != nil {
		return nil, err
	}
	defer in.Close()
	data, err := io.ReadAll(io.LimitReader(in, xmlLimit+1))
	if len(data) > xmlLimit {
		return nil, fmt.Errorf("XLSX 部件过大（%s）", file.Name)
	}
	return data, err
}

func openZIP(data []byte) (*zip.Reader, map[string]*zip.File, error) {
	if len(data) > fileLimit {
		return nil, nil, errors.New("XLSX 文件超过 32 MiB")
	}
	reader, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		return nil, nil, err
	}
	files := make(map[string]*zip.File)
	for _, file := range reader.File {
		if files[file.Name] != nil {
			return nil, nil, fmt.Errorf("XLSX 含重复部件（%s）", file.Name)
		}
		files[file.Name] = file
	}
	return reader, files, nil
}

type slot struct {
	building, floor    string
	row, column        int
	room, bed, device  string
	code, originalCode string
	changed            bool
}

type workbook struct {
	detected               mapping
	mapping                mapping
	name, sheet, sheetPath string
	source                 []byte
	slots                  []slot
}

type mapping struct {
	Sheet                                           string
	Header, Building, Floor, Room, Bed, Code, Model int
	Mixed                                           bool
}

func readWorkbook(name string, data []byte) (*workbook, error) {
	return mappedWorkbook(name, data, mapping{})
}
func mappedWorkbook(name string, data []byte, m mapping) (*workbook, error) {
	_, files, err := openZIP(data)
	if err != nil {
		return nil, err
	}
	read := func(name string) (*element, error) {
		raw, err := part(files[name])
		if err != nil {
			return nil, fmt.Errorf("%s：%w", name, err)
		}
		return parseXML(raw)
	}
	manifest, err := read("xl/workbook.xml")
	if err != nil {
		return nil, err
	}
	rels, err := read("xl/_rels/workbook.xml.rels")
	if err != nil {
		return nil, err
	}
	paths := make(map[string]string)
	for _, rel := range rels.children {
		kind := rel.attr("", "Type")
		target := strings.TrimLeft(rel.attr("", "Target"), "/")
		if rel.Name != (xml.Name{Space: packageNS, Local: "Relationship"}) ||
			(kind != officeNS+"/worksheet" && kind != strictOffice+"/worksheet") ||
			rel.attr("", "TargetMode") == "External" || target == "" {
			continue
		}
		if !strings.HasPrefix(target, "xl/") {
			target = "xl/" + target
		}
		paths[rel.attr("", "Id")] = strings.TrimPrefix(path.Clean("/"+target), "/")
	}
	var shared []string
	if files["xl/sharedStrings.xml"] != nil {
		sst, err := read("xl/sharedStrings.xml")
		if err != nil {
			return nil, err
		}
		for _, item := range sst.sheetChildren("si") {
			var text strings.Builder
			item.appendText("t", &text)
			shared = append(shared, text.String())
		}
	}
	if sheets := manifest.sheetChild("sheets"); sheets != nil {
		for _, sheet := range sheets.sheetChildren("sheet") {
			if m.Sheet != "" && m.Sheet != sheet.attr("", "name") {
				continue
			}
			id := sheet.attr(officeNS, "id")
			if id == "" {
				id = sheet.attr(strictOffice, "id")
			}
			if id == "" {
				id = sheet.attr("", "id")
			}
			sheetPath := paths[id]
			if files[sheetPath] == nil {
				continue
			}
			page, err := read(sheetPath)
			if err != nil {
				return nil, err
			}
			var detected mapping
			if slots := mappedSlots(page.sheetChild("sheetData"), shared, m, &detected); len(slots) > 0 {
				return &workbook{detected: detected, mapping: m, name: name, source: data, sheet: sheet.attr("", "name"), sheetPath: sheetPath, slots: slots}, nil
			}
		}
	}
	return nil, errors.New("未找到含房间号、设备编码且有登记位置的工作表")
}

func rowNumber(row *element, index int) int {
	value, err := strconv.ParseUint(row.attr("", "r"), 10, 32)
	if err == nil && value > 0 && value <= 1048576 {
		return int(value)
	}
	return index + 1
}

func cellColumn(cell *element, index int) int {
	value := 0
	for _, ch := range strings.ToUpper(cell.attr("", "r")) {
		if ch < 'A' || ch > 'Z' {
			break
		}
		value = value*26 + int(ch-'A'+1)
		if value > 16384 {
			return index + 1
		}
	}
	if value == 0 {
		return index + 1
	}
	return value
}

var integerDecimal = regexp.MustCompile(`^-?[0-9]+\.0+$`)

func cellText(cell *element, shared []string) string {
	var text strings.Builder
	switch cell.attr("", "t") {
	case "inlineStr":
		cell.appendText("t", &text)
	case "s":
		if value := cell.sheetChild("v"); value != nil {
			index, err := strconv.Atoi(strings.TrimSpace(value.text.String()))
			if err == nil && index >= 0 && index < len(shared) {
				return strings.TrimSpace(shared[index])
			}
		}
	default:
		cell.appendText("v", &text)
		value := strings.TrimSpace(text.String())
		if integerDecimal.MatchString(value) {
			value, _, _ = strings.Cut(value, ".")
		}
		return value
	}
	return strings.TrimSpace(text.String())
}

func mappedSlots(data *element, shared []string, m mapping, detected ...*mapping) []slot {
	if data == nil {
		return nil
	}
	rows := make(map[int]map[int]string)
	for index, row := range data.sheetChildren("row") {
		number := rowNumber(row, index)
		if rows[number] == nil {
			rows[number] = make(map[int]string)
		}
		for index, cell := range row.sheetChildren("c") {
			rows[number][cellColumn(cell, index)] = cellText(cell, shared)
		}
	}
	order := make([]int, 0, len(rows))
	for row := range rows {
		order = append(order, row)
	}
	slices.Sort(order)
	var buildingColumn, floorColumn int
	var header, roomColumn, bedColumn, codeColumn, typeColumn, labelColumn int
	for _, row := range order {
		if m.Header > 0 && row != m.Header {
			continue
		}
		buildingColumn, floorColumn = 0, 0
		if m.Header == 0 && row > 20 {
			break
		}
		roomColumn, bedColumn, codeColumn, typeColumn, labelColumn = 0, 0, 0, 0, 0
		for column, value := range rows[row] {
			switch value {
			case "楼栋", "楼号", "楼栋名称":
				buildingColumn = column
			case "楼层", "所在楼层", "楼层名称":
				floorColumn = column
			case "房间号", "房号", "房间", "房间名称":
				roomColumn = max(roomColumn, column)
			case "床位号", "床号", "床位":
				bedColumn = max(bedColumn, column)
			case "设备编码", "设备编号", "SN", "sn", "设备序列号", "编码":
				codeColumn = max(codeColumn, column)
			case "设备类型", "设备型号":
				typeColumn = max(typeColumn, column)
			case "设备名称", "设备标识":
				labelColumn = max(labelColumn, column)
			}
		}
		for _, pair := range []struct {
			dst *int
			v   int
		}{{&roomColumn, m.Room}, {&bedColumn, m.Bed}, {&codeColumn, m.Code}, {&typeColumn, m.Model}, {&buildingColumn, m.Building}, {&floorColumn, m.Floor}} {
			if pair.v != 0 {
				*pair.dst = max(0, pair.v)
			}
		}
		if codeColumn != 0 && (roomColumn != 0 || m.Mixed) {
			header = row
			break
		}
	}
	if header == 0 {
		return nil
	}
	if len(detected) > 0 {
		*detected[0] = mapping{Header: header, Building: buildingColumn, Floor: floorColumn, Room: roomColumn, Bed: bedColumn, Code: codeColumn, Model: typeColumn, Mixed: m.Mixed}
	}
	var slots []slot
	var room string
	for _, row := range order {
		if row <= header {
			continue
		}
		cells := rows[row]
		roomCell, bed := cells[roomColumn], cells[bedColumn]
		if roomCell != "" {
			room = roomCell
		}
		if (roomColumn == 0 && cells[codeColumn] == "") || (roomColumn != 0 && (room == "" || (bedColumn > 0 && bed == "" && (!m.Mixed || roomCell == "")) || (bedColumn == 0 && roomCell == ""))) {
			continue
		}
		device := strings.TrimSpace(cells[typeColumn] + " " + cells[labelColumn])
		slots = append(slots, slot{building: cells[buildingColumn], floor: cells[floorColumn], device: device, row: row, column: codeColumn, room: room, bed: bed, code: cells[codeColumn], originalCode: cells[codeColumn]})
	}
	return slots
}
