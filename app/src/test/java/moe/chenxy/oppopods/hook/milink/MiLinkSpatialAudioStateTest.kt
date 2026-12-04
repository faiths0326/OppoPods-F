package moe.chenxy.oppopods.hook.milink

import java.io.File
import moe.chenxy.oppopods.pods.DeviceModelRegistry
import moe.chenxy.oppopods.pods.SpatialAudioMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiLinkSpatialAudioStateTest {
    private val state = MiLinkSpatialAudioState()
    private val air5Address = "02:00:00:00:00:A5"
    private val x3Address = "02:00:00:00:00:A3"

    @Test
    fun air5ProDoesNotInheritTheX3SpatialCard() {
        val models = JSONObject(File("src/main/assets/device_models.json").readText()).getJSONArray("whiteList")
        val entries = List(models.length()) { models.getJSONObject(it) }
        fun supportsHeadTracking(id: String): Boolean = DeviceModelRegistry.parse(
            entries.first { it.getString("id") == id && it.has("function") },
        ).spatialAudioSupported
        state.update(air5Address, supportsHeadTracking("06C410"), SpatialAudioMode.FIXED)
        state.update(x3Address, supportsHeadTracking("067410"), SpatialAudioMode.HEAD_TRACKING)

        assertFalse(state.isEnabled(air5Address, enabledInSettings = true))
        assertTrue(state.isEnabled(x3Address.lowercase(), enabledInSettings = true))
        assertFalse(state.isEnabled(x3Address, enabledInSettings = false))
        assertEquals(SpatialAudioMode.FIXED, state.mode(air5Address))
        assertEquals(SpatialAudioMode.HEAD_TRACKING, state.mode(x3Address))
    }

    @Test
    fun modeBroadcastAfterDisconnectDoesNotRestoreTheCard() {
        assertFalse(state.isEnabled(x3Address, enabledInSettings = true))
        state.update(x3Address, supported = true, mode = SpatialAudioMode.HEAD_TRACKING)
        assertTrue(state.remove(x3Address.lowercase()))
        assertFalse(state.updateMode(x3Address, SpatialAudioMode.FIXED))
        assertFalse(state.isEnabled(x3Address, enabledInSettings = true))
        assertEquals(SpatialAudioMode.OFF, state.mode(x3Address))
    }
}
