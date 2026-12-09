package dev.mygo

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class ProvisionOutcome(val success: Boolean, val message: String) {
    companion object {
        fun ok(message: String = "已联网") = ProvisionOutcome(true, message)
        fun fail(message: String) = ProvisionOutcome(false, message)
    }

    val text: String get() = if (success) "成功：$message" else "失败：$message"
}

internal suspend fun <T> runBatch(
    addresses: List<String>,
    concurrency: Int,
    retryOnce: Boolean,
    attempt: suspend (String, Int) -> ProvisionOutcome,
    completed: (String, Int, ProvisionOutcome) -> T,
): List<T> = coroutineScope {
    val gate = Semaphore(concurrency)
    addresses.map { address ->
        async {
            gate.withPermit {
                var count = 1
                var outcome = attempt(address, count)
                if (!outcome.success && retryOnce) {
                    ensureActive()
                    count++
                    outcome = attempt(address, count)
                }
                ensureActive()
                completed(address, count, outcome)
            }
        }
    }.awaitAll()
}
