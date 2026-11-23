package com.piliang.batch

import com.piliang.batch.shared.OfflineTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ExportNamingTest {
    private fun table(name: String) = OfflineTable(
        id = "1",
        name = name,
        sheetName = "Sheet1",
        sheetPath = "xl/worksheets/sheet1.xml",
        hasBeds = true,
        importedAt = 0L,
        slots = emptyList(),
    )

    @Test
    fun appendsSuffixAndDropsExtension() {
        assertEquals("盛通水浸-2楼-已填写.xlsx", exportFileName(table("盛通水浸-2楼.xlsx")))
        assertEquals("3A楼-已填写.xlsx", exportFileName(table("3A楼")))
    }

    @Test
    fun stripsIllegalFileNameCharacters() {
        assertEquals("a_b_c_-已填写.xlsx", exportFileName(table("a/b:c*.xlsx")))
        assertEquals("批量入库-已填写.xlsx", exportFileName(table("   .xlsx")))
    }

    @Test
    fun keepsNameReadableAndShort() {
        val name = exportFileName(table("长".repeat(120) + ".xlsx"))
        assertFalse(name.contains("/"))
        assertEquals(60 + "-已填写.xlsx".length, name.length)
    }
}
