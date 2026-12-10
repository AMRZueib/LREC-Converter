package com.example.lrecconverter.bridge

/**
 * Dedicated observer for [BridgeHost] state changes.
 * Kept separate from Flutter's EventSink publisher slot.
 */
fun interface BridgeStateListener {
    fun onSnapshotChanged(snapshot: BridgeSnapshot)
}

/**
 * Optional execution gate used by [BridgeHost.pumpNext] to require an active
 * foreground service permit before claiming the head of `pendingQueue`.
 *
 * Pure host unit tests can omit this gate (or use [PermissiveExecutionGate])
 * so they run without Android Service dependencies.
 */
interface ForegroundExecutionGate {
    /**
     * Returns true if the host is currently permitted to claim and start a queued attempt.
     */
    fun isClaimPermitted(): Boolean
}

/**
 * Default no-op gate for pure host tests that do not attach a foreground service.
 */
object PermissiveExecutionGate : ForegroundExecutionGate {
    override fun isClaimPermitted(): Boolean = true
}

/**
 * Narrow port representing the existing [BridgeHost] singleton operations needed
 * by the foreground service adapter.
 */
interface ConversionBridgePort {
    fun getSnapshot(): BridgeSnapshot
    fun addStateListener(listener: BridgeStateListener)
    fun removeStateListener(listener: BridgeStateListener)
    fun setForegroundGate(gate: ForegroundExecutionGate?)
    fun resumeQueue(args: Map<String, Any?> = emptyMap())
    fun cancelOperation(args: Map<String, Any?>)
    fun holdQueue(reason: String)
}
