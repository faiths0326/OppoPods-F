package moe.chenxy.oppopods.hook.milink

import android.bluetooth.BluetoothAdapter
import android.content.ContentProvider
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.view.LayoutInflater
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import moe.chenxy.oppopods.BuildConfig
import moe.chenxy.oppopods.R
import moe.chenxy.oppopods.artwork.EarbudPairComposer
import moe.chenxy.oppopods.artwork.earbudPairArtworkUri
import moe.chenxy.oppopods.artwork.settingsDetailArtworkUri
import moe.chenxy.oppopods.hook.Log
import moe.chenxy.oppopods.hook.callMethod
import moe.chenxy.oppopods.hook.getObjectField
import moe.chenxy.oppopods.hook.setObjectField
import moe.chenxy.oppopods.pods.DeviceModelRegistry
import org.json.JSONObject

internal class MiLinkEarphoneArtworkHook(private val hook: MiLinkServiceHook) {
    private val main = Handler(Looper.getMainLooper())
    private val decoder = Executors.newSingleThreadExecutor()
    private val bindings = WeakHashMap<ImageView, ArtworkBinding>()
    private val artworkCache = ConcurrentHashMap<String, Drawable.ConstantState>()
    private val ballHeadsetFlags = WeakHashMap<View, Boolean>()
    private var detailIconField: Field? = null
    private var bluetoothCardIconField: Field? = null
    private var deviceIconConstructor: Constructor<*>? = null
    @Volatile private var providerContext: Context? = null
    private val loggedMdcIcons = ConcurrentHashMap.newKeySet<String>()

    fun install(detailClass: Class<*>?) {
        detailClass?.let(::installHeadSetsDetail)
        installDeviceGridCard()
        installBluetoothCard()
        installBallView()
        installHeadsetInfoBadge()
        installDeviceInfoIconHook()
        installDeviceControlProviderHook()
    }

