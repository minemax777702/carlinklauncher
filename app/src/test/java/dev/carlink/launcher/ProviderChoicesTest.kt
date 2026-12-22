package dev.carlink.launcher

import org.junit.Assert.*
import org.junit.Test

class ProviderChoicesTest {
    @Test fun acknowledgementDoesNotRevertToStaleTemplate() {
        val state=ProviderChoices()
        state.enter("settings")
        val command=state.begin("traffic",1)
        assertFalse(state.get("traffic",0)!!.acknowledged)
        assertTrue(state.complete("traffic",command.token,true))
        assertEquals(1,state.get("traffic",0)!!.value)
        assertTrue(state.get("traffic",0)!!.acknowledged)
        assertNull(state.get("traffic",1))
    }

    @Test fun rejectionRestoresProviderValue() {
        val state=ProviderChoices()
        state.enter("settings")
        val command=state.begin("traffic",1)
        assertTrue(state.complete("traffic",command.token,false))
        assertNull(state.get("traffic",0))
    }

    @Test fun navigationToDifferentScreenDiscardsLocalChanges() {
        val state=ProviderChoices()
        state.enter("settings")
        val command=state.begin("traffic",1)
        state.enter("maps")
        assertFalse(state.complete("traffic",command.token,true))
        assertNull(state.get("traffic",0))
    }
}
