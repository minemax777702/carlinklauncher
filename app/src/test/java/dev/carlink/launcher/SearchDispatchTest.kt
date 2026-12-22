package dev.carlink.launcher

import org.junit.Assert.*
import org.junit.Test

class SearchDispatchTest {
    @Test fun flushesNewTextBeforeSubmitting() {
        val search=SearchDispatch()
        search.start("",false)
        search.edit("Москва")
        search.submit("Москва")
        val change=search.next()!!
        assertEquals(SearchDispatch.Kind.CHANGE,change.kind)
        assertEquals("Москва",change.text)
        assertNull(search.next())
        assertTrue(search.complete(change,true))
        val submit=search.next()!!
        assertEquals(SearchDispatch.Kind.SUBMIT,submit.kind)
        assertEquals("Москва",submit.text)
        search.complete(submit,true)
        assertNull(search.next())
    }

    @Test fun submittingCanWaitForSearchTextToSettle() {
        val search=SearchDispatch()
        search.start("",false)
        search.submit("Москва")
        val change=search.next(allowSubmit=false)!!
        assertEquals(SearchDispatch.Kind.CHANGE,change.kind)
        search.complete(change,true)
        assertTrue(search.hasPendingSubmit())
        assertNull(search.next(allowSubmit=false))
        assertEquals(SearchDispatch.Kind.SUBMIT,search.next(allowSubmit=true)!!.kind)
    }

    @Test fun newerTextSupersedesBusyRequest() {
        val search=SearchDispatch()
        search.start("",false)
        search.edit("М")
        val first=search.next()!!
        search.submit("Москва")
        assertNull(search.next())
        search.complete(first,true)
        val second=search.next()!!
        assertEquals(SearchDispatch.Kind.CHANGE,second.kind)
        assertEquals("Москва",second.text)
        search.complete(second,true)
        assertEquals(SearchDispatch.Kind.SUBMIT,search.next()!!.kind)
    }

    @Test fun rejectedChangeDoesNotSubmit() {
        val search=SearchDispatch()
        search.start("",false)
        search.submit("Москва")
        search.complete(search.next()!!,false)
        assertNull(search.next())
    }

    @Test fun callbackFromClosedSearchIsIgnored() {
        val search=SearchDispatch()
        search.start("",false)
        search.edit("Москва")
        val old=search.next()!!
        search.start("Казань",true)
        assertFalse(search.complete(old,true))
        assertEquals("Казань",search.next()!!.text)
    }
}