    private fun installHeadSetsDetail(detailClass: Class<*>) {
        detailIconField = detailClass.declaredFields
            .singleOrNull { it.type == ImageView::class.java }
            ?.apply { isAccessible = true }

        runCatching {
            hook.hookAfter(hook.findMethod(detailClass.name, "onAttachedToWindow")) {
                val detail = instance as? View ?: return@hookAfter
                runOnMain(detail) { bindHeadSetsDetail(detail) }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink artwork attach skipped", it) }

        runCatching {
            hook.hookAfter(hook.findMethod(detailClass.name, "onDetachedFromWindow")) {
                val detail = instance as? View ?: return@hookAfter
                runOnMain(detail) { findDetailIconView(detail)?.let(::disposeImage) }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink artwork detach skipped", it) }

        findVoidMethod(detailClass, "a0")?.let { refresh ->
            runCatching {
                hook.hookAfter(refresh) {
                    val detail = instance as? View ?: return@hookAfter
                    runOnMain(detail) { bindHeadSetsDetail(detail) }
                }
            }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink artwork render skipped", it) }
        }

        for (setterName in listOf("setHeadsetDeviceInfo", "setHeadsetInfo")) {
            detailClass.declaredMethods
                .firstOrNull { it.name == setterName && it.parameterCount == 1 }
                ?.apply { isAccessible = true }
                ?.let { setter ->
                    runCatching {
                        hook.hookAfter(setter) {
                            val detail = instance as? View ?: return@hookAfter
                            if (detail.isAttachedToWindow) runOnMain(detail) { bindHeadSetsDetail(detail) }
                        }
                    }.onFailure { Log.d(MiLinkServiceHook.TAG, "hook MiLink artwork $setterName skipped", it) }
                }
        }
    }

    private fun installDeviceGridCard() {
        val holderClass = runCatching {
            hook.findClass("com.miui.circulate.world.view.ball.a0\$b")
        }.getOrNull() ?: return
        val itemBaseClass = runCatching {
            hook.findClass("com.miui.circulate.world.ui.devicelist.x")
        }.getOrNull()
        val bindMethod = holderClass.declaredMethods.firstOrNull { method ->
            method.parameterCount == 3 &&
                method.parameterTypes[1] == String::class.java &&
                Set::class.java.isAssignableFrom(method.parameterTypes[2]) &&
                (itemBaseClass == null || method.parameterTypes[0] == itemBaseClass)
        }?.apply { isAccessible = true } ?: return

        runCatching {
            hook.hookAfter(bindMethod) {
                val holder = instance ?: return@hookAfter
                val itemView = runCatching { getObjectField(holder, "itemView") as? View }.getOrNull() ?: return@hookAfter
                val iconView = findViewByName(itemView, "ivItem") as? ImageView
                    ?: runCatching { getObjectField(holder, "e") as? ImageView }.getOrNull()
                    ?: return@hookAfter
                val device = args.firstOrNull()
                runOnMain(iconView) { bindGridItem(iconView, device) }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink grid card artwork skipped", it) }
    }

    private fun installBluetoothCard() {
        val cardClass = runCatching {
            hook.findClass("com.miui.circulate.world.sticker.BluetoothCardView")
        }.getOrNull() ?: return
        val deviceInfoClass = runCatching {
            hook.findClass("com.miui.circulate.api.service.CirculateDeviceInfo")
        }.getOrNull() ?: return
        bluetoothCardIconField = runCatching {
            cardClass.getDeclaredField("A").apply { isAccessible = true }
        }.getOrNull()

        val bindMethod = cardClass.declaredMethods.firstOrNull { method ->
            method.parameterCount >= 3 && method.parameterTypes[0] == deviceInfoClass
        }?.apply { isAccessible = true } ?: return

        runCatching {
            hook.hookAfter(bindMethod) {
                val card = instance as? View ?: return@hookAfter
                val iconView = findViewByName(card, "device_item") as? ImageView
                    ?: runCatching { bluetoothCardIconField?.get(card) as? ImageView }.getOrNull()
                    ?: return@hookAfter
                val info = args.firstOrNull()
                val fallbackName = args.getOrNull(2) as? String
                runOnMain(iconView) { bindCirculateDeviceIcon(iconView, info, fallbackName) }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink BluetoothCardView artwork skipped", it) }
    }

    private fun installBallView() {
        val ballClass = runCatching {
            hook.findClass("com.miui.circulate.world.view.ball.Ball2")
        }.getOrNull() ?: return

        runCatching {
            hook.hookAfter(ballClass.getDeclaredMethod("setIcon", Int::class.javaPrimitiveType!!).apply { isAccessible = true }) {
                val ball = instance as? View ?: return@hookAfter
                val resId = args.firstOrNull() as? Int ?: return@hookAfter
                runOnMain(ball) {
                    val iconView = ballIconView(ball) ?: return@runOnMain
                    val resName = runCatching { ball.resources.getResourceEntryName(resId) }.getOrNull().orEmpty()
                    if (isHeadsetDrawableName(resName)) {
                        ballHeadsetFlags[ball] = true
                        bindBallIcon(ball, iconView)
                    } else {
                        ballHeadsetFlags.remove(ball)
                        detachImage(iconView)
                    }
                }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink Ball2.setIcon skipped", it) }

        ballClass.declaredMethods
            .filter { it.name == "setTitle" && it.parameterCount in 1..3 && it.parameterTypes[0] == String::class.java }
            .forEach { method ->
                runCatching {
                    method.isAccessible = true
                    hook.hookAfter(method) {
                        val ball = instance as? View ?: return@hookAfter
                        runOnMain(ball) {
                            if (ballHeadsetFlags[ball] != true) return@runOnMain
                            val iconView = ballIconView(ball) ?: return@runOnMain
                            bindBallIcon(ball, iconView)
                        }
                    }
                }.onFailure { Log.d(MiLinkServiceHook.TAG, "hook MiLink Ball2.setTitle skipped", it) }
            }

        runCatching {
            hook.hookAfter(ballClass.getDeclaredMethod("onDetachedFromWindow").apply { isAccessible = true }) {
                val ball = instance as? View ?: return@hookAfter
                runOnMain(ball) {
                    ballHeadsetFlags.remove(ball)
                    ballIconView(ball)?.let(::disposeImage)
                }
            }
        }.onFailure { Log.d(MiLinkServiceHook.TAG, "hook MiLink Ball2.onDetachedFromWindow skipped", it) }
    }

    private fun installHeadsetInfoBadge() {
        val badgeClass = runCatching {
            hook.findClass("com.miui.circulate.world.headset.ui.HeadsetInfoView")
        }.getOrNull() ?: return

        runCatching {
            hook.hookAfter(
                badgeClass.getDeclaredMethod("setHeadsetInfo", Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                    .apply { isAccessible = true }
            ) {
                val badge = instance as? View ?: return@hookAfter
                runOnMain(badge) {
                    val icon = findHeadsetInfoIcon(badge) ?: return@runOnMain
                    bindings[icon]?.applyArtwork()
                }
            }
        }.onFailure { Log.d(MiLinkServiceHook.TAG, "hook MiLink HeadsetInfoView.setHeadsetInfo skipped", it) }

        val controllerClass = runCatching { hook.findClass("hf.t") }.getOrNull() ?: return
        val badgeField = controllerClass.declaredFields
            .singleOrNull { it.type == badgeClass }
            ?.apply { isAccessible = true } ?: return
        val serviceInfoClass = runCatching { hook.findClass("com.miui.circulate.api.service.CirculateServiceInfo") }.getOrNull()
        val deviceInfoClass = runCatching { hook.findClass("com.miui.circulate.api.service.CirculateDeviceInfo") }.getOrNull()
        val headsetItemClass = runCatching { hook.findClass("com.miui.circulate.world.ui.devicelist.v") }.getOrNull()

        controllerClass.declaredMethods.filter { method ->
            (method.parameterCount == 1 && (method.parameterTypes[0] == serviceInfoClass ||
                method.parameterTypes[0] == headsetItemClass ||
                method.parameterTypes[0] == LayoutInflater::class.java)) ||
                (method.parameterCount == 2 && method.parameterTypes[0] == serviceInfoClass &&
                    method.parameterTypes[1] == deviceInfoClass)
        }.forEach { method ->
            runCatching {
                method.isAccessible = true
                hook.hookAfter(method) {
                    val controller = instance ?: return@hookAfter
                    val badge = runCatching { badgeField.get(controller) as? View }.getOrNull() ?: return@hookAfter
                    val icon = findHeadsetInfoIcon(badge) ?: return@hookAfter
                    val serviceInfo = runCatching { getObjectField(controller, "i") }.getOrNull()
                    val deviceInfo = runCatching { getObjectField(controller, "q") }.getOrNull()
                    val headsetItem = runCatching { getObjectField(controller, "t") }.getOrNull()
                    val address = addressFromHeadsetItem(headsetItem)
                        ?: validAddress(runCatching { getObjectField(serviceInfo, "deviceId") as? String }.getOrNull())
                        ?: addressFromCirculateDeviceInfo(deviceInfo)
                    val name = nameFromHeadsetItem(headsetItem)
                        ?: nameFromCirculateDeviceInfo(deviceInfo)
                    runOnMain(icon) {
                        if (address == null) {
                            detachImage(icon)
                        } else {
                            bindImage(icon, address, isOppoDevice(icon.context, address, name))
                        }
                    }
                }
            }.onFailure { Log.d(MiLinkServiceHook.TAG, "hook MiLink HeadsetContentController.${method.name} skipped", it) }
        }
    }

    private fun installDeviceInfoIconHook() {
        val deviceInfoClass = runCatching {
            hook.findClass("com.miui.circulate.device.api.DeviceInfo")
        }.getOrNull() ?: return

        val iconCls = runCatching { deviceInfoClass.getDeclaredField("icon").type }.getOrNull()
            ?: runCatching { hook.findClass("com.miui.circulate.device.api.d") }.getOrNull()
            ?: return
        val iconCtor = runCatching {
            iconCls.getDeclaredConstructor(Int::class.javaPrimitiveType!!, Any::class.java).apply {
                isAccessible = true
            }
        }.getOrNull() ?: return

        deviceIconConstructor = iconCtor

        runCatching {
            hook.hookAfter(deviceInfoClass.getDeclaredMethod("getIcon").apply { isAccessible = true }) {
                val info = instance ?: return@hookAfter
                val address = resolveOppoDeviceInfoAddress(info) ?: return@hookAfter
                createUriDeviceIcon(address)?.let { result = it }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink DeviceInfo.getIcon skipped", it) }

        runCatching {
            hook.hookAfter(deviceInfoClass.getDeclaredMethod("getPinIcon").apply { isAccessible = true }) {
                if (result == null) return@hookAfter
                val info = instance ?: return@hookAfter
                val address = resolveOppoDeviceInfoAddress(info) ?: return@hookAfter
                createUriDeviceIcon(address)?.let { result = it }
            }
        }.onFailure { Log.d(MiLinkServiceHook.TAG, "hook MiLink DeviceInfo.getPinIcon skipped", it) }

        runCatching {
            hook.hookBefore(
                deviceInfoClass.getDeclaredMethod("writeToParcel", Parcel::class.java, Int::class.javaPrimitiveType!!)
                    .apply { isAccessible = true }
            ) {
                val info = instance ?: return@hookBefore
                val address = resolveOppoDeviceInfoAddress(info) ?: return@hookBefore
                val uriIcon = createUriDeviceIcon(address) ?: return@hookBefore
                runCatching { setObjectField(info, "icon", uriIcon) }.onFailure { }
                if (runCatching { getObjectField(info, "pinIcon") }.getOrNull() != null) {
                    runCatching { setObjectField(info, "pinIcon", uriIcon) }.onFailure { }
                }
            }
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink DeviceInfo.writeToParcel skipped", it) }
    }

    private fun installDeviceControlProviderHook() {
        val providerClass = runCatching {
            hook.findClass("com.miui.circulate.device.service.DeviceControlProvider")
        }.getOrNull() ?: return

        val queryMethod = runCatching {
            providerClass.getDeclaredMethod(
                "query",
                Uri::class.java,
                Array<String>::class.java,
                String::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply { isAccessible = true }
        }.getOrNull() ?: return

        runCatching {
            hook.hookAfter(queryMethod) {
                val provider = instance as? ContentProvider
                val ctx = provider?.context?.let { it.applicationContext ?: it }
                if (ctx != null) {
                    providerContext = ctx
                    if (hook.context == null) {
                        hook.registerStatusReceiver(ctx)
                    }
                    hook.ensureStateLoaded(ctx)
                }
                val cursor = result as? Cursor ?: return@hookAfter
                val queryUri = args.firstOrNull() as? Uri
                val rewritten = rewriteDeviceControlCursor(cursor, effectiveContext(ctx), queryUri)
                if (rewritten != null) {
                    result = rewritten
                }
            }
            Log.i(MiLinkServiceHook.TAG, "hook MiLink DeviceControlProvider.query installed")
        }.onFailure { Log.w(MiLinkServiceHook.TAG, "hook MiLink DeviceControlProvider.query skipped", it) }
    }

    private fun rewriteDeviceControlCursor(cursor: Cursor, context: Context?, queryUri: Uri?): Cursor? {
        if (cursor.isClosed || cursor.count <= 0) return null
        val columns = cursor.columnNames ?: return null
        val iconIdx = columns.indexOf("icon")
        val pinIconIdx = columns.indexOf("pinIcon")
        if (iconIdx < 0 && pinIconIdx < 0) return null

        val idIdx = columns.indexOf("id")
        val macIdx = columns.indexOf("mac")
        val typeIdx = columns.indexOf("deviceType")
        val titleIdx = columns.indexOf("title")

        val savedPosition = cursor.position
        val replacements = arrayOfNulls<String>(cursor.count)
        var changed = false

        try {
            for (row in 0 until cursor.count) {
                if (!cursor.moveToPosition(row)) break
                val deviceType = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) cursor.getString(typeIdx) else null
                if (!isHeadsetDeviceType(deviceType)) continue
                val rowId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getString(idIdx) else null
                val rowMac = if (macIdx >= 0 && !cursor.isNull(macIdx)) cursor.getString(macIdx) else null
                val rowTitle = if (titleIdx >= 0 && !cursor.isNull(titleIdx)) cursor.getString(titleIdx) else null
                val address = resolveOppoRowAddress(context, rowId, rowMac, rowTitle) ?: continue
                val uriJson = uriIconJson(address)
                val existingIcon = if (iconIdx >= 0 && !cursor.isNull(iconIdx)) cursor.getString(iconIdx) else null
                val existingPinIcon = if (pinIconIdx >= 0 && !cursor.isNull(pinIconIdx)) cursor.getString(pinIconIdx) else null
                if (existingIcon != uriJson || (pinIconIdx >= 0 && existingPinIcon != null && existingPinIcon != uriJson)) {
                    replacements[row] = uriJson
                    changed = true
                    val logKey = "${queryUri?.path}|$deviceType|$address"
                    if (loggedMdcIcons.add(logKey)) {
                        Log.i(
                            MiLinkServiceHook.TAG,
                            "MDC cursor icon replaced path=${queryUri?.path} type=$deviceType title=$rowTitle mac=$address",
                        )
                    }
                }
            }

            if (!changed) {
                cursor.moveToPosition(savedPosition)
                return null
            }

            val copy = MatrixCursor(columns, cursor.count)
            for (row in 0 until cursor.count) {
                if (!cursor.moveToPosition(row)) break
                val replacement = replacements[row]
                val values = Array<Any?>(columns.size) { col ->
                    when {
                        replacement != null && col == iconIdx -> replacement
                        replacement != null && col == pinIconIdx && !cursor.isNull(col) -> replacement
                        cursor.isNull(col) -> null
                        else -> when (cursor.getType(col)) {
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(col)
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(col)
                            Cursor.FIELD_TYPE_STRING -> cursor.getString(col)
                            Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(col)
                            else -> null
                        }
                    }
                }
                copy.addRow(values)
            }

            runCatching {
                val extras = cursor.extras
                if (extras != null && extras != Bundle.EMPTY) {
                    copy.extras = extras
                }
            }.onFailure { }
            val resolver = context?.contentResolver
            if (resolver != null) {
                runCatching {
                    val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.notificationUris else null
                    if (!uris.isNullOrEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        copy.setNotificationUris(resolver, uris)
                    } else {
                        cursor.notificationUri?.let { copy.setNotificationUri(resolver, it) }
                    }
                }.onFailure { }
            }
            runCatching { cursor.close() }.onFailure { }
            return copy
        } catch (t: Throwable) {
            Log.w(MiLinkServiceHook.TAG, "rewrite MDC DeviceControlProvider cursor failed", t)
            runCatching { if (!cursor.isClosed) cursor.moveToPosition(savedPosition) }.onFailure { }
            return null
        }
    }

    private fun resolveOppoRowAddress(context: Context?, rowId: String?, rowMac: String?, rowTitle: String?): String? {
        val candidate = validAddress(rowMac) ?: validAddress(rowId)
        if (candidate != null) {
            return candidate.takeIf { isOppoDevice(context, it, rowTitle) }
        }
        return hook.resolveOppoAddressByName(rowTitle)
    }

    private fun effectiveContext(preferred: Context? = null): Context? = preferred ?: hook.context ?: providerContext

    private fun resolveOppoDeviceInfoAddress(info: Any): String? {
        val deviceType = runCatching { callMethod(info, "getDeviceType") as? String }.getOrNull()
        if (!isHeadsetDeviceType(deviceType)) return null
        val title = runCatching { callMethod(info, "getTitle") as? String }.getOrNull()
        val ctx = effectiveContext()
        hook.ensureStateLoaded(ctx)
        val mac = validAddress(runCatching { callMethod(info, "getMac") as? String }.getOrNull())
            ?: validAddress(runCatching { callMethod(info, "getId") as? String }.getOrNull())
        if (mac != null) {
            return mac.takeIf { isOppoDevice(ctx, it, title) }
        }
        return hook.resolveOppoAddressByName(title)
    }

    private fun createUriDeviceIcon(address: String): Any? = runCatching {
        deviceIconConstructor?.newInstance(DEVICE_ICON_TYPE_URI, pairIconUriString(address))
    }.getOrNull()

    private fun pairIconUriString(address: String): String =
        earbudPairArtworkUri.buildUpon().appendPath(address.uppercase(Locale.ROOT)).build().toString()

    private fun uriIconJson(address: String): String =
        JSONObject()
            .put("t", DEVICE_ICON_TYPE_URI)
            .put("d", pairIconUriString(address))
            .toString()

    private fun bindHeadSetsDetail(detail: View) {
        val image = findDetailIconView(detail) ?: return
        val info = deviceInfo(detail)
        val address = detailAddress(detail, info) ?: return
        val name = detailName(detail, info)
        bindImage(image, address, isOppoDevice(detail.context, address, name))
    }

    private fun bindGridItem(iconView: ImageView, item: Any?) {
        if (item == null) {
            detachImage(iconView)
            return
        }
        when (item.javaClass.name) {
            "com.miui.circulate.world.ui.devicelist.v" -> {
                val address = addressFromHeadsetItem(item)
                val name = nameFromHeadsetItem(item)
                if (address == null) {
                    detachImage(iconView)
                } else {
                    bindImage(iconView, address, isOppoDevice(iconView.context, address, name))
                }
            }
            "com.miui.circulate.world.ui.devicelist.c" -> {
                val info = runCatching { callMethod(item, "c") }.getOrNull()
                bindCirculateDeviceIcon(iconView, info, fallbackName = null)
            }
            else -> detachImage(iconView)
        }
    }

    private fun bindCirculateDeviceIcon(iconView: ImageView, circulateInfo: Any?, fallbackName: String?) {
        if (circulateInfo == null || !isHeadsetCirculateDevice(circulateInfo)) {
            detachImage(iconView)
            return
        }
        val address = addressFromCirculateDeviceInfo(circulateInfo)
        val name = nameFromCirculateDeviceInfo(circulateInfo) ?: fallbackName
        if (address == null) {
            detachImage(iconView)
        } else {
            bindImage(iconView, address, isOppoDevice(iconView.context, address, name))
        }
    }

    private fun bindBallIcon(ball: View, iconView: ImageView) {
        val title = runCatching { callMethod(ball, "getMainTitleText") as? String }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { callMethod(ball, "getTitle") as? String }.getOrNull()?.takeIf { it.isNotBlank() }
        val address = hook.resolveOppoAddressByName(title)
        if (address == null) {
            detachImage(iconView)
        } else {
            bindImage(iconView, address, isOppo = true)
        }
    }

    private fun bindImage(image: ImageView, address: String, isOppo: Boolean) {
        val normalized = address.uppercase(Locale.ROOT)
        val previous = bindings[image]
        if (previous?.matches(normalized, isOppo) == true) {
            previous.applyArtwork()
            return
        }
        previous?.detach()
        bindings[image] = ArtworkBinding(image, normalized, isOppo)
    }

    /** Detaches listeners without restoring an old drawable (safe for recycled ViewHolders). */
    private fun detachImage(image: ImageView) {
        bindings.remove(image)?.detach()
    }

    private fun disposeImage(image: ImageView) {
        bindings.remove(image)?.dispose()
    }

    private fun runOnMain(view: View, action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching(action).onFailure { Log.d(MiLinkServiceHook.TAG, "MiLink artwork bind failed", it) }
        } else {
            view.post {
                runCatching(action).onFailure { Log.d(MiLinkServiceHook.TAG, "MiLink artwork bind failed", it) }
            }
        }
    }

    private fun findDetailIconView(detail: View): ImageView? =
        findViewByName(detail, "device_item") as? ImageView
            ?: runCatching { detailIconField?.get(detail) as? ImageView }.getOrNull()

    private fun findHeadsetInfoIcon(badge: View): ImageView? =
        findViewByName(badge, "headset_icon") as? ImageView
            ?: runCatching { getObjectField(badge, "A") as? ImageView }.getOrNull()

    private fun ballIconView(ball: View): ImageView? =
        runCatching { callMethod(ball, "getMIcon") as? ImageView }.getOrNull()
            ?: runCatching { getObjectField(ball, "A") as? ImageView }.getOrNull()

    private fun findViewByName(root: View, name: String): View? {
        val packages = listOf(root.context.packageName, "com.milink.service").distinct()
        for (pkg in packages) {
            val id = root.resources.getIdentifier(name, "id", pkg)
            if (id != 0) root.findViewById<View>(id)?.let { return it }
        }
        return null
    }

    private fun deviceInfo(detail: View): Any? =
        runCatching { callMethod(detail, "getHeadsetDeviceInfo") }.getOrNull()
            ?: runCatching { getObjectField(detail, "headsetDeviceInfo") }.getOrNull()

    private fun detailAddress(detail: View, info: Any?): String? {
        val fromInfo = listOf("mac", "address", "bluetoothAddress", "deviceId").firstNotNullOfOrNull { field ->
            validAddress(runCatching { getObjectField(info, field) as? String }.getOrNull())
        }
        if (fromInfo != null) return fromInfo
        return runCatching {
            val serviceInfo = callMethod(detail, "getHeadsetInfo")
            validAddress(getObjectField(serviceInfo, "deviceId") as? String)
        }.getOrNull()
    }

    private fun detailName(detail: View, info: Any?): String? {
        val fromInfo = runCatching { getObjectField(info, "name") as? String }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (fromInfo != null) return fromInfo
        return (findViewByName(detail, "headset_device_name") as? TextView)
            ?.text?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun addressFromHeadsetItem(item: Any?): String? {
        if (item == null) return null
        val headsetInfo = runCatching { callMethod(item, "c") }.getOrNull()
        val fromHeadset = listOf("mac", "deviceId").firstNotNullOfOrNull { field ->
            validAddress(runCatching { getObjectField(headsetInfo, field) as? String }.getOrNull())
        }
        if (fromHeadset != null) return fromHeadset
        val serviceInfo = runCatching { callMethod(item, "f") }.getOrNull()
            ?: runCatching { getObjectField(item, "a") }.getOrNull()
        return validAddress(runCatching { getObjectField(serviceInfo, "deviceId") as? String }.getOrNull())
    }

    private fun nameFromHeadsetItem(item: Any?): String? {
        if (item == null) return null
        val direct = runCatching { callMethod(item, "getName") as? String }.getOrNull()?.takeIf { it.isNotBlank() }
        if (direct != null) return direct
        val headsetInfo = runCatching { callMethod(item, "c") }.getOrNull()
        return runCatching { getObjectField(headsetInfo, "name") as? String }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun isHeadsetCirculateDevice(info: Any?): Boolean {
        if (info == null) return false
        val type = runCatching { getObjectField(info, "devicesType") as? String }.getOrNull()
        if (type in HEADSET_DEVICE_TYPES) return true
        return runCatching { callMethod(info, "find", HEADSET_SERVICE_TYPE) != null }.getOrDefault(false)
    }

    private fun addressFromCirculateDeviceInfo(info: Any?): String? {
        if (info == null) return null
        val fromService = runCatching {
            val service = callMethod(info, "find", HEADSET_SERVICE_TYPE)
            validAddress(getObjectField(service, "deviceId") as? String)
        }.getOrNull()
        if (fromService != null) return fromService

        val fromProps = runCatching {
            val props = getObjectField(info, "deviceProperties")
            validAddress(callMethod(props, "getString", "bluetooth_mac", "") as? String)
        }.getOrNull()
        if (fromProps != null) return fromProps

        val fromId = validAddress(runCatching { getObjectField(info, "id") as? String }.getOrNull())
        if (fromId != null) return fromId

        val services = runCatching { getObjectField(info, "circulateServices") as? Iterable<*> }.getOrNull()
        return services?.firstNotNullOfOrNull { service ->
            validAddress(runCatching { getObjectField(service, "deviceId") as? String }.getOrNull())
        }
    }

    private fun nameFromCirculateDeviceInfo(info: Any?): String? =
        runCatching { getObjectField(info, "devicesName") as? String }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    private fun validAddress(value: String?): String? =
        value?.trim()?.uppercase(Locale.ROOT)?.takeIf(BluetoothAdapter::checkBluetoothAddress)

    private fun isHeadsetDrawableName(name: String): Boolean =
        name.startsWith("circulate_headset_icon") || name == "circulate_single_battery_headset_icon"

    private fun isHeadsetDeviceType(deviceType: String?): Boolean {
        if (deviceType.isNullOrBlank()) return false
        return deviceType.contains("headset", ignoreCase = true) ||
            deviceType.contains("earphone", ignoreCase = true) ||
            deviceType.contains("airpods", ignoreCase = true)
    }

    private fun isOppoDevice(context: Context?, address: String, name: String?): Boolean {
        val ctx = effectiveContext(context)
        hook.ensureStateLoaded(ctx)
        if (hook.isOppoAddress(address)) return true
        if (name?.contains("oppo", ignoreCase = true) == true) return true
        if (ctx != null && DeviceModelRegistry.byDeviceName(ctx, name) != null) return true
        return hook.bluetoothDevice(address)?.let(hook::isOppoPod) == true
    }

    private fun loadEarbudPairDrawable(context: Context, address: String, isOppo: Boolean): Drawable? {
        val uri = earbudPairArtworkUri.buildUpon()
            .appendPath(address.uppercase(Locale.ROOT))
            .appendQueryParameter("fallback", if (isOppo) "true" else "false")
            .build()
        val decoded = runCatching {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri))
        }.getOrNull()
        if (decoded != null) return decoded
        if (!isOppo) return null
        return loadFallbackPairDrawable(context)
    }

    private fun loadFallbackPairDrawable(context: Context): Drawable? {
        val moduleRes = runCatching {
            context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY).resources
        }.getOrNull() ?: return null
        val left = BitmapFactory.decodeResource(moduleRes, R.drawable.img_left)
        val right = BitmapFactory.decodeResource(moduleRes, R.drawable.img_right)
        if (left != null && right != null) {
            return try {
                EarbudPairComposer.compose(left, right)?.let { BitmapDrawable(context.resources, it) }
            } finally {
                left.recycle()
                right.recycle()
            }
        }
        left?.recycle()
        right?.recycle()
        return null
    }

    private fun findVoidMethod(type: Class<*>, name: String, vararg parameters: Class<*>): Method? =
        type.declaredMethods.firstOrNull { method ->
            method.returnType == Void.TYPE && method.parameterTypes.contentEquals(parameters) &&
                (method.name == name || method.name.matches(Regex("m[0-9]+$name")))
        }?.apply { isAccessible = true }

    private inner class ArtworkBinding(
        image: ImageView,
        private val address: String,
        private val isOppo: Boolean,
    ) : View.OnAttachStateChangeListener {
        private val view = WeakReference(image)
        private val appContext = image.context.applicationContext ?: image.context
        private val resolver = appContext.contentResolver
        private var generation = 0
        private var observing = false
        private var active = true
        private var drawable: Drawable? = null
        private var nativeDrawable: Drawable? = null
        private var nativeScale: ImageView.ScaleType? = null
        private val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                artworkCache.clear()
                if (active) refresh()
            }
        }
        private val keepArtwork = ViewTreeObserver.OnPreDrawListener {
            if (active) applyArtwork()
            true
        }

        init {
            artworkCache[address]?.let { state ->
                drawable = state.newDrawable(image.resources).mutate()
                applyArtwork()
            }
            image.addOnAttachStateChangeListener(this)
            if (image.isAttachedToWindow) {
                onViewAttachedToWindow(image)
            } else {
                refresh()
            }
        }

        fun matches(address: String, isOppo: Boolean): Boolean =
            this.address.equals(address, ignoreCase = true) && this.isOppo == isOppo

        override fun onViewAttachedToWindow(view: View) {
            if (!active) return
            if (!observing) {
                observing = runCatching {
                    resolver.registerContentObserver(settingsDetailArtworkUri, true, observer)
                }.isSuccess
            }
            if (view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.removeOnPreDrawListener(keepArtwork)
                view.viewTreeObserver.addOnPreDrawListener(keepArtwork)
            }
            applyArtwork()
            refresh()
        }

        override fun onViewDetachedFromWindow(view: View) {
            generation++
            if (observing) {
                runCatching { resolver.unregisterContentObserver(observer) }.onFailure { }
                observing = false
            }
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(keepArtwork)
        }

        private fun refresh() {
            if (!active) return
            val request = ++generation
            decoder.execute {
                val loaded = loadEarbudPairDrawable(appContext, address, isOppo)
                if (loaded is BitmapDrawable) {
                    loaded.constantState?.let { artworkCache[address] = it }
                } else if (loaded == null) {
                    artworkCache.remove(address)
                }
                main.post {
                    if (!active) return@post
                    val image = view.get() ?: return@post
                    if (request != generation) return@post
                    if (loaded == null) {
                        restoreNative()
                    } else {
                        drawable = loaded
                        applyArtwork()
                    }
                }
            }
        }

        fun applyArtwork() {
            if (!active) return
            val image = view.get() ?: return
            val artwork = drawable ?: return
            if (image.drawable === artwork) return
            if (nativeDrawable == null) {
                nativeDrawable = image.drawable
                nativeScale = image.scaleType
            }
            image.setImageDrawable(artwork)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            (artwork as? Animatable)?.start()
        }

        private fun restoreNative() {
            val image = view.get() ?: return
            if (drawable != null && image.drawable === drawable) {
                image.setImageDrawable(nativeDrawable)
                nativeScale?.let { image.scaleType = it }
            }
            drawable = null
            nativeDrawable = null
            nativeScale = null
        }

        fun detach() {
            active = false
            generation++
            val image = view.get() ?: return
            onViewDetachedFromWindow(image)
            image.removeOnAttachStateChangeListener(this)
            drawable = null
            nativeDrawable = null
            nativeScale = null
        }

        fun dispose() {
            active = false
            generation++
            val image = view.get() ?: return
            onViewDetachedFromWindow(image)
            image.removeOnAttachStateChangeListener(this)
            restoreNative()
        }
    }

    private companion object {
        const val DEVICE_ICON_TYPE_URI = 3
        const val HEADSET_SERVICE_TYPE = 0x80000
        val HEADSET_DEVICE_TYPES = setOf("Headset", "airPods", "airPodsHeadPhones")
    }
}
