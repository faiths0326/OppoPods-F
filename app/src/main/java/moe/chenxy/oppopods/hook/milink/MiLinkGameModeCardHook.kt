package moe.chenxy.oppopods.hook.milink

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.view.View
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.CompletableFuture
import moe.chenxy.oppopods.hook.Log
import moe.chenxy.oppopods.hook.callMethod
import moe.chenxy.oppopods.hook.getObjectField

/** The game-mode card reuses MiLink's find-earbuds control. */
internal class MiLinkGameModeCardHook(private val hook: MiLinkServiceHook) {
    private data class DetachingPanel(val address: String, val serviceInfo: Any?)

    private val detachingPanel = ThreadLocal<DetachingPanel>()
    @Volatile private var visibleCard: WeakReference<Any>? = null
    private var cardOwnerField: java.lang.reflect.Field? = null
    private var renderState: java.lang.reflect.Method? = null

    fun install() {
        val detail = sequenceOf(
            "com.miui.circulateplus.world.headset.HeadSetsDetail",
            "com.miui.circulate.world.headset.HeadSetsDetail",
            "com.miui.circulate.world.detail.HeadSetsDetail",
        ).mapNotNull { runCatching { hook.findClass(it) }.getOrNull() }.firstOrNull() ?: return

        runCatching {
            val onDetach = detail.getDeclaredMethod("onDetachedFromWindow").apply { isAccessible = true }
            hook.module.hook(onDetach).intercept { chain ->
                val detachedView = chain.thisObject
                val device = deviceOf(detachedView)
                if (device == null || !hook.isGameModeDevice(device)) {
                    return@intercept chain.proceed()
                }
                val earlier = detachingPanel.get()
                val info = runCatching { callMethod(detachedView, "getHeadsetInfo") }.getOrNull()
                detachingPanel.set(DetachingPanel(device.address, info))
                try {
                    chain.proceed()
                } finally {
                    if (earlier == null) detachingPanel.remove() else detachingPanel.set(earlier)
                }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "Could not observe MiLink headset panel teardown", it) }

        runCatching {
            val serviceInfo = hook.findClass("com.miui.circulate.api.service.CirculateServiceInfo")
            val controller = hook.findClass("com.miui.circulate.api.protocol.headset.HeadsetServiceController")
            val method = controller.getDeclaredMethod("setFindRing", serviceInfo, Int::class.javaPrimitiveType!!)
                .apply { isAccessible = true }
            hook.hookBefore(method) {
                val closing = detachingPanel.get() ?: return@hookBefore
                if (args.getOrNull(1) != 0) return@hookBefore
                val target = args.firstOrNull() ?: return@hookBefore
                if (target === closing.serviceInfo || serviceAddress(target).equals(closing.address, ignoreCase = true)) {
                    // This method queues the command on another thread, so consume the stop here.
                    Log.d(MiLinkServiceHook.TAG, "Ignored MiLink panel teardown stop for game mode")
                    result = CompletableFuture.completedFuture(MiLinkServiceHook.FIND_RING_SUCCESS)
                }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "Could not intercept MiLink's async find-earbuds command", it) }

        runCatching {
            val card = hook.findClass("${detail.packageName}.MiRingCardSection")
            val ownerField = card.declaredFields.single { it.type == detail }.apply { isAccessible = true }
            cardOwnerField = ownerField
            val method = card.getDeclaredMethod("s", Int::class.javaPrimitiveType!!).apply { isAccessible = true }
            renderState = method
            hook.module.hook(method).intercept { chain ->
                val section = chain.thisObject ?: return@intercept chain.proceed()
                val device = deviceOf(runCatching { ownerField.get(section) }.getOrNull())
                if (device == null || !hook.isGameModeDevice(device)) return@intercept chain.proceed()
                visibleCard = WeakReference(section)
                val enabled = hook.knownGameModeEnabled(device.address) ?: return@intercept chain.proceed()
                // The panel interprets 1 (or 11) as active, while the runtime model reports 103.
                val state = if (enabled) 1 else 0
                if (chain.args.firstOrNull() == state) chain.proceed() else chain.proceed(arrayOf<Any>(state))
            }
        }.onFailure { Log.d(MiLinkServiceHook.TAG, "MiLink game-mode card refresh hook unavailable", it) }
    }

    fun isDetaching(device: BluetoothDevice): Boolean = detachingPanel.get()?.address.equals(device.address, ignoreCase = true)

    fun refresh(address: String, enabled: Boolean) {
        val card = visibleCard?.get() ?: return
        val owner = runCatching {
            cardOwnerField?.get(card) as? View
        }.getOrNull() ?: return
        if (!owner.isAttachedToWindow || !deviceOf(owner)?.address.equals(address, ignoreCase = true)) return
        runCatching { renderState?.invoke(card, if (enabled) 1 else 0) }
            .onFailure { Log.d(MiLinkServiceHook.TAG, "Could not refresh the MiLink game-mode card", it) }
    }

    fun deviceForCard(card: View): BluetoothDevice? {
        val detail = generateSequence(card) { it.parent as? View }
            .firstOrNull { it.javaClass.simpleName == "HeadSetsDetail" }
        return deviceOf(detail)
    }

    private fun deviceOf(detail: Any?): BluetoothDevice? {
        if (detail == null) return null
        val info = runCatching { callMethod(detail, "getHeadsetDeviceInfo") }.getOrNull()
        val displayAddress = runCatching { getObjectField(info, "mac") as? String }.getOrNull()
        val service = runCatching { callMethod(detail, "getHeadsetInfo") }.getOrNull()
        return sequenceOf(displayAddress, serviceAddress(service)).filterNotNull()
            .map { it.uppercase(Locale.ROOT) }
            .firstOrNull(BluetoothAdapter::checkBluetoothAddress)?.let(hook::bluetoothDevice)
    }

    private fun serviceAddress(info: Any?): String? = runCatching { getObjectField(info, "deviceId") as? String }.getOrNull()
}
