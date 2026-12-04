package moe.chenxy.oppopods.hook.milink

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import moe.chenxy.oppopods.pods.SpatialAudioMode

internal class MiLinkSpatialAudioState {
    private data class HeadsetState(val supported: Boolean, val mode: Int)

    private val headsets = ConcurrentHashMap<String, HeadsetState>()

    fun update(address: String, supported: Boolean, mode: Int): Boolean {
        val snapshot = HeadsetState(supported, mode.coerceIn(SpatialAudioMode.OFF, SpatialAudioMode.HEAD_TRACKING))
        return headsets.put(address.uppercase(Locale.ROOT), snapshot) != snapshot
    }

    fun updateMode(address: String, mode: Int): Boolean {
        if (mode !in SpatialAudioMode.OFF..SpatialAudioMode.HEAD_TRACKING) return false
        var changed = false
        headsets.computeIfPresent(address.uppercase(Locale.ROOT)) { _, previous ->
            changed = previous.mode != mode
            previous.copy(mode = mode)
        }
        return changed
    }

    fun remove(address: String): Boolean = headsets.remove(address.uppercase(Locale.ROOT)) != null

    fun isEnabled(address: String, enabledInSettings: Boolean): Boolean =
        enabledInSettings && headsets[address.uppercase(Locale.ROOT)]?.supported == true

    fun mode(address: String): Int = headsets[address.uppercase(Locale.ROOT)]?.mode ?: SpatialAudioMode.OFF
}
