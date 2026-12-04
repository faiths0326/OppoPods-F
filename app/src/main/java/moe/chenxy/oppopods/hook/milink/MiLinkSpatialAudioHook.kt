package moe.chenxy.oppopods.hook.milink

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.view.View
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import moe.chenxy.oppopods.bluetooth.isOppoEarphoneName
import moe.chenxy.oppopods.hook.Log
import moe.chenxy.oppopods.hook.callMethod
import moe.chenxy.oppopods.hook.getObjectField
import moe.chenxy.oppopods.hook.setObjectField
import moe.chenxy.oppopods.pods.SpatialAudioMode

internal class MiLinkSpatialAudioHook(private val hook: MiLinkServiceHook) {
    private var detailRef: WeakReference<View>? = null
    private var detailRefresh: Method? = null
    private val hiddenViews = WeakHashMap<View, Int>()

    fun hookMxBluetoothRuntime(classes: List<String>) {
        for (className in classes) {
            hook.hookBluetoothDeviceResult(className, "getSpatialMode") { hook.miLinkSpatialMode(it.address) }
            hookCommand(className, "setSpatialMode", true) { args ->
                hook.oppoSpatialFromMiLink(args.getOrNull(1) as? Int ?: return@hookCommand null)
            }
        }
    }

    fun hookHeadsetRuntimeDisplay() {
        val controller = "com.miui.headset.runtime.AncBatteryController"
        val profile = "com.miui.headset.runtime.ProfileContext"
        for ((owner, method) in listOf(controller to "getMiAudioEffect", profile to "getAudioSpatialEffectState")) {
            hook.hookBluetoothDeviceResult(owner, method) { hook.miLinkSpatialMode(it.address) }
        }
        hookCommand(controller, "setMiAudioEffect", true) { args ->
            hook.oppoSpatialFromMiLink(args.getOrNull(1) as? Int ?: return@hookCommand null)
        }
        hookCommand(controller, "setHeadTracking", false) { SpatialAudioMode.HEAD_TRACKING }
        hookCommand(profile, "setAudioEffectState", true, String::class.java) { args ->
            args.getOrNull(2) as? Int
        }
        hookDeviceSpatialTypeModel()
        for (methodName in listOf("onDeviceSpatialType", "onReportSpatialState")) {
            runCatching {
                hook.hookBefore(hook.findMethod("$controller\$mmaCallback\$1", methodName, BluetoothDevice::class.java, Int::class.javaPrimitiveType!!)) {
                    val device = args.firstOrNull() as? BluetoothDevice ?: return@hookBefore
                    if (!hook.isOppoPod(device)) return@hookBefore
                    hook.notifySpatialUiChanged(instance, device)
                    result = null
                }
            }.onFailure { Log.w(MiLinkServiceHook.TAG, "MiLink $methodName hook unavailable", it) }
        }
        hook.hookHeadsetInfoNoArg("getAudioEffectState", hook::miLinkAudioEffectState)
        hook.hookHeadsetInfoNoArg("component10", hook::miLinkAudioEffectState)
    }

    private fun hookCommand(
        owner: String,
        name: String,
        hasModeParameter: Boolean,
        vararg extraParameters: Class<*>,
        mode: (List<Any?>) -> Int?,
    ) {
        runCatching {
            val parameters = mutableListOf<Class<*>>(BluetoothDevice::class.java)
            parameters.addAll(extraParameters)
            if (hasModeParameter) parameters.add(Int::class.javaPrimitiveType!!)
            val method = hook.findMethod(owner, name, *parameters.toTypedArray())
            hook.hookBefore(method) {
                val device = args.firstOrNull() as? BluetoothDevice ?: return@hookBefore
                if (!hook.isOppoPod(device)) return@hookBefore
                hook.cacheRuntimeOwner(owner, instance)
                hook.captureRuntimeContext(instance)
                val requested = mode(args) ?: return@hookBefore
                val sent = hook.setSpatialMode(device, requested)
                result = if (method.returnType == Int::class.javaPrimitiveType || method.returnType == Int::class.javaObjectType) {
                    if (name == "setHeadTracking") {
                        if (sent) 100 else 201
                    } else if (sent) 1 else 0
                } else null
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "MiLink $name hook unavailable", it) }
    }

