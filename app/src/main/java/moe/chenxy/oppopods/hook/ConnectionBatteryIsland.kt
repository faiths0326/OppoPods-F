package moe.chenxy.oppopods.hook

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Bundle
import com.xzakota.hyper.notification.focus.FocusNotification
import moe.chenxy.oppopods.BuildConfig
import moe.chenxy.oppopods.R
import moe.chenxy.oppopods.artwork.PodImageLoader
import moe.chenxy.oppopods.utils.miuiStrongToast.data.BatteryParams
import moe.chenxy.oppopods.utils.miuiStrongToast.data.PodParams
import org.json.JSONArray
import org.json.JSONObject

@SuppressLint("WrongConstant", "MissingPermission")
// The Bluetooth Extension host posts the same FocusNotification layout as OppoPods 1.6.1.
internal object ConnectionBatteryIsland {
    private const val TAG = "OppoPods-ConnectionBatteryIsland"
    private const val CHANNEL_ID = "oppopods_connection_battery"
    private const val CHANNEL_NAME = "OppoPods Battery"
    private const val NOTIFICATION_ID = 10086
    private const val PROGRESS_COLOR = "#34C759"

    fun show(
        context: Context,
        prefs: SharedPreferences,
        batteryParams: BatteryParams,
        address: String,
        durationSeconds: Int,
        deviceName: String? = null,
    ): Boolean {
        try {
            val leftLevel = reportedLevel(batteryParams.left)
            val rightLevel = reportedLevel(batteryParams.right)
            if (leftLevel == null && rightLevel == null) return false
            val caseLevel = reportedLevel(batteryParams.case)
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

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )

            val contentText = buildList {
                if (leftLevel != null) add("L: $leftLevel%")
                if (rightLevel != null) add("R: $rightLevel%")
            }.joinToString("  ")

            val extras = FocusNotification.buildV3 {
                val picLeft = createPicture("key_pic_left", leftIcon)
                val picRight = createPicture("key_pic_right", rightIcon)
                val picCase = caseIcon?.let { createPicture("key_pic_case", it) } ?: picLeft
                val picCaseActionLight = createPicture(
                    "key_pic_case_action_light", Icon.createWithResource(moduleContext, R.drawable.ic_island_battery_case_light)
                )
                val picCaseActionDark = createPicture(
                    "key_pic_case_action_dark", Icon.createWithResource(moduleContext, R.drawable.ic_island_battery_case_dark)
                )
                val picLeftActionLight = createPicture(
                    "key_pic_left_action_light", Icon.createWithResource(moduleContext, R.drawable.ic_island_battery_left_light)
                )
                val picLeftActionDark = createPicture(
                    "key_pic_left_action_dark", Icon.createWithResource(moduleContext, R.drawable.ic_island_battery_left_dark)
                )
                val picRightActionLight = createPicture(
                    "key_pic_right_action_light", Icon.createWithResource(moduleContext, R.drawable.ic_island_battery_right_light)
                )
                val picRightActionDark = createPicture(
                    "key_pic_right_action_dark", Icon.createWithResource(moduleContext, R.drawable.ic_island_battery_right_dark)
                )

                enableFloat = true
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
                    islandTimeout = durationSeconds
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
                            }
                        }
                    }
                    shareData {
                        title = "OppoPods"
                        content = contentText
                        shareContent = contentText
                    }
                }

                // 展开态的电量圈按充电盒、左耳、右耳排列，只展示本次已上报的数据。
                actions {
                    val parts = listOf(
                        Triple(caseLevel, picCaseActionLight, picCaseActionDark),
                        Triple(leftLevel, picLeftActionLight, picLeftActionDark),
                        Triple(rightLevel, picRightActionLight, picRightActionDark),
                    )
                    for ((level, lightIcon, darkIcon) in parts) {
                        if (level == null) continue
                        addActionInfo {
                            type = 1
                            actionIcon = lightIcon
                            actionIconDark = darkIcon
                            progressInfo {
                                progress = level
                                colorProgress = PROGRESS_COLOR
                            }
                        }
                    }
                }
            } ?: return false
            setStaticProgressOptions(extras)

            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("OppoPods")
                .setContentText(contentText)
                .setTicker("OppoPods")
                .setTimeoutAfter(durationSeconds * 1000L)
                .addExtras(extras)
                .build()

            nm.notify(NOTIFICATION_ID, notification)

            Log.d(TAG, "Focus Island shown: L=$leftText R=$rightText case=$caseLevel")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show Focus Island", e)
            return false
        }
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(NOTIFICATION_ID) }
            .onFailure { Log.w(TAG, "Unable to cancel the connection battery island", it) }
    }

    private fun Bitmap.toIslandIcon(): Icon {
        val longestEdge = maxOf(width, height)
        if (longestEdge <= 192) return Icon.createWithBitmap(this)
        val displayWidth = (width * 192L / longestEdge).toInt().coerceAtLeast(1)
        val displayHeight = (height * 192L / longestEdge).toInt().coerceAtLeast(1)
        return Icon.createWithBitmap(Bitmap.createScaledBitmap(this, displayWidth, displayHeight, true))
    }

    private fun reportedLevel(params: PodParams?): Int? =
        params?.takeIf { it.isConnected && it.battery in 0..100 }?.battery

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

            val paramsKey = "miui.focus.param"
            val params = JSONObject(extras.getString(paramsKey) ?: return@runCatching)
            val actions = params.optJSONObject("param_v2")?.optJSONArray("actions") ?: return@runCatching
            updateProgressOptions(actions)
            extras.putString(paramsKey, params.toString())
        }.onFailure { Log.w(TAG, "Failed to configure progress button JSON", it) }
    }

    private fun updateProgressOptions(actions: JSONArray) {
        for (index in 0 until actions.length()) {
            val progress = actions.optJSONObject(index)?.optJSONObject("progressInfo") ?: continue
            progress.put("colorProgress", PROGRESS_COLOR)
            progress.put("colorProgressDark", PROGRESS_COLOR)
            progress.put("colorProgressEnd", "#1A000000")
            progress.put("colorProgressEndDark", "#29FFFFFF")
            progress.put("isCCW", true)
            progress.put("isAutoProgress", false)
        }
    }
}
