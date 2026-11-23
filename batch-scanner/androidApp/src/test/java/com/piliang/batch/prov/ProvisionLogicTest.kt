package com.piliang.batch.prov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProvisionLogicTest {
    @Test
    fun parsesOneCodePerLineAndDedupes() {
        val codes = ProvisionViewModel.parseCodes(
            "X1_S01B06N772\nX1_S01B06N773\r\nX1_S01B06N772\n\nL4P_S02B03N466",
        )
        assertEquals(listOf("X1_S01B06N772", "X1_S01B06N773", "L4P_S02B03N466"), codes)
    }

    @Test
    fun takesLastTokenWhenPastingTwoColumns() {
        val codes = ProvisionViewModel.parseCodes("3A01\tX1_S01B06N772\n3A01\tX1_S01B06N773")
        assertEquals(listOf("X1_S01B06N772", "X1_S01B06N773"), codes)
    }

    @Test
    fun acceptsCommaAndSemicolonSeparators() {
        val codes = ProvisionViewModel.parseCodes("X1_S01B06N772，X1_S01B06N773；L4P_S02B03N466")
        assertEquals(3, codes.size)
    }

    @Test
    fun catalogCoversFourFloorsAndResolvesEveryCode() {
        assertEquals(listOf("2楼", "3楼", "3A楼", "5楼"), kFloorDevices.map { it.name })
        val all = kFloorDevices.flatMap { it.codes }
        assertEquals(266, all.size)
        assertEquals(all.size, all.toSet().size)
        for (code in all) {
            val location = lookupDevice(code)
            assertNotNull("$code 对不上位置", location)
            assertTrue(isHicarayDevice(code))
        }
    }

    @Test
    fun buildsLocationLabelsLikeTheProvisioningApp() {
        val location = lookupDevice("X1_S01B06N772")
        assertEquals("3A楼", location?.floor)
        assertEquals("3A01", location?.room)
        assertEquals("1", location?.bed)
        assertEquals("3A01 · 1床 · 生命体征 X1", location?.shortLabel)
        assertEquals("3A01-1床 · X1", location?.taskLabel)

        val fall = lookupDevice("L4P_S02B03N466")
        assertEquals(HicarayKind.L4P, fall?.kind)
        assertEquals("3A01 · L4P", fall?.taskLabel)
    }

    @Test
    fun lookupToleratesCaseSeparatorsAndPrefixes() {
        assertEquals("3A01", lookupDevice("x1_s01b06n772")?.room)
        assertEquals("3A01", lookupDevice("X1-S01B06N772")?.room)
        assertEquals("3A01", lookupDevice(" X1_S01B06N772 ")?.room)
    }

    @Test
    fun sanitizesScannedWifiNames() {
        val names = WifiScanner.sanitizeWifiNames(
            listOf("WANCHUN-2.4G", "  WANCHUN-2.4G ", "", null, "<unknown ssid>", "OFFICE-5G", "<Unknown SSID>"),
        )
        assertEquals(listOf("OFFICE-5G", "WANCHUN-2.4G"), names)
    }

    @Test
    fun skips4gModelsAndUnknownNames() {
        assertFalse(isHicarayDevice("X1LTE_S01B06N001"))
        assertFalse(isHicarayDevice("L4PLTE_S02B03N001"))
        assertFalse(isHicarayDevice("SOS_864035062251161"))
        assertTrue(isHicarayDevice("X2_S01B06N001"))
    }
}
