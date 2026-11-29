package network.orion.app

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import network.orion.app.scheduling.OrionReconciliationResult

/** Keep the maintenance cursor single-writer while other Core operations can proceed during delivery. */
internal class OrionMaintenancePasses(private val core: Mutex) {
    private val passes = Mutex()

    suspend fun <T : Any> run(
        prepare: suspend () -> T?,
        deliver: suspend (T) -> OrionReconciliationResult,
        finish: suspend (T, OrionReconciliationResult) -> Boolean,
    ): Boolean = passes.withLock {
        val batch = core.withLock { prepare() } ?: return@withLock false
        val delivered = deliver(batch)
        core.withLock { finish(batch, delivered) }
    }
}