    private fun hookDeviceSpatialTypeModel() {
        val model = "com.miui.headset.runtime.AncBatteryModel"
        runCatching {
            hook.hookAfter(hook.findMethodByParamCount(model, "getDeviceSpatialType", 0)) {
                val device = hook.targetAncBatteryDevice(instance) ?: return@hookAfter
                result = hook.miLinkDeviceSpatialType(device.address)
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "MiLink spatial type getter hook unavailable", it) }
        runCatching {
            hook.hookAfter(hook.findMethod(model, "setDeviceSpatialType", Int::class.javaPrimitiveType!!)) {
                val device = hook.targetAncBatteryDevice(instance) ?: return@hookAfter
                runCatching { setObjectField(instance, "deviceSpatialType", hook.miLinkDeviceSpatialType(device.address)) }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "MiLink spatial type setter hook unavailable", it) }
    }

    fun hookCardVisibility() {
        val detailClass = listOf(
            "com.miui.circulateplus.world.headset.HeadSetsDetail",
            "com.miui.circulate.world.headset.HeadSetsDetail",
            "com.miui.circulate.world.detail.HeadSetsDetail",
        ).firstNotNullOfOrNull { runCatching { hook.findClass(it) }.getOrNull() } ?: return
        val methods = detailClass.declaredMethods
        detailRefresh = methods.firstOrNull { method ->
            method.parameterCount == 0 && method.returnType == Void.TYPE && method.name.matches(Regex("a0(?:_[0-9]+)?"))
        }?.apply { isAccessible = true }
        (listOfNotNull(detailRefresh) + methods.filter {
            it.name == "onAttachedToWindow" && it.parameterCount == 0 || it.name == "setHeadsetDeviceInfo" && it.parameterCount == 1
        }).forEach { method ->
            runCatching {
                method.isAccessible = true
                hook.hookAfter(method) {
                    val detail = instance as? View ?: return@hookAfter
                    detailRef = WeakReference(detail)
                    runCatching { applyCardVisibility(detail) }
                }
            }.onFailure { Log.w(MiLinkServiceHook.TAG, "Could not hook MiLink spatial card visibility", it) }
        }
    }

    fun refreshCardVisibility() {
        val detail = detailRef?.get() ?: return
        detail.post {
            if (!detail.isAttachedToWindow) return@post
            runCatching {
                val address = detailAddress(detail)
                if (address != null && hook.spatialAudioPanelEnabled(address)) detailRefresh?.invoke(detail)
                applyCardVisibility(detail)
            }.onFailure { Log.w(MiLinkServiceHook.TAG, "Could not refresh MiLink spatial card", it) }
        }
    }

    private fun applyCardVisibility(detail: View) {
        val address = detailAddress(detail)
        val hide = address != null && !hook.spatialAudioPanelEnabled(address)
        val views = listOfNotNull(findById(detail, "audio_effect_card"), findById(detail, "audio_effect_view"))
        var changed = false
        for (view in views) {
            if (hide && view.visibility != View.GONE) {
                hiddenViews[view] = view.visibility
                view.visibility = View.GONE
                changed = true
            } else if (!hide) {
                hiddenViews.remove(view)?.let { previous ->
                    if (view.visibility == View.GONE) {
                        view.visibility = previous
                        changed = true
                    }
                }
            }
        }
        if (changed) detail.requestLayout()
    }

    private fun findById(root: View, name: String): View? {
        val resourcePackage = runCatching { root.resources.getResourcePackageName(root.id) }.getOrNull()
        for (packageName in listOfNotNull(resourcePackage, root.context.packageName).distinct()) {
            val id = root.resources.getIdentifier(name, "id", packageName)
            if (id != 0) root.findViewById<View>(id)?.let { return it }
        }
        return null
    }

    private fun detailAddress(detail: View): String? {
        val info = runCatching { callMethod(detail, "getHeadsetDeviceInfo") }.getOrNull()
            ?: generateSequence(detail.javaClass as Class<*>) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }
                .filter { it.type.simpleName == "HeadsetDeviceInfo" }
                .mapNotNull { runCatching { it.apply { isAccessible = true }.get(detail) }.getOrNull() }
                .firstOrNull() ?: return null
        val address = listOf("mac", "address", "bluetoothAddress", "deviceId")
            .mapNotNull { readString(info, it)?.uppercase() }.firstOrNull(BluetoothAdapter::checkBluetoothAddress)
            ?: return null
        val name = readString(info, "name") ?: readString(info, "deviceName")
        return address.takeIf { hook.isOppoAddress(it) || isOppoEarphoneName(name) }
    }

    private fun readString(target: Any, name: String): String? =
        runCatching { getObjectField(target, name) as? String }.getOrNull()
            ?: runCatching { callMethod(target, "get${name.replaceFirstChar { it.uppercaseChar() }}") as? String }.getOrNull()
}
