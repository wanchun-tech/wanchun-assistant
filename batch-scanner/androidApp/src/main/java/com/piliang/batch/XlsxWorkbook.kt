package com.piliang.batch

import com.piliang.batch.shared.OfflineSlot
import com.piliang.batch.shared.OfflineTable
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

object XlsxWorkbook {
    private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    internal fun create(file: File, layout: TableLayout) {
        val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val packageNs = "http://schemas.openxmlformats.org/package/2006"
        val partType = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        val headers = if (layout.beds.isEmpty()) listOf("房间号", "设备编码")
            else listOf("房间号", "床位号", "设备编码")
        val sheet = buildString {
            append("""<worksheet xmlns="$main"><sheetData>""")
            appendTableRow(1, headers)
            var row = 2
            for (room in layout.rooms) {
                if (layout.beds.isEmpty()) appendTableRow(row++, listOf(room))
                else for (bed in layout.beds) appendTableRow(row++, listOf(room, bed))
            }
            append("</sheetData></worksheet>")
        }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun part(path: String, xml: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(xml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            part("[Content_Types].xml", """
                <Types xmlns="$packageNs/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/xl/workbook.xml" ContentType="$partType.sheet.main+xml"/>
                  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="$partType.worksheet+xml"/>
                </Types>
            """.trimIndent())
            part("_rels/.rels", """<Relationships xmlns="$packageNs/relationships">
                <Relationship Id="rId1" Type="$REL_NS/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""")
            part("xl/workbook.xml", """<workbook xmlns="$main" xmlns:r="$REL_NS"><sheets>
                <sheet name="设备登记" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            part("xl/_rels/workbook.xml.rels", """<Relationships xmlns="$packageNs/relationships">
                <Relationship Id="rId1" Type="$REL_NS/worksheet" Target="worksheets/sheet1.xml"/>
                </Relationships>""")
            part("xl/worksheets/sheet1.xml", sheet)
        }
    }

    private fun StringBuilder.appendTableRow(row: Int, values: List<String>) {
        append("""<row r="$row">""")
        values.forEachIndexed { index, value ->
            val escaped = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val ref = columnRef(index + 1) + row
            append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">$escaped</t></is></c>""")
        }
        append("</row>")
    }

    fun parse(file: File, id: String, displayName: String, importedAt: Long): OfflineTable {
        ZipFile(file).use { zip ->
            val workbook = readXml(zip, "xl/workbook.xml")
            val relationships = descendants(readXml(zip, "xl/_rels/workbook.xml.rels"), "Relationship")
                .filter { it.getAttribute("Type").endsWith("/worksheet") && it.getAttribute("TargetMode") != "External" }
                .associate { it.getAttribute("Id") to normalizeZipPath(it.getAttribute("Target")) }
            val strings = if (zip.getEntry("xl/sharedStrings.xml") != null)
                readSharedStrings(readXml(zip, "xl/sharedStrings.xml")) else emptyList()
            for (sheet in descendants(workbook, "sheet")) {
                val sheetPath = relationships[sheet.getAttributeNS(REL_NS, "id").ifBlank { attributeByLocalName(sheet, "id") }]
                    ?: continue
                val name = sheet.getAttribute("name")
                val rows = parseRows(readXml(zip, sheetPath), strings)
                parseTable(rows, id, displayName, importedAt, name, sheetPath)?.let { return it }
            }
            error("未找到含“房间号”和“设备编码”且有可登记位置的工作表")
        }
    }

    private fun parseTable(
        rows: Map<Int, Map<Int, String>>, id: String, displayName: String, importedAt: Long,
        sheetName: String, sheetPath: String,
    ): OfflineTable? {
        var header = -1
        var roomColumn = -1
        var bedColumn = -1
        var codeColumn = -1
        for ((rowNumber, cells) in rows.toSortedMap()) {
            if (rowNumber > 20) break
            val labels = cells.mapValues { it.value.trim() }
            val room = labels.entries.firstOrNull { it.value == "房间号" }?.key
            val code = labels.entries.firstOrNull { it.value == "设备编码" || it.value == "设备编号" }?.key
            if (room != null && code != null) {
                header = rowNumber
                roomColumn = room
                codeColumn = code
                bedColumn = labels.entries.firstOrNull { it.value == "床位号" }?.key ?: -1
                break
            }
        }
        if (header <= 0) return null

        val hasBeds = bedColumn > 0
        var currentRoom = ""
        val slots = ArrayList<OfflineSlot>()
        for (rowNumber in (header + 1)..(rows.keys.maxOrNull() ?: header)) {
            val cells = rows[rowNumber].orEmpty()
            val roomCell = cells[roomColumn]?.trim().orEmpty()
            if (roomCell.isNotBlank()) currentRoom = roomCell
            val bed = if (hasBeds) cells[bedColumn]?.trim().orEmpty() else ""
            if (currentRoom.isBlank() || (hasBeds && bed.isBlank())) continue
            if (!hasBeds && roomCell.isBlank()) continue
            slots.add(OfflineSlot(
                sheet = sheetName,
                row = rowNumber,
                column = codeColumn,
                room = currentRoom,
                bed = bed,
                deviceId = cells[codeColumn]?.trim().orEmpty(),
            ))
        }
        if (slots.isEmpty()) return null
        return OfflineTable(
            id = id,
            name = displayName,
            sheetName = sheetName,
            sheetPath = sheetPath,
            hasBeds = hasBeds,
            importedAt = importedAt,
            slots = slots,
        )
    }

    fun export(source: File, table: OfflineTable, output: OutputStream) {
        ZipFile(source).use { zip ->
            val changes = table.slots.filter { it.createdAt > 0 && it.deviceId.isNotBlank() }
            if (changes.isEmpty()) {
                source.inputStream().use { it.copyTo(output) }
                return
            }
            val doc = readXml(zip, table.sheetPath)
            val sheetData = descendants(doc, "sheetData").firstOrNull()
                ?: error("工作表结构不完整")
            changes.forEach { slot ->
                writeCell(doc, sheetData, slot.row, slot.column, slot.deviceId)
            }
            val sheetBytes = serialize(doc)
            ZipOutputStream(output).use { zipOut ->
                for (entry in zip.entries()) {
                    val newEntry = ZipEntry(entry.name)
                    newEntry.time = entry.time
                    zipOut.putNextEntry(newEntry)
                    if (entry.name == table.sheetPath) {
                        zipOut.write(sheetBytes)
                    } else if (!entry.isDirectory) {
                        zip.getInputStream(entry).use { it.copyTo(zipOut) }
                    }
                    zipOut.closeEntry()
                }
            }
        }
    }

    private fun parseRows(doc: Document, strings: List<String>): Map<Int, Map<Int, String>> {
        val result = sortedMapOf<Int, MutableMap<Int, String>>()
        descendants(doc, "row").forEachIndexed { fallbackRow, rowElement ->
            val rowNumber = rowElement.getAttribute("r").toIntOrNull() ?: (fallbackRow + 1)
            val cells = sortedMapOf<Int, String>()
            elements(rowElement, "c").forEachIndexed { fallbackColumn, cell ->
                val ref = cell.getAttribute("r")
                val column = if (ref.isNotBlank()) columnFromRef(ref) else fallbackColumn + 1
                cells[column] = cellValue(cell, strings)
            }
            result[rowNumber] = cells
        }
        return result
    }

    private fun cellValue(cell: Element, strings: List<String>): String {
        val type = cell.getAttribute("t")
        if (type == "inlineStr") {
            return descendants(cell, "t").joinToString("") { it.textContent.orEmpty() }
        }
        val value = elements(cell, "v").firstOrNull()?.textContent.orEmpty()
        return when (type) {
            "s" -> value.toIntOrNull()?.let { strings.getOrNull(it) }.orEmpty()
            else -> normalizeNumber(value)
        }
    }

    private fun normalizeNumber(value: String): String {
        if (value.matches(Regex("""^-?\d+\.0+$"""))) return value.substringBefore('.')
        return value
    }

    private fun readSharedStrings(doc: Document): List<String> = elements(doc.documentElement, "si").map { item ->
        descendants(item, "t").joinToString("") { it.textContent.orEmpty() }
    }

    private fun writeCell(doc: Document, sheetData: Element, rowNumber: Int, column: Int, value: String) {
        val namespace = doc.documentElement.namespaceURI
        val row = elements(sheetData, "row").firstOrNull { it.getAttribute("r").toIntOrNull() == rowNumber }
            ?: createRow(doc, sheetData, namespace, rowNumber)
        val ref = columnRef(column) + rowNumber
        val cell = elements(row, "c").firstOrNull { it.getAttribute("r") == ref }
            ?: createCell(doc, row, namespace, ref, column)
        while (cell.firstChild != null) cell.removeChild(cell.firstChild)
        if (value.isBlank()) {
            cell.removeAttribute("t")
            return
        }
        cell.setAttribute("t", "inlineStr")
        val inline = create(doc, namespace, "is")
        val text = create(doc, namespace, "t")
        text.setAttributeNS(XML_NS, "xml:space", "preserve")
        text.appendChild(doc.createTextNode(value))
        inline.appendChild(text)
        cell.appendChild(inline)
    }

    private fun createRow(doc: Document, sheetData: Element, namespace: String?, rowNumber: Int): Element {
        val row = create(doc, namespace, "row")
        row.setAttribute("r", rowNumber.toString())
        val before = elements(sheetData, "row").firstOrNull {
            (it.getAttribute("r").toIntOrNull() ?: Int.MAX_VALUE) > rowNumber
        }
        if (before == null) sheetData.appendChild(row) else sheetData.insertBefore(row, before)
        return row
    }

    private fun createCell(doc: Document, row: Element, namespace: String?, ref: String, column: Int): Element {
        val cell = create(doc, namespace, "c")
        cell.setAttribute("r", ref)
        val before = elements(row, "c").firstOrNull {
            val otherRef = it.getAttribute("r")
            otherRef.isNotBlank() && columnFromRef(otherRef) > column
        }
        if (before == null) row.appendChild(cell) else row.insertBefore(cell, before)
        return cell
    }

    private fun create(doc: Document, namespace: String?, name: String): Element =
        if (namespace.isNullOrBlank()) doc.createElement(name) else doc.createElementNS(namespace, name)

    private fun columnRef(column: Int): String {
        var value = column
        val result = StringBuilder()
        while (value > 0) {
            value--
            result.append(('A'.code + value % 26).toChar())
            value /= 26
        }
        return result.reverse().toString()
    }

    private fun columnFromRef(ref: String): Int {
        var result = 0
        for (char in ref) {
            if (!char.isLetter()) break
            result = result * 26 + (char.uppercaseChar() - 'A' + 1)
        }
        return result
    }

    private fun readXml(zip: ZipFile, path: String): Document {
        val entry = zip.getEntry(path) ?: error("缺少 $path")
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            try {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (_: javax.xml.parsers.ParserConfigurationException) {
                // Android's built-in parser does not implement this optional feature.
            }
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw org.xml.sax.SAXException("Excel XML 包含外部实体") }
        }
        return zip.getInputStream(entry).use { builder.parse(it) }
    }

