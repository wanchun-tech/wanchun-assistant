package com.piliang.batch

import com.piliang.batch.shared.withAssignment
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XlsxWorkbookTest {
    @Test
    fun importAssignAndExportKeepsOtherCells() {
        val input = javaClass.getResourceAsStream("/sample.xlsx")!!
        val source = File.createTempFile("batch-source", ".xlsx")
        val output = File.createTempFile("batch-output", ".xlsx")
        source.outputStream().use { input.copyTo(it) }

        val table = XlsxWorkbook.parse(source, "test", "sample.xlsx", 1L)
        assertTrue(table.slots.isNotEmpty())
        val originalOther = table.slots.getOrNull(1)?.deviceId
        val first = table.slots.first()
        assertTrue(first.room.isNotBlank())

        val updated = table.withAssignment(first.row, "TEST-DEVICE-001", "TEST-DEVICE-001", 2L)
        output.outputStream().use { XlsxWorkbook.export(source, updated, it) }
        val reparsed = XlsxWorkbook.parse(output, "test2", "output.xlsx", 3L)
        assertEquals("TEST-DEVICE-001", reparsed.slots.first { it.row == first.row }.deviceId)
        assertEquals(originalOther, reparsed.slots.getOrNull(1)?.deviceId)
        assertFalse(reparsed.slots.first().deviceId.isBlank())

        source.delete()
        output.delete()
    }
    @Test
    fun roundTripRealWorkbookWhenProvided() {
        val input = System.getenv("BATCH_VERIFY_INPUT") ?: return
        val output = File(requireNotNull(System.getenv("BATCH_VERIFY_OUTPUT")))
        val source = File(input)
        val table = XlsxWorkbook.parse(source, "real", source.name, 1L)
        val slot = requireNotNull(table.nextSlot) { "验证表需要至少一个空位" }
        val updated = table.withAssignment(slot.row, "000TEST20261118", "000TEST20261118", 2L)
        output.outputStream().use { XlsxWorkbook.export(source, updated, it) }
        val reparsed = XlsxWorkbook.parse(output, "check", output.name, 3L)
        assertEquals(updated.slots.map { it.copy(raw = "", createdAt = 0L) }, reparsed.slots)
        java.util.zip.ZipFile(source).use { original ->
            java.util.zip.ZipFile(output).use { exported ->
                for (entry in original.entries()) {
                    if (entry.name == table.sheetPath || entry.isDirectory) continue
                    val before = original.getInputStream(entry).use { it.readBytes() }
                    val after = exported.getInputStream(exported.getEntry(entry.name)).use { it.readBytes() }
                    org.junit.Assert.assertArrayEquals(entry.name, before, after)
                }
            }
        }
    }

    @Test
    fun createdTablesCanRegisterAndExport() {
        val draft = TableDraft(
            name = "设备登记", roomCount = "4", roomRule = NumberingRule(prefix = "3A", skipFour = true),
            bedCount = "2", bedRule = NumberingRule(start = "3", suffix = "床", skipFour = true),
        )
        for (hasBeds in listOf(false, true)) {
            val layout = draft.copy(hasBeds = hasBeds).prepare()
            val source = File.createTempFile("created-table", ".xlsx")
            val output = File.createTempFile("export-table", ".xlsx")
            try {
                XlsxWorkbook.create(source, layout)
                val table = XlsxWorkbook.parse(source, "created", layout.name, 1L)
                assertEquals(hasBeds, table.hasBeds)
                assertEquals(layout.rowCount, table.slots.size)
                assertEquals(listOf("3A01", "3A02", "3A03", "3A05"), table.slots.map { it.room }.distinct())
                assertTrue(table.slots.all { it.deviceId.isEmpty() })
                val first = requireNotNull(table.nextSlot)
                assertEquals(if (hasBeds) 3 else 2, first.column)
                assertEquals(if (hasBeds) listOf("03床", "05床") else listOf(""), table.slots.map { it.bed }.distinct())
                output.outputStream().use { XlsxWorkbook.export(source, table.withAssignment(first.row, "0007", "0007", 2L), it) }
                val reopened = XlsxWorkbook.parse(output, "exported", layout.name, 3L)
                assertEquals(listOf(first.copy(deviceId = "0007")) + table.slots.drop(1), reopened.slots)
            } finally {
                source.delete()
                output.delete()
            }
        }
    }

}
