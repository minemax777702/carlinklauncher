package dev.carlink.launcher

import org.junit.Assert.*
import org.junit.Test

class MapActionGlyphTest {
    @Test fun resolvesKnownActions() {
        assertEquals("search", MapActionGlyph.resolve("Поиск"))
        assertEquals("locate-fixed", MapActionGlyph.resolve("Моё местоположение"))
        assertEquals("circle-x", MapActionGlyph.resolve("Завершить"))
        assertEquals("plus", MapActionGlyph.resolve("", "ic_zoom_in"))
    }

    @Test fun preservesUnidentifiedProviderActions() {
        assertNull(MapActionGlyph.resolve("", "raster"))
        assertNull(MapActionGlyph.resolve("Неизвестная категория"))
        assertNull(MapActionGlyph.resolve("Поиск по истории"))
    }
}
