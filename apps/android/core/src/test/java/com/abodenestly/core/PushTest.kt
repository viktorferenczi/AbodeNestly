package com.abodenestly.core

import com.abodenestly.core.api.FakeApiService
import com.abodenestly.core.api.FakeApiService.Call
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.push.PushRegistrar
import com.abodenestly.core.push.PushRouter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PANT-16 AC1 and AC2: the registration call and the tap route, without Firebase or a device. */
class PushTest {
    private val api = FakeApiService()

    private fun registrar(allowed: Boolean = true, token: String? = "tok-1") = PushRegistrar(api, token = { token }, allowed = { allowed })

    @Test
    fun `PANT-16 AC1 with permission granted the token is registered for android at start`() = runBlocking {
        assertTrue(registrar().start())
        assertEquals(listOf<Call>(Call.RegisterDevice("android", "tok-1")), api.calls)
    }

    @Test
    fun `PANT-16 nothing is registered at start without permission or without a token`() = runBlocking {
        assertFalse(registrar(allowed = false).start())
        assertFalse(registrar(token = null).start())
        assertFalse(registrar(token = " ").start())
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun `PANT-16 a new token is registered only while notifications are allowed`() = runBlocking {
        assertTrue(registrar().onNewToken("tok-2"))
        assertFalse(registrar(allowed = false).onNewToken("tok-3"))
        assertEquals(listOf<Call>(Call.RegisterDevice("android", "tok-2")), api.calls)
    }

    @Test
    fun `PANT-16 register sends the current token once the person allowed notifications`() = runBlocking {
        assertTrue(registrar(allowed = false).register())
        assertEquals(1, api.calls.size)
    }

    @Test
    fun `PANT-16 a failed registration reports false`() = runBlocking {
        api.registerDeviceResult = ApiResult.Failure(ApiFailure.Network)
        assertFalse(registrar().start())
    }

    @Test
    fun `PANT-16 a push payload names its pantry item only for eat_soon`() {
        assertEquals("p1", PushRouter.pantryItemIn(mapOf("type" to "eat_soon", "pantry_item_id" to "p1")))
        assertNull(PushRouter.pantryItemIn(mapOf("type" to "activity", "pantry_item_id" to "p1")))
        assertNull(PushRouter.pantryItemIn(mapOf("type" to "eat_soon")))
        assertNull(PushRouter.pantryItemIn(mapOf("type" to "eat_soon", "pantry_item_id" to " ")))
    }

    @Test
    fun `PANT-16 AC2 the router hands an item out once, and a newer tap is not lost`() {
        val router = PushRouter()
        router.openPantryItem("a")
        router.openPantryItem("b")
        router.consumePantryItem("a")
        assertEquals("b", router.pantryItem.value)
        router.consumePantryItem("b")
        assertNull(router.pantryItem.value)
    }
}
