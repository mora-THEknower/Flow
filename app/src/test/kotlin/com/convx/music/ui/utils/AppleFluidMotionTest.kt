package com.convx.music.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI

class AppleFluidMotionTest {

    @Test
    fun `push spring is critically damped with exact WWDC23 stiffness`() {
        val spec = AppleFluidMotion.pushSpring()
        val expectedOmega = (2.0 * PI / 0.36).toFloat()
        assertEquals(1.0f, spec.dampingRatio, 0.0001f)
        assertEquals(expectedOmega * expectedOmega, spec.stiffness, 0.01f)
    }

    @Test
    fun `unlock spring matches bounce 0_20 and duration 0_48s`() {
        val spec = AppleFluidMotion.unlockSpring()
        val expectedOmega = (2.0 * PI / 0.48).toFloat()
        assertEquals(0.80f, spec.dampingRatio, 0.0001f)
        assertEquals(expectedOmega * expectedOmega, spec.stiffness, 0.01f)
    }

    @Test
    fun `overdamped negative bounce maps to 1 over 1 plus bounce`() {
        val spec = AppleFluidMotion.perceptualSpring<Float>(durationSec = 0.5f, bounce = -0.2f)
        assertEquals(1.25f, spec.dampingRatio, 0.0001f)
    }

    @Test
    fun `stagger delay caps cleanly at index 7`() {
        assertEquals(0L, AppleFluidMotion.staggerDelayMs(-3))
        assertEquals(0L, AppleFluidMotion.staggerDelayMs(0))
        assertEquals(38L, AppleFluidMotion.staggerDelayMs(1))
        assertEquals(266L, AppleFluidMotion.staggerDelayMs(7))
        assertEquals(266L, AppleFluidMotion.staggerDelayMs(42))
    }
}
