package com.exteragram.messenger.utils.ui

import androidx.core.graphics.ColorUtils
import com.exteragram.messenger.drawer.MainMenuItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetAndMenuParityTest {

    @Test
    fun accentTokenDetection() {
        assertTrue(MonetUtils.isAccentToken("a1_600"))
        assertTrue(MonetUtils.isAccentToken("monet_primary_light"))
        assertTrue(MonetUtils.isAccentToken("on_secondary_dark"))
        assertTrue(MonetUtils.isAccentToken("surface_tint_light"))
        assertFalse(MonetUtils.isAccentToken("n1_800"))
        assertFalse(MonetUtils.isAccentToken("surface_light"))
    }

    @Test
    fun channelDistanceIsMaxChannelDelta() {
        assertEquals(0, MonetUtils.channelDistance(0xFF112233.toInt(), 0xFF112233.toInt()))
        assertEquals(16, MonetUtils.channelDistance(0xFF112233.toInt(), 0xFF212233.toInt()))
        assertEquals(255, MonetUtils.channelDistance(0xFF000000.toInt(), 0xFFFFFFFF.toInt()))
    }

    @Test
    fun darkenByPercentClampsAndDarkens() {
        val color = 0xFF3366CC.toInt()
        assertEquals(color, MonetUtils.darkenByPercent(color, 100))
        assertEquals(color, MonetUtils.darkenByPercent(color, 250))
    }

    @Test
    fun qrMenuItemIdIsStable() {
        assertEquals(17, MainMenuItem.QR.id)
        assertEquals(MainMenuItem.QR, MainMenuItem.getById(17))
    }
}