    private fun serialize(doc: Document): ByteArray {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        val output = java.io.ByteArrayOutputStream()
        transformer.transform(DOMSource(doc), StreamResult(output))
        return output.toByteArray()
    }

    private fun elements(parent: Node, localName: String): List<Element> {
        val nodes = parent.childNodes
        val result = ArrayList<Element>()
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node is Element && (node.localName == localName || node.nodeName == localName)) result.add(node)
        }
        return result
    }

    private fun descendants(parent: Node, localName: String): List<Element> {
        val result = ArrayList<Element>()
        fun walk(node: Node) {
            val children = node.childNodes
            for (index in 0 until children.length) {
                val child = children.item(index)
                if (child is Element) {
                    if (child.localName == localName || child.nodeName == localName) result.add(child)
                    walk(child)
                }
            }
        }
        walk(parent)
        return result
    }

    private fun attributeByLocalName(element: Element, name: String): String {
        val attrs = element.attributes
        for (index in 0 until attrs.length) {
            val attr = attrs.item(index)
            if (attr.localName == name) return attr.nodeValue.orEmpty()
        }
        return ""
    }

    private fun normalizeZipPath(target: String): String {
        val raw = target.removePrefix("/")
        val path = if (raw.startsWith("xl/")) raw else "xl/$raw"
        return java.nio.file.Paths.get(path).normalize().toString().replace("\\", "/")
    }
}
