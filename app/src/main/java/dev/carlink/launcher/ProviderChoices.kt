package dev.carlink.launcher

/** Keep an acknowledged choice visible while the provider still returns an older template. */
internal class ProviderChoices {
    data class Choice(val token: Long, val value: Int, val acknowledged: Boolean)
    private var screen: String? = null
    private var sequence = 0L
    private val changes = mutableMapOf<String, Choice>()

    fun enter(scope: String) {
        if (screen != scope) {
            screen = scope
            changes.clear()
        }
    }

    fun clear() {
        screen = null
        changes.clear()
    }

    fun get(key: String, actual: Int): Choice? {
        val change = changes[key] ?: return null
        if (change.acknowledged && change.value == actual) {
            changes.remove(key)
            return null
        }
        return change
    }

    fun begin(key: String, value: Int): Choice {
        return Choice(++sequence, value, false).also { changes[key] = it }
    }

    fun complete(key: String, token: Long, success: Boolean): Boolean {
        val existing = changes[key] ?: return false
        if (existing.token != token) return false
        if (success) changes[key] = existing.copy(acknowledged = true)
        else changes.remove(key)
        return true
    }
}
