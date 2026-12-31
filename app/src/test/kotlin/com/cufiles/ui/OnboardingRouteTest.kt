package com.cufiles.ui

import com.cufiles.core.GrantAvailability
import com.cufiles.core.GrantMethod
import com.cufiles.core.GrantMethod.*
import com.cufiles.data.GrantStateStore
import com.cufiles.ui.grant.canReadFiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OnboardingRouteTest {
    private val available = GrantAvailability.Available
    private val missing = GrantAvailability.NeedsRequest

    @Test fun `agreement takes precedence over completed setup and existing grants`() {
        for (complete in listOf(true, false)) for (native in listOf(true, false)) {
            assertEquals(Route.Welcome, routeFor(false, complete, false, native))
        }
    }

    @Test fun `native permission plus completed setup restores the browser`() {
        assertEquals(Route.Browser, routeFor(true, true, false, true))
    }

    @Test fun `missing native permission goes through asynchronous grant verification`() {
        assertEquals(Route.Grant, routeFor(true, true, false, false))
    }

    @Test fun `an interrupted setup still resumes when permission has already been granted`() {
        assertEquals(Route.Grant, routeFor(true, true, true, true))
        assertEquals(Route.Grant, routeFor(true, false, true, true))
    }

    @Test fun `missing or stale uid record never bypasses first setup`() {
        assertEquals(Route.Grant, routeFor(true, false, false, true))
        assertEquals(Route.Grant, routeFor(true, false, false, false))
    }

    @Test fun `a former privileged grant cannot block a working native permission`() {
        for (method in listOf(SHIZUKU, ROOT)) {
            val previous = GrantStateStore.legacyMethod(method.name, 10024, 10024)
            assertEquals(Route.Browser, routeFor(true, previous != null, false, true))
        }
    }

    @Test fun `verification follows the hybrid order regardless of grant order`() = runBlocking {
        val calls = mutableListOf<GrantMethod>()
        val verified = canReadFiles(linkedMapOf(ROOT to available, SHIZUKU to available, NATIVE to available), false) {
            calls += it
            it == SHIZUKU
        }
        assertTrue(verified)
        assertEquals(listOf(NATIVE, SHIZUKU), calls)
    }

    @Test fun `every combination of grants and revocations respects the first working channel`() = runBlocking {
        val order = listOf(NATIVE, SHIZUKU, ROOT)
        for (mask in 0..7) for (working in 0..7) {
            val allowed = order.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val functional = order.filterIndexed { i, _ -> working and (1 shl i) != 0 }
            val attempted = mutableListOf<GrantMethod>()
            val states = order.associateWith { if (it in allowed) available else missing }
            val result = canReadFiles(states, false) { attempted += it; it in functional }
            assertEquals(allowed.any { it in functional }, result)
            assertEquals(allowed.takeWhile { it !in functional } + listOfNotNull(allowed.firstOrNull { it in functional }), attempted)
        }
    }

    @Test fun `Shizuku pending and an expired root grant are not permission`() = runBlocking {
        val states = mapOf(SHIZUKU to GrantAvailability.Connecting, ROOT to GrantAvailability.Unavailable("撤销"),
            NATIVE to missing, DHIZUKU to available)
        assertFalse(canReadFiles(states, false) { error("不能验证未授权项") })
    }

    @Test fun `explicit root only setting remains independent of hybrid grants`() = runBlocking {
        val calls = mutableListOf<GrantMethod>()
        val states = mapOf(NATIVE to available, SHIZUKU to available, ROOT to available)
        assertFalse(canReadFiles(states, true) { calls += it; it == NATIVE })
        assertEquals(listOf(ROOT), calls)
    }

    @Test fun `a denial on one row leaves other grants valid`() {
        val prior = setOf(NATIVE, SHIZUKU, ROOT)
        val state = GrantStateStore.reconcileHealth(prior, emptySet(), mapOf(SHIZUKU to missing))
        assertEquals(setOf(NATIVE, ROOT), state.authorized - state.invalid)
        val new = GrantStateStore.reconcileHealth(state.authorized, state.invalid, mapOf(SHIZUKU to available))
        assertEquals(prior, new.authorized - new.invalid)
    }
}
