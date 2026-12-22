package dev.carlink.launcher

import java.util.Locale

/** Only replace icons when their meaning is known; keep the provider icon otherwise. */
internal object MapActionGlyph {
    fun resolve(title: String, resourceName: String = ""): String? {
        val label = title.trim().lowercase(Locale.ROOT)
        val resource = resourceName.lowercase(Locale.ROOT)
        return when {
            label in setOf("‹", "назад", "back") -> "chevron-left"
            label in setOf("+", "приблизить", "zoom in") -> "plus"
            label in setOf("−", "-", "отдалить", "zoom out") -> "minus"
            label in setOf("поиск", "найти", "search", "find") || resource.contains("ic_search") -> "search"
            label in setOf("настройки", "settings") || resource.contains("ic_settings") -> "settings"
            label in setOf("избранное", "favorites", "favourites", "закладки") -> "bookmark"
            label in setOf("история", "history", "недавние") -> "history"
            label in setOf("моё местоположение", "мое местоположение", "текущее местоположение") -> "locate-fixed"
            label in setOf("перемещение карты", "pan") -> "move"
            label in setOf("завершить", "end navigation", "stop navigation") -> "circle-x"
            label in setOf("маршрут", "построить маршрут", "route") -> "route"
            label in setOf("данные о маршруте", "route details") -> "list"
            label in setOf("пробки", "traffic") -> "traffic-cone"
            resource.contains("zoom_in") -> "plus"
            resource.contains("zoom_out") -> "minus"
            else -> null
        }
    }
}
