package dev.carlink.launcher

import org.junit.Assert.*
import org.junit.Test

class WifiRecoveryPolicyTest {
    @Test fun limitsGroupReuseAndResetsForNewGroup() {
        val policy = WifiRecoveryPolicy()
        assertFalse(policy.tryExistingGroup(false))
        assertTrue(policy.tryExistingGroup(true))
        assertTrue(policy.tryExistingGroup(true))
        assertFalse(policy.tryExistingGroup(true))
        policy.newGroup()
        assertTrue(policy.tryExistingGroup(true))
    }

    @Test fun backsOffUntilConnectionIsStable() {
        val policy = WifiRecoveryPolicy()
        assertEquals(listOf(3000L, 6000L, 12000L, 24000L, 30000L, 30000L), List(6) { policy.nextDelay() })
        assertTrue(policy.tryExistingGroup(true))
        policy.connectionStable()
        assertEquals(3000L, policy.nextDelay())
        assertTrue(policy.tryExistingGroup(true))
        assertTrue(policy.tryExistingGroup(true))
        assertFalse(policy.tryExistingGroup(true))
    }
}
