package moe.chenxy.oppopods.hook

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.xzakota.hyper.notification.focus.FocusNotification
import moe.chenxy.oppopods.BuildConfig
import moe.chenxy.oppopods.R
import moe.chenxy.oppopods.artwork.PodImageLoader
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@SuppressLint("WrongConstant", "MissingPermission")
// The Bluetooth Extension host posts the same FocusNotification layout as OppoPods 1.6.1.
internal object ConnectionBatteryIsland {
    private const val TAG = "OppoPods-ConnectionBatteryIsland"
    private const val CHANNEL_ID = "oppopods_connection_battery"
    private const val CHANNEL_NAME = "OppoPods Battery"
    private const val NOTIFICATION_ID = 10086
    private const val FOCUS_PARAMS_KEY = "miui.focus.param"
    private const val DISMISS_CLEANUP_DELAY_MS = 500L
    private const val PROGRESS_COLOR = "#34C759"
    private const val ACTION_BITMAP_SIZE = 96
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var updateSequence = 0L
    private var lastPostedIsland: Notification? = null
    private var pendingDismissCleanup: Runnable? = null

    private enum class BatteryPart(val key: String, val lightIcon: Int, val darkIcon: Int) {
        CASE("case", R.drawable.ic_island_battery_case_light, R.drawable.ic_island_battery_case_dark),
        LEFT("left", R.drawable.ic_island_battery_left_light, R.drawable.ic_island_battery_left_dark),
        RIGHT("right", R.drawable.ic_island_battery_right_light, R.drawable.ic_island_battery_right_dark),
    }

