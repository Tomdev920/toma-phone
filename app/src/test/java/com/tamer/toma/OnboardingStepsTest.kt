package com.tamer.toma

import com.tamer.toma.ui.OnboardingStep
import com.tamer.toma.ui.requiredOnboardingSteps
import org.junit.Assert.assertEquals
import org.junit.Test

/** خطوات شاشة البداية بتبني نفسها من الناقص فعلًا، مش قايمة ثابتة. */
class OnboardingStepsTest {

    @Test
    fun everythingPresentLeavesWelcomeAndReadyOnly() {
        assertEquals(
            listOf(OnboardingStep.Welcome, OnboardingStep.Ready),
            requiredOnboardingSteps(mic = true, accessibility = true, key = true)
        )
    }

    @Test
    fun micGrantedDropsTheMicStep() {
        assertEquals(
            listOf(OnboardingStep.Welcome, OnboardingStep.Accessibility, OnboardingStep.Key, OnboardingStep.Ready),
            requiredOnboardingSteps(mic = true, accessibility = false, key = false)
        )
    }

    @Test
    fun accessibilityOnDropsItsStep() {
        assertEquals(
            listOf(OnboardingStep.Welcome, OnboardingStep.Mic, OnboardingStep.Key, OnboardingStep.Ready),
            requiredOnboardingSteps(mic = false, accessibility = true, key = false)
        )
    }

    @Test
    fun savedKeyDropsTheKeyStep() {
        assertEquals(
            listOf(OnboardingStep.Welcome, OnboardingStep.Mic, OnboardingStep.Accessibility, OnboardingStep.Ready),
            requiredOnboardingSteps(mic = false, accessibility = false, key = true)
        )
    }

    @Test
    fun nothingPresentKeepsAllFive() {
        assertEquals(
            listOf(
                OnboardingStep.Welcome, OnboardingStep.Mic,
                OnboardingStep.Accessibility, OnboardingStep.Key, OnboardingStep.Ready
            ),
            requiredOnboardingSteps(mic = false, accessibility = false, key = false)
        )
    }
}
