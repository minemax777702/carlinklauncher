package dev.carlink.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderIdentityTest {
    private data class IconAction(val bitmapType: Int)

    @Test fun preservesDifferentActionsWithEqualBitmapModels() {
        val first = IconAction(1)
        val second = IconAction(1)
        assertEquals(first, second)
        val seen = providerIdentitySet<IconAction>()
        assertTrue(seen.add(first))
        assertTrue(seen.add(second))
        assertFalse(seen.add(first))
        assertEquals(2, seen.size)
    }
}
