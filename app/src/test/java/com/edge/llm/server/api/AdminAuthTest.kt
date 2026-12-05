package com.edge.llm.server.api

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminAuthTest {

    @After
    fun resetDefaultPin() {
        AdminPinStore.pin = AdminPinStore.DEFAULT_PIN
    }

    @Test
    fun defaultPinIs1357AndVerifiesCorrectly() {
        assertEquals("1357", AdminPinStore.pin)
        assertTrue(AdminPinStore.verify("1357"))
        assertTrue(AdminPinStore.verify(" 1357 "))
        assertFalse(AdminPinStore.verify("0000"))
        assertFalse(AdminPinStore.verify(""))
        assertFalse(AdminPinStore.verify(null))
    }

    @Test
    fun extractsPinFromXAdminPinOrBearerHeader() {
        assertEquals("1357", AdminPinStore.extractPin("1357", null))
        assertEquals("9999", AdminPinStore.extractPin(null, "Bearer 9999"))
        assertEquals("1357", AdminPinStore.extractPin("1357", "Bearer other"))
        assertNull(AdminPinStore.extractPin(null, "   "))
    }

    @Test
    fun validatesPinFormat() {
        assertEquals("2468", AdminPinStore.validatePinFormat(" 2468 "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShortPin() {
        AdminPinStore.validatePinFormat("123")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPinWithSpaces() {
        AdminPinStore.validatePinFormat("13 57")
    }
}
