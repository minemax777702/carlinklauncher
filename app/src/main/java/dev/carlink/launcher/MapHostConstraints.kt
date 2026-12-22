package dev.carlink.launcher

/** Limits for actual scrollable views rendered by the CarLink host. */
internal object MapHostConstraints {
    fun limit(contentType: Int): Int = when (contentType) {
        0 -> 30 // List
        1 -> 12 // Grid
        2 -> 30 // Places
        3 -> 8 // Routes
        4 -> 6 // Pane
        else -> 6
    }

    /** 2GIS currently provides an untitled raster recenter action in slot three. */
    fun isLocationAction(title: String, resourceName: String, screen: String, ordinal: Int, raster: Boolean): Boolean {
        val name = "$title $resourceName".lowercase(java.util.Locale.ROOT)
        if (listOf("моё местоположение", "мое местоположение", "текущее местоположение",
                "my_location", "my location", "current_location", "recenter", "locate_fixed").any { it in name }) return true
        // This fallback is specific to the provider and screen confirmed by its action log.
        return title.isBlank() && resourceName.isBlank() && raster &&
            screen == "PlaceListNavigationTemplate" && ordinal == 3
    }
}
