package dev.carlink.launcher

internal object RoutePresentation {
    private val labels = linkedMapOf(
        "Arrival in" to "Прибытие в",
        "Arrival at" to "Прибытие в",
        "Estimated arrival" to "Время прибытия",
        "Remaining time" to "Осталось времени",
        "Remaining distance" to "Осталось ехать",
        "Route details" to "Данные о маршруте",
        "End navigation" to "Завершить",
        "Stop navigation" to "Завершить",
        "Recalculating route" to "Перестроение маршрута"
    )

    fun localize(value: String): String = value.lineSequence().joinToString("\n") { line ->
        val entry = labels.entries.firstOrNull {
            line.equals(it.key, ignoreCase = true) ||
                (line.startsWith(it.key, ignoreCase = true) &&
                    line.getOrNull(it.key.length)?.let { char -> char.isWhitespace() || char == ':' } == true)
        }
        if (entry == null) line else entry.value + line.substring(entry.key.length)
    }

    fun remainingTime(seconds: Long): String? {
        if (seconds < 0) return null
        val minutes = seconds / 60 + if (seconds % 60 != 0L) 1 else 0
        val hours = minutes / 60
        val remainder = minutes % 60
        return if (hours > 0) {
            if (remainder > 0) "$hours ч $remainder мин" else "$hours ч"
        } else "$minutes мин"
    }
}
