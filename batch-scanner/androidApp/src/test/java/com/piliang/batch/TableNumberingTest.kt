package com.piliang.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TableNumberingTest {
    @Test
    fun skipsEverySerialContainingFourWithoutChangingCountOrPrefix() {
        assertEquals(
            listOf("4A038", "4A039", "4A050", "4A051", "4A052"),
            NumberingRule(prefix = "4A", start = "38", width = "3", skipFour = true).labels(5, "房号"),
        )
        assertEquals(listOf("03床", "04床"), NumberingRule(start = "3", suffix = "床").labels(2, "床号"))
    }

    @Test
    fun roomModeIgnoresBedFieldsAndRejectsOversizedTables() {
        val draft = TableDraft(name = "楼层.xlsx", roomCount = "4", hasBeds = false, bedCount = "")
        assertEquals(TableLayout("楼层.xlsx", listOf("01", "02", "03", "04"), emptyList()), draft.prepare())
        assertThrows(IllegalArgumentException::class.java) { draft.copy(roomCount = "0").prepare() }
        assertThrows(IllegalArgumentException::class.java) {
            draft.copy(roomCount = "101", hasBeds = true, bedCount = "100").prepare()
        }
    }
}