    fun show(
        context: Context,
        prefs: SharedPreferences,
        update: ConnectionBatteryIslandState.DisplayUpdate,
        address: String,
        deviceName: String? = null,
    ): Boolean {
        try {
            val battery = update.battery
            val leftLevel = battery.left?.level
            val rightLevel = battery.right?.level
            if (!battery.hasReadings) return false
            val caseLevel = battery.case?.level
            val leftText = leftLevel?.toString() ?: "-"
            val rightText = rightLevel?.toString() ?: "-"

            val leftBitmap = PodImageLoader.loadIslandLeftBitmap(context, prefs, address)
            val rightBitmap = PodImageLoader.loadIslandRightBitmap(context, prefs, address)
            if (leftBitmap == null || rightBitmap == null) {
                Log.e(TAG, "Failed to decode earphone icon bitmaps")
                return false
            }
            val caseBitmap = PodImageLoader.loadBoxBitmap(context, prefs, address)
            val leftIcon = leftBitmap.toIslandIcon()
            val rightIcon = rightBitmap.toIslandIcon()
            val caseIcon = caseBitmap?.toIslandIcon()
            val moduleContext = context.createPackageContext(
                BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY
            )

            val green = moduleContext.getColor(R.color.island_battery_charging)
            val chargingColor = String.format(Locale.ROOT, "#%06X", green and 0x00FFFFFF)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (update.startsWindow) nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )

            val contentText = buildList {
                if (caseLevel != null) add("${moduleContext.getString(R.string.pod_case)} $caseLevel%")
                if (leftLevel != null) add("L: $leftLevel%")
                if (rightLevel != null) add("R: $rightLevel%")
            }.joinToString("  ")

            val extras = FocusNotification.buildV3 {
                val picLeft = createPicture("key_pic_left", leftIcon)
                val picRight = createPicture("key_pic_right", rightIcon)
                val picCase = caseIcon?.let { createPicture("key_pic_case", it) } ?: picLeft

                enableFloat = false
                updatable = true
                reopen = if (update.startsWindow) "reopen" else "close"
                sequence = ++updateSequence
                ticker = "OppoPods"
                tickerPic = picLeft
                isShowNotification = false
                islandFirstFloat = false

                chatInfo {
                    picProfile = picCase
                    picProfileDark = picCase
                    title = moduleContext.getString(R.string.island_battery_connected)
                    content = deviceName?.takeIf { it.isNotBlank() } ?: "OppoPods"
                }

                island {
                    islandProperty = 1
                    highlightColor = chargingColor
                    islandOrder = false
                    bigIslandArea {
                        imageTextInfoLeft {
                            type = 1
                            picInfo {
                                type = 1
                                pic = picLeft
                            }
                            textInfo {
                                title = leftText
                                content = if (leftLevel != null) "%" else ""
                                showHighlightColor = battery.left?.isCharging == true
                            }
                        }
                        imageTextInfoRight {
                            type = 2
                            picInfo {
                                type = 1
                                pic = picRight
                            }
                            textInfo {
                                title = rightText
                                content = if (rightLevel != null) "%" else ""
                                showHighlightColor = battery.right?.isCharging == true
                            }
                        }
                    }
                    shareData {
                        title = "OppoPods"
                        content = contentText
                        shareContent = contentText
                    }
                }

                // 展开态的电量圈按充电盒、左耳、右耳排列，只展示有有效读数的部件。
                actions {
                    val parts = listOf(
                        BatteryPart.CASE to battery.case,
                        BatteryPart.LEFT to battery.left,
                        BatteryPart.RIGHT to battery.right,
                    )
                    for ((part, reading) in parts) {
                        if (reading == null) continue
                        // Separate keys let the expanded card replace the cached icon when charging changes.
                        val key = "key_pic_${part.key}_action" + if (reading.isCharging) "_charging" else ""
                        val lightIcon = createPicture(
                            "${key}_light", batteryActionIcon(moduleContext, part.lightIcon, reading.isCharging),
                        )
                        val darkIcon = createPicture(
                            "${key}_dark", batteryActionIcon(moduleContext, part.darkIcon, reading.isCharging),
                        )
                        addActionInfo {
                            type = 1
                            actionIcon = lightIcon
                            actionIconDark = darkIcon
                            actionTitle = "${reading.level}%"
                            progressInfo {
                                progress = reading.level
                                colorProgress = if (reading.isCharging) chargingColor else PROGRESS_COLOR
                            }
                        }
                    }
                }
            }
            setStaticProgressOptions(extras)

            // Updates can replace an active post, including a card the user expanded by hand.
            if (!update.startsWindow && nm.activeNotifications.none { it.id == NOTIFICATION_ID && it.tag == null }) {
                return false
            }
            val remainingMs = update.expiresAtMs - SystemClock.elapsedRealtime()
            if (remainingMs <= 0L) return false
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("OppoPods")
                .setContentText(contentText)
                .setTicker("OppoPods")
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(remainingMs)
                .addExtras(extras)
                .build()

            nm.notify(NOTIFICATION_ID, notification)
            pendingDismissCleanup?.let(mainHandler::removeCallbacks)
            pendingDismissCleanup = null
            lastPostedIsland = notification

            Log.d(TAG, "Battery island updated: left=${battery.left} right=${battery.right} case=$caseLevel")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show Focus Island", e)
            return false
        }
    }

    fun cancel(context: Context) {
        if (pendingDismissCleanup != null) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val previous = lastPostedIsland
        lastPostedIsland = null

        if (previous != null) {
            val dismissal = runCatching {
                // Send HyperOS a removal update for the same card, including its expanded view.
                val notification = Notification.Builder.recoverBuilder(context, previous.clone())
                    .setTimeoutAfter(DISMISS_CLEANUP_DELAY_MS)
                    .build()
                val payload = requireNotNull(notification.extras.getString(FOCUS_PARAMS_KEY))
                notification.extras.putString(FOCUS_PARAMS_KEY, dismissalFocusParams(payload, ++updateSequence))
                manager.notify(NOTIFICATION_ID, notification)
            }.onFailure { Log.w(TAG, "Unable to dismiss the expanded battery island", it) }
            if (dismissal.isSuccess) {
                // Let SystemUI receive the removal update before the backing notification is canceled.
                val cleanup = Runnable {
                    pendingDismissCleanup = null
                    cancelNotification(manager)
                }
                pendingDismissCleanup = cleanup
                mainHandler.postDelayed(cleanup, DISMISS_CLEANUP_DELAY_MS)
                return
            }
        }
        cancelNotification(manager)
    }

    internal fun dismissalFocusParams(payload: String, sequence: Long): String {
        val focus = JSONObject(payload)
        val params = focus.getJSONObject("param_v2")
        params.put("reopen", "close")
        params.put("sequence", sequence)
        params.getJSONObject("param_island").put("dismissIsland", true)
        return focus.toString()
    }

    private fun cancelNotification(manager: NotificationManager) {
        runCatching { manager.cancel(NOTIFICATION_ID) }
            .onFailure { Log.w(TAG, "Unable to cancel the connection battery island", it) }
    }

    private fun batteryActionIcon(context: Context, iconRes: Int, charging: Boolean): Icon {
        if (!charging) return Icon.createWithResource(context, iconRes)
        val base = context.getDrawable(iconRes) ?: return Icon.createWithResource(context, iconRes)
        val bolt = context.getDrawable(R.drawable.ic_island_battery_charging) ?: return Icon.createWithResource(context, iconRes)
        val bitmap = Bitmap.createBitmap(ACTION_BITMAP_SIZE, ACTION_BITMAP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        base.setBounds(0, 0, ACTION_BITMAP_SIZE, ACTION_BITMAP_SIZE)
        base.draw(canvas)
        val boltSize = ACTION_BITMAP_SIZE * 3 / 8
        val start = (ACTION_BITMAP_SIZE - boltSize) / 2
        bolt.setBounds(start, start, start + boltSize, start + boltSize)
        bolt.draw(canvas)
        return Icon.createWithBitmap(bitmap)
    }

    private fun Bitmap.toIslandIcon(): Icon {
        val longestEdge = maxOf(width, height)
        if (longestEdge <= 192) return Icon.createWithBitmap(this)
        val displayWidth = (width * 192L / longestEdge).toInt().coerceAtLeast(1)
        val displayHeight = (height * 192L / longestEdge).toInt().coerceAtLeast(1)
        return Icon.createWithBitmap(Bitmap.createScaledBitmap(this, displayWidth, displayHeight, true))
    }

    // focus-api 1.4 需要在序列化后补齐进度圈背景和静态显示选项。
    private fun setStaticProgressOptions(extras: Bundle) {
        runCatching {
            val actionsKey = "miui.focus.actions"
            val actionsPayload = extras.getString(actionsKey)
            if (actionsPayload != null) {
                val actions = JSONArray(actionsPayload)
                updateProgressOptions(actions)
                extras.putString(actionsKey, actions.toString())
                return@runCatching
            }

            val params = JSONObject(extras.getString(FOCUS_PARAMS_KEY) ?: return@runCatching)
            val actions = params.optJSONObject("param_v2")?.optJSONArray("actions") ?: return@runCatching
            updateProgressOptions(actions)
            extras.putString(FOCUS_PARAMS_KEY, params.toString())
        }.onFailure { Log.w(TAG, "Failed to configure progress button JSON", it) }
    }

    private fun updateProgressOptions(actions: JSONArray) {
        for (index in 0 until actions.length()) {
            val progress = actions.optJSONObject(index)?.optJSONObject("progressInfo") ?: continue
            val color = progress.optString("colorProgress", PROGRESS_COLOR)
            progress.put("colorProgress", color)
            progress.put("colorProgressDark", color)
            progress.put("colorProgressEnd", "#1A000000")
            progress.put("colorProgressEndDark", "#29FFFFFF")
            progress.put("isCCW", true)
            progress.put("isAutoProgress", false)
        }
    }
}
