package dev.mygo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ProvisionRegressionTest {
    private fun frame(subType: Int, payload: ByteArray, fragmented: Boolean = false): ByteArray =
        byteArrayOf(((subType shl 2) or 1).toByte(), if (fragmented) Blufi.CTRL_FRAG.toByte() else 0,
            0, payload.size.toByte()) + payload

    @Test fun reassemblesNegotiationWithoutMixingReportTypes() {
        val reports = BlufiReports()
        val payload = ByteArray(128) { it.toByte() }
        for (offset in 0 until 120 step 12) {
            val fragment = byteArrayOf((128 - offset).toByte(), 0) + payload.copyOfRange(offset, offset + 12)
            assertNull(reports.accept(frame(Blufi.SUBTYPE_NEG, fragment, true), null))
        }
        assertTrue((reports.accept(frame(Blufi.SUBTYPE_WIFI_STATUS, ByteArray(4)), null) as BlufiReport.Wifi).outcome.success)
        val reply = reports.accept(frame(Blufi.SUBTYPE_NEG, payload.copyOfRange(120, 128)), null) as BlufiReport.Negotiated
        assertArrayEquals(payload, reply.payload)
    }

    @Test fun unknownReportsRequireReviewAndMustNotRetry() = runBlocking {
        val report = BlufiReports().accept(frame(Blufi.SUBTYPE_WIFI_STATUS, byteArrayOf(1,2,0,0)),null) as BlufiReport.Wifi
        assertFalse(report.outcome.success)
        assertEquals(listOf(1),runBatch(listOf("A"),1,true,{_,_->report.outcome},{_,attempts,_->attempts}))
    }

    @Test fun wifiAndErrorReportsMatchBaseline() {
        val reports = BlufiReports()
        fun result(kind: Int, payload: ByteArray) =
            (reports.accept(frame(kind, payload), null) as BlufiReport.Wifi).outcome
        assertFalse(result(Blufi.SUBTYPE_WIFI_STATUS, ByteArray(3)).success)
        assertTrue(result(Blufi.SUBTYPE_WIFI_STATUS, ByteArray(4)).success)
        val error = result(Blufi.SUBTYPE_ERROR_REPORT, byteArrayOf(1, 0))
        assertFalse(error.success)
        assertTrue(error.message.contains("码 1，2 字节"))
        assertTrue(error.message.contains("checksum"))
        assertTrue(result(Blufi.SUBTYPE_ERROR_REPORT, byteArrayOf()).message.contains("码 255"))
        assertNull(reports.accept(byteArrayOf(1, 0), null))
    }

    @Test fun notificationRetriesBackOffAndStopOnSuccessOrExhaustion() = runBlocking {
        val delays = mutableListOf<Long>()
        assertTrue(retryNotification({ delays.add(it) }) { it == 3 })
        assertEquals(listOf(250L, 500L), delays)
        delays.clear()
        assertFalse(retryNotification({ delays.add(it) }) { false })
        assertEquals(listOf(250L, 500L, 750L), delays)
    }

    @Test fun limitsParallelismRetriesOnceAndPreservesResultOrder() = runBlocking {
        var active = 0
        var peak = 0
        val results = runBatch(listOf("A", "B", "C"), 2, true,
            attempt = { address, iteration ->
                active++
                peak = maxOf(active, peak)
                delay(5)
                active--
                if (address == "B" || (address == "A" && iteration == 2)) ProvisionOutcome.ok()
                else ProvisionOutcome.fail("失败")
            },
            completed = { address, attempts, result -> Triple(address, attempts, result.success) },
        )
        assertEquals(2, peak)
        assertEquals(listOf(Triple("A", 2, true), Triple("B", 1, true), Triple("C", 2, false)), results)
    }

    @Test fun cancellationStopsActiveAndQueuedDevicesWithoutRetry() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val attempts = mutableListOf<Pair<String, Int>>()
            val finished = mutableListOf<String>()
            val batch = launch {
                runBatch(listOf("A", "B"), 1, true,
                    attempt = { address, attempt ->
                        attempts.add(address to attempt)
                        started.complete(Unit)
                        awaitCancellation()
                    },
                    completed = { address, _, _ -> finished.add(address) },
                )
            }
            started.await()
            batch.cancelAndJoin()
            assertEquals(listOf("A" to 1), attempts)
            assertTrue(finished.isEmpty())
        }
    }
}
