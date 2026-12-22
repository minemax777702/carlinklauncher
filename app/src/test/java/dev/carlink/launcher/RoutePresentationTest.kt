package dev.carlink.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutePresentationTest {
    @Test fun localizesRouteLabelsWithoutChangingRoadNames() {
        assertEquals("Прибытие в 22:30", RoutePresentation.localize("Arrival in 22:30"))
        assertEquals("Прибытие в: 22:30", RoutePresentation.localize("Arrival at: 22:30"))
        assertEquals("Данные о маршруте\nЗавершить", RoutePresentation.localize("Route details\nEnd navigation"))
        assertEquals("Улица Arrival", RoutePresentation.localize("Улица Arrival"))
    }

    @Test fun formatsRealRemainingTime() {
        assertNull(RoutePresentation.remainingTime(-1))
        assertEquals("0 мин", RoutePresentation.remainingTime(0))
        assertEquals("1 мин", RoutePresentation.remainingTime(1))
        assertEquals("1 ч", RoutePresentation.remainingTime(3600))
        assertEquals("1 ч 1 мин", RoutePresentation.remainingTime(3601))
    }
}
