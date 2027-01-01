package com.convx.music.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI

class AppleFluidMotionTest {

    @Test
    fun `push spring is critically damped with exact WWDC23 stiffness`() {
        val spec = AppleFluidMotion.pushSpring()
        val expectedOmega = (2.0 * PI / 0.32).toFloat()
        assertEquals(1.0f, spec.dampingRatio, 0.0001f)
        assertEquals(expectedOmega * expectedOmega, spec.stiffness, 0.01f)
    }

    @Test
    fun `unlock spring matches bounce 0_14 and duration 0_36s`() {
        val spec = AppleFluidMotion.unlockSpring()
        val expectedOmega = (2.0 * PI / 0.36).toFloat()
        assertEquals(0.86f, spec.dampingRatio, 0.0001f)
        assertEquals(expectedOmega * expectedOmega, spec.stiffness, 0.01f)
    }

    @Test
    fun `overdamped negative bounce maps to 1 over 1 plus bounce`() {
        val spec = AppleFluidMotion.perceptualSpring<Float>(durationSec = 0.5f, bounce = -0.2f)
        assertEquals(1.25f, spec.dampingRatio, 0.0001f)
    }

    @Test
    fun `pushPopTween matches perceptual push duration for predictive back`() {
        val spec = AppleFluidMotion.pushPopTween()
        assertEquals(320, spec.durationMillis)
    }

    @Test
    fun `stagger delay caps cleanly at index 5`() {
        assertEquals(0L, AppleFluidMotion.staggerDelayMs(-3))
        assertEquals(0L, AppleFluidMotion.staggerDelayMs(0))
        assertEquals(28L, AppleFluidMotion.staggerDelayMs(1))
        assertEquals(140L, AppleFluidMotion.staggerDelayMs(5))
        assertEquals(140L, AppleFluidMotion.staggerDelayMs(42))
    }
}
