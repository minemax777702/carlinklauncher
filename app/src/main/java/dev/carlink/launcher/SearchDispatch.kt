package dev.carlink.launcher

/** All query changes are delivered before submitting that query to the provider. */
internal class SearchDispatch {
    enum class Kind { CHANGE, SUBMIT }
    data class Command(val id: Long, val kind: Kind, val text: String)

    private var sequence = 0L
    private var input = ""
    private var delivered: String? = null
    private var failed: String? = null
    private var submitRequested = false
    private var inFlight: Command? = null

    fun start(text: String, requestInitial: Boolean) {
        clear()
        input = text
        delivered = if (requestInitial) null else text
    }

    fun clear() {
        sequence++
        input = ""
        delivered = null
        failed = null
        submitRequested = false
        inFlight = null
    }

    fun edit(text: String) {
        if (input != text) {
            input = text
            failed = null
            submitRequested = false
        }
    }

    fun submit(text: String) {
        edit(text)
        if (text.isNotBlank()) {
            failed = null
            submitRequested = true
        }
    }

    fun hasPendingChange(): Boolean = delivered != input || inFlight?.kind == Kind.CHANGE

    fun hasPendingSubmit(): Boolean = submitRequested

    fun next(allowSubmit: Boolean = true): Command? {
        if (inFlight != null || failed == input) return null
        val kind = when {
            delivered != input -> Kind.CHANGE
            submitRequested && allowSubmit -> Kind.SUBMIT
            else -> return null
        }
        if (kind == Kind.SUBMIT) submitRequested = false
        return Command(++sequence, kind, input).also { inFlight = it }
    }

    fun complete(command: Command, success: Boolean): Boolean {
        if (inFlight != command) return false
        inFlight = null
        if (success && command.kind == Kind.CHANGE) delivered = command.text
        if (!success && input == command.text) {
            failed = command.text
            submitRequested = false
        }
        return true
    }
}
