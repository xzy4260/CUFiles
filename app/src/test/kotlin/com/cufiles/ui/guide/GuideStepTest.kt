package com.cufiles.ui.guide

import com.cufiles.data.OnboardingStore
import com.cufiles.ui.AgreementText
import org.junit.Assert.*
import org.junit.Test

class GuideStepTest {
    @Test fun `all statements precede permission and each forward move can be reversed`() {
        var step = GuideStep.WELCOME
        val path = mutableListOf(step)
        while (step != GuideStep.READY) {
            val next = requireNotNull(step.next(accepted = true, accessVerified = true))
            assertEquals(step, next.previous)
            assertTrue(next !in path)
            path += next
            step = next
        }
        assertEquals(listOf(GuideStep.USE, GuideStep.PRIVACY, GuideStep.DISCLAIMER),
            path.takeWhile { it != GuideStep.ACCESS }.filter { it.sections.isNotEmpty() })
        assertNull(step.next(true, true))
        assertNull(path.first().previous)
    }

    @Test fun `file access never substitutes for a deliberate agreement`() {
        for (permission in listOf(false, true)) {
            assertNull(GuideStep.DISCLAIMER.next(false, permission))
            assertNull(GuideStep.ACCESS.next(false, permission))
        }
        assertEquals(GuideStep.ACCESS, GuideStep.DISCLAIMER.next(true, false))
    }

    @Test fun `grant retry stays on access until the live directory check succeeds`() {
        assertNull(GuideStep.ACCESS.next(true, false))
        assertEquals(GuideStep.READY, GuideStep.ACCESS.next(true, true))
        assertEquals(GuideStep.ACCESS, GuideStep.resume(null, accepted = true, resumeAccess = true))
    }

    @Test fun `a stale final page or permission checkpoint cannot grant access after process death`() {
        for (step in listOf(GuideStep.ACCESS, GuideStep.READY)) {
            assertEquals(GuideStep.WELCOME, GuideStep.resume(step.name, false, true))
            assertEquals(GuideStep.ACCESS, GuideStep.resume(step.name, true, false))
        }
        assertEquals(GuideStep.WELCOME, GuideStep.resume("unknown-step", false, true))
    }

    @Test fun `interrupted reading resumes on the same statement without silently accepting`() {
        for (step in GuideStep.entries.filter { it.sections.isNotEmpty() }) {
            assertEquals(step, GuideStep.resume(step.name, false, false))
        }
        assertFalse(OnboardingStore.isAgreementAccepted("1.0", AgreementText.VERSION))
        assertTrue(OnboardingStore.isAgreementAccepted(AgreementText.VERSION, AgreementText.VERSION))
    }
}
