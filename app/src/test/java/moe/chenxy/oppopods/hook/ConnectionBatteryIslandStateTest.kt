package moe.chenxy.oppopods.hook

import moe.chenxy.oppopods.utils.miuiStrongToast.data.BatteryParams
import moe.chenxy.oppopods.utils.miuiStrongToast.data.PodParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionBatteryIslandStateTest {
    private val state = ConnectionBatteryIslandState()
    private val address = "02:00:00:00:00:01"
    private val otherAddress = "02:00:00:00:00:02"
    private val idle = BatteryParams(ear(75), ear(80), ear(45))

    @Test
    fun `each ear can start charging and update the same visible island`() {
        val connection = requireNotNull(report(0, idle, onConnection = true))
        assertTrue(connection.startsWindow)
        assertEquals(5_000L, connection.expiresAtMs)

        val left = requireNotNull(report(2_000, BatteryParams(left = ear(75, charging = true)), partial = true))
        assertFalse(left.startsWindow)
        assertEquals(7_000L, left.expiresAtMs)
        assertEquals(true, left.battery.left?.isCharging)
        assertEquals(false, left.battery.right?.isCharging)

        val both = requireNotNull(report(6_000, BatteryParams(right = ear(80, charging = true)), partial = true))
        assertFalse(both.startsWindow)
        assertEquals(true, both.battery.left?.isCharging)
        assertEquals(true, both.battery.right?.isCharging)
        assertEquals(45, both.battery.case?.level)

        val updated = report(9_000, BatteryParams(right = ear(81, charging = true)), partial = true)
        assertEquals(81, updated?.battery?.right?.level)
    }

    @Test
    fun `identical reports do not extend the timer and later percent changes do not open the island`() {
        report(0, idle, onConnection = true)
        assertNull(report(4_999, idle))
        assertNull(report(5_000, idle.copy(left = ear(74))))
    }

    @Test
    fun `second ear starting to charge can show the summary after the previous window expires`() {
        val first = idle.copy(left = ear(75, charging = true))
        report(0, first, onConnection = true)
        assertNull(report(5_500, first))
        val both = requireNotNull(report(8_000, BatteryParams(right = ear(80, charging = true)), partial = true))
        assertTrue(both.startsWindow)
        assertEquals(true, both.battery.left?.isCharging)
        assertEquals(true, both.battery.right?.isCharging)
        val stopped = report(9_000, BatteryParams(left = ear(75)), partial = true)
        assertEquals(false, stopped?.battery?.left?.isCharging)
        assertEquals(true, stopped?.battery?.right?.isCharging)
    }

    @Test
    fun `a full query hides unavailable readings and preserves the deadline when the box disappears`() {
        report(0, idle, onConnection = true)
        val update = requireNotNull(report(1_000, BatteryParams(right = ear(77), case = ear(127))))
        assertNull(update.battery.left)
        assertNull(update.battery.case)
        assertEquals(77, update.battery.right?.level)
        assertFalse(update.startsWindow)
        assertEquals(5_000L, update.expiresAtMs)
    }

    @Test
    fun `disable and disconnect clear the visible window without mixing devices`() {
        report(0, idle, onConnection = true)
        assertNull(report(100, idle.copy(right = ear(81)), enabled = false))
        state.hide()
        assertNull(report(200, idle.copy(right = ear(82))))
        assertFalse(state.shouldCancelOnDisconnect(otherAddress, 200))
        assertTrue(state.shouldCancelOnDisconnect(address.lowercase(), 200))
        assertFalse(state.shouldCancelOnDisconnect(address, 210))

        val newDevice = report(300, BatteryParams(right = ear(60)), onConnection = true, device = otherAddress)
        assertNull(newDevice?.battery?.left)
        assertEquals(60, newDevice?.battery?.right?.level)
    }

    @Test
    fun `disconnect clears charging readings and late packets cannot reopen the island`() {
        report(0, idle, onConnection = true)
        report(1_000, BatteryParams(left = ear(75, charging = true)), partial = true)
        assertTrue(state.shouldCancelOnDisconnect(address, 1_050))
        assertNull(report(1_100, BatteryParams(right = ear(80, charging = true)), partial = true))

        val nextConnection = requireNotNull(report(8_000, BatteryParams(right = ear(80)), onConnection = true, partial = true))
        assertTrue(nextConnection.startsWindow)
        assertNull(nextConnection.battery.left)
        assertNull(nextConnection.battery.case)
    }

    @Test
    fun `a case charging report opens the summary independently of the earbuds`() {
        report(0, idle, onConnection = true)
        val charging = BatteryParams(case = ear(46, charging = true))
        val update = requireNotNull(report(6_000, charging, partial = true))
        assertTrue(update.startsWindow)
        assertEquals(ConnectionBatteryIslandState.Reading(46, true), update.battery.case)
        assertEquals(ConnectionBatteryIslandState.Reading(75, false), update.battery.left)
        assertEquals(ConnectionBatteryIslandState.Reading(80, false), update.battery.right)
        assertNull(report(6_100, charging, partial = true))

        val unplugged = requireNotNull(report(6_200, BatteryParams(case = ear(46)), partial = true))
        assertFalse(requireNotNull(unplugged.battery.case).isCharging)
    }

    @Test
    fun `closing the lid preserves the countdown and keeps only the latest earbud readings`() {
        val openCase = BatteryParams(ear(76, charging = true), ear(80), ear(46, charging = true))
        report(0, openCase, onConnection = true)
        assertNull(state.onCaseUnavailable(otherAddress, enabled = true, nowMs = 100))
        val closed = requireNotNull(state.onCaseUnavailable(address, enabled = true, nowMs = 150))
        assertNull(closed.battery.case)
        assertEquals(ConnectionBatteryIslandState.Reading(76, true), closed.battery.left)
        assertFalse(closed.startsWindow)
        assertEquals(5_000L, closed.expiresAtMs)
        state.onShown(closed)
        assertNull(state.onCaseUnavailable(address, enabled = true, nowMs = 200))

        val rightUpdate = requireNotNull(report(250, BatteryParams(right = ear(81, charging = true)), partial = true))
        assertNull(rightUpdate.battery.case)
        assertTrue(requireNotNull(rightUpdate.battery.right).isCharging)
        assertEquals(closed.expiresAtMs, rightUpdate.expiresAtMs)
    }

    @Test
    fun `already visible earbud readings use the existing deadline after disconnect`() {
        report(0, idle.copy(left = ear(75, charging = true)), onConnection = true)
        val closed = requireNotNull(state.onCaseUnavailable(address, enabled = true, nowMs = 1_000))
        state.onShown(closed)
        assertEquals(5_000L, closed.expiresAtMs)
        assertFalse(state.shouldCancelOnDisconnect(address, 1_050))
        assertNull(report(1_100, idle, partial = true))
    }

    @Test
    fun `charging reports during lid closure cannot reopen an expired island`() {
        report(0, idle, onConnection = true)
        assertNull(report(5_100, BatteryParams(ear(75, charging = true), ear(80))))
        assertNull(report(5_200, BatteryParams(right = ear(80, charging = true)), partial = true))
        assertNull(report(5_300, BatteryParams(case = ear(45, charging = true)), partial = true))
        assertTrue(state.shouldCancelOnDisconnect(address, 5_400))
    }

    @Test
    fun `a missing ear reading is not a new charging event when the ear reappears`() {
        val charging = idle.copy(left = ear(75, charging = true))
        report(0, charging, onConnection = true)
        assertNull(report(5_100, charging.copy(left = null)))
        assertNull(report(5_150, charging))
    }

    @Test
    fun `a box alone can be shown and clears when its reading becomes unavailable`() {
        val boxOnly = requireNotNull(report(0, BatteryParams(case = ear(46, charging = true)), onConnection = true))
        assertTrue(boxOnly.battery.hasReadings)
        assertTrue(boxOnly.battery.case?.isCharging == true)
        val closed = requireNotNull(state.onCaseUnavailable(address, enabled = true, nowMs = 100))
        assertFalse(closed.battery.hasReadings)
    }

    private fun report(
        nowMs: Long,
        battery: BatteryParams,
        onConnection: Boolean = false,
        partial: Boolean = false,
        enabled: Boolean = true,
        device: String = address,
    ): ConnectionBatteryIslandState.DisplayUpdate? =
        state.onBatteryReport(device, battery, onConnection, partial, enabled, nowMs, durationMs = 5_000L)
            ?.also(state::onShown)

    private fun ear(level: Int, charging: Boolean = false) =
        PodParams(battery = level, isCharging = charging, isConnected = true)
}
