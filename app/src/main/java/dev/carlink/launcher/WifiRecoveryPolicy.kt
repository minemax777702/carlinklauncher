package dev.carlink.launcher

/** Limits reuse of a group and backs off repeated connection failures. */
internal class WifiRecoveryPolicy {
    private var delayMs = 3000L
    private var groupAttempts = 0

    fun nextDelay(): Long = delayMs.also { delayMs = (delayMs * 2).coerceAtMost(30_000L) }

    fun tryExistingGroup(available: Boolean): Boolean {
        if (!available || groupAttempts >= 2) return false
        groupAttempts++
        return true
    }

    fun newGroup() { groupAttempts = 0 }

    fun connectionStable() {
        delayMs = 3000L
        newGroup()
    }
}
