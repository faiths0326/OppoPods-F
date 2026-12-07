package moe.chenxy.oppopods.hook

import moe.chenxy.oppopods.utils.miuiStrongToast.data.BatteryParams
import moe.chenxy.oppopods.utils.miuiStrongToast.data.PodParams

internal class ConnectionBatteryIslandState {
    data class Reading(val level: Int, val isCharging: Boolean)

    data class Snapshot(val left: Reading?, val right: Reading?, val case: Reading?) {
        val hasReadings: Boolean get() = left != null || right != null || case != null

        fun startedCharging(previous: Snapshot): Boolean =
            (left?.isCharging == true && previous.left?.isCharging == false) ||
                (right?.isCharging == true && previous.right?.isCharging == false) ||
                (case?.isCharging == true && previous.case?.isCharging == false)
    }

    data class DisplayUpdate(val battery: Snapshot, val startsWindow: Boolean, val expiresAtMs: Long)

    private var address: String? = null
    private var disconnected = false
    private var caseUnavailable = false
    private var lastReport: Snapshot? = null
    private var displayed: Snapshot? = null
    private var visibleUntilMs = 0L

    fun onBatteryReport(
        deviceAddress: String,
        battery: BatteryParams,
        onConnection: Boolean,
        partialReport: Boolean,
        enabled: Boolean,
        nowMs: Long,
        durationMs: Long,
    ): DisplayUpdate? {
        if (onConnection || !deviceAddress.equals(address, ignoreCase = true)) {
            address = deviceAddress
            disconnected = false
            caseUnavailable = false
            lastReport = null
            hide()
        } else if (disconnected) {
            return null
        }

        val previous = lastReport
        // A push can include just the changed ear. A full query replaces the snapshot.
        val snapshot = Snapshot(
            left = reading(battery.left, if (partialReport) previous?.left else null),
            right = reading(battery.right, if (partialReport) previous?.right else null),
            case = reading(battery.case, if (partialReport) previous?.case else null),
        )
        // Losing the box during lid closure should never start a new island window.
        if (snapshot.case != null) {
            caseUnavailable = false
        } else if (previous?.case != null) {
            caseUnavailable = true
        }
        lastReport = snapshot

        if (!enabled) return null
        val newDeadline = nowMs + durationMs
        if (nowMs < visibleUntilMs) {
            if (snapshot == displayed) return null
            val deadline = if (caseUnavailable) visibleUntilMs else newDeadline
            return DisplayUpdate(snapshot, startsWindow = false, expiresAtMs = deadline)
        }
        if (caseUnavailable || !snapshot.hasReadings) return null
        if (onConnection || (previous != null && snapshot.startedCharging(previous))) {
            return DisplayUpdate(snapshot, startsWindow = true, expiresAtMs = newDeadline)
        }
        return null
    }

    fun onCaseUnavailable(deviceAddress: String, enabled: Boolean, nowMs: Long): DisplayUpdate? {
        if (!deviceAddress.equals(address, ignoreCase = true)) return null
        val previous = lastReport ?: return null
        caseUnavailable = true
        if (previous.case == null) return null
        val snapshot = previous.copy(case = null)
        lastReport = snapshot
        if (!enabled || nowMs >= visibleUntilMs || snapshot == displayed) return null
        return DisplayUpdate(snapshot, startsWindow = false, expiresAtMs = visibleUntilMs)
    }

    fun onShown(update: DisplayUpdate) {
        displayed = update.battery
        visibleUntilMs = update.expiresAtMs
    }

    fun hide() {
        displayed = null
        visibleUntilMs = 0L
    }

    fun shouldCancelOnDisconnect(deviceAddress: String, nowMs: Long): Boolean {
        if (!deviceAddress.equals(address, ignoreCase = true) || disconnected) return false
        val keepUntilTimeout = displayed?.let { battery ->
            nowMs < visibleUntilMs && battery.case == null &&
                (battery.left?.isCharging == true || battery.right?.isCharging == true)
        } == true
        disconnected = true
        lastReport = null
        hide()
        // Let an already visible earbud-only card expire without reposting it.
        return !keepUntilTimeout
    }

    private fun reading(params: PodParams?, previous: Reading?): Reading? {
        if (params?.isConnected != true) return previous
        return params.battery.takeIf { it in 0..100 }?.let { Reading(it, params.isCharging) }
    }
}
