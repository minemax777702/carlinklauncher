package dev.carlink.launcher

import org.junit.Assert.*
import org.junit.Test

class MapHostConstraintsTest {
    @Test fun providesNonzeroListLimits() {
        assertTrue(MapHostConstraints.limit(0) >= 6)
        assertTrue(MapHostConstraints.limit(2) >= 6)
    }
    @Test fun identifiesConfirmedRasterLocationActionOnlyOnPlaceList() {
        assertTrue(MapHostConstraints.isLocationAction("", "", "PlaceListNavigationTemplate", 3, true))
        assertFalse(MapHostConstraints.isLocationAction("", "", "NavigationTemplate", 3, true))
        assertFalse(MapHostConstraints.isLocationAction("", "", "PlaceListNavigationTemplate", 2, true))
        assertTrue(MapHostConstraints.isLocationAction("Моё местоположение", "", "MapTemplate", 1, false))
    }
}
