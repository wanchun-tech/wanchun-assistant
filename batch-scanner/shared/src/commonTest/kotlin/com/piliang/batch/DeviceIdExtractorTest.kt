package com.piliang.batch.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceIdExtractorTest {
    @Test
    fun extractsKnownJsonKeys() {
        assertEquals("00042", extractDeviceId("{\"device_id\":\"00042\"}"))
        assertEquals("ABC", extractDeviceId("{\"SN\":\"ABC\"}"))
    }

    @Test
    fun extractsQueryAndDecodes() {
        assertEquals("A 1", extractDeviceId("https://example.test/x?deviceId=A%201"))
    }

    @Test
    fun keepsPlainTextAndLeadingZeros() {
        assertEquals("001234", extractDeviceId(" 001234 "))
    }
}
