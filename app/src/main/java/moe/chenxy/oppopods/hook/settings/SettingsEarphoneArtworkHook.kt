package moe.chenxy.oppopods.hook.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Instrumentation
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.database.ContentObserver
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executors
import moe.chenxy.oppopods.artwork.settingsDetailArtworkUri
import moe.chenxy.oppopods.hook.HookContext
import moe.chenxy.oppopods.hook.Log
import moe.chenxy.oppopods.hook.callMethod
import moe.chenxy.oppopods.hook.getObjectField

@SuppressLint("MissingPermission")
internal object SettingsEarphoneArtworkHook : HookContext() {
    private const val TAG = "OppoPods-SettingsArtwork"
    private const val NATIVE_FRAGMENT = "com.android.settings.bluetooth.MiuiHeadsetFragment"
    private const val PLUGIN_ACTIVITY = "plugin.settings.java.JavaActivity"
    private const val PLUGIN_FRAGMENT = "plugin.settings.java.MiuiHeadsetFragment"
    private val main = Handler(Looper.getMainLooper())
    private val decoder = Executors.newSingleThreadExecutor()
    private val hookedClasses = mutableSetOf<Class<*>>()
    private val bindings = WeakHashMap<Any, ArtworkBinding>()

    override fun onHook() {
        hookFragment(appClassLoader, NATIVE_FRAGMENT)
        hookFragment(appClassLoader, PLUGIN_FRAGMENT)
        runCatching {
            hookAfter(Instrumentation::class.java.getDeclaredMethod(
                "newActivity", ClassLoader::class.java, String::class.java, Intent::class.java,
            )) {
                val activity = result as? Activity ?: return@hookAfter
                if (activity.javaClass.name == PLUGIN_ACTIVITY) hookFragment(activity.classLoader, PLUGIN_FRAGMENT)
            }
        }.onFailure { Log.w(TAG, "Settings headset plugin loader observer unavailable", it) }
    }

    @Synchronized
    private fun hookFragment(loader: ClassLoader, className: String) {
        val fragmentClass = runCatching { Class.forName(className, false, loader) }.getOrNull() ?: return
        if (!hookedClasses.add(fragmentClass)) return
        for (method in fragmentClass.declaredMethods) {
            when {
                method.name == "onCreateView" && method.parameterCount == 3 ||
                    method.name == "onServiceConnected" && method.parameterCount == 0 ||
                    method.name == "onViewCreated" && method.parameterCount == 2 ||
                    method.name == "onResume" && method.parameterCount == 0 -> runCatching {
                    method.isAccessible = true
                    hookAfter(method) {
                        val fragment = instance ?: return@hookAfter
                        runCatching {
                            val root = result as? View ?: (getObjectField(fragment, "mRootView") as? View)
                            if (root != null) bind(fragment, root)
                        }.onFailure { Log.d(TAG, "Could not bind headset artwork", it) }
                    }
                }.onFailure { Log.w(TAG, "Settings artwork hook unavailable for ${method.name}", it) }
                method.name == "onDestroyView" && method.parameterCount == 0 -> runCatching {
                    method.isAccessible = true
                    hookAfter(method) { bindings.remove(instance)?.dispose() }
                }.onFailure { Log.d(TAG, "Settings artwork cleanup hook unavailable", it) }
            }
        }
    }

    private fun bind(fragment: Any, root: View) {
        val intent = (runCatching { callMethod(fragment, "getActivity") }.getOrNull() as? Activity)?.intent
        val device = runCatching { getObjectField(fragment, "mDevice") as? BluetoothDevice }.getOrNull()
            ?: intent?.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        val address = (device?.address ?: intent?.getStringExtra("bluetoothaddress")
            ?: runCatching { getObjectField(fragment, "mDeviceMacAddress") as? String }.getOrNull())
            ?.uppercase()?.takeIf(BluetoothAdapter::checkBluetoothAddress) ?: return
        val packages = listOf(root.context.packageName, "com.android.settings", "com.xiaomi.settings.headsetplugin.java").distinct()
        val ids = packages.map { root.resources.getIdentifier("tic", "id", it) }.filter { it != 0 }
        val resourceClass = if (fragment.javaClass.name == PLUGIN_FRAGMENT) "plugin.settings.java.R\$id" else "com.android.settings.R\$id"
        val generatedId = runCatching {
            Class.forName(resourceClass, false, fragment.javaClass.classLoader).getField("tic").getInt(null)
        }.getOrDefault(0)
        val image = (ids + generatedId).firstNotNullOfOrNull { id ->
            if (id == 0) null else root.findViewById<View>(id) as? ImageView
        } ?: return
        val previous = bindings[fragment]
        if (previous?.matches(image, address) == true) {
            previous.applyArtwork()
            return
        }
        previous?.dispose()
        bindings[fragment] = ArtworkBinding(image, address)
    }

    private class ArtworkBinding(image: ImageView, private val address: String) : View.OnAttachStateChangeListener {
        private val view = WeakReference(image)
        private val resolver = image.context.applicationContext.contentResolver
        private var generation = 0
        private var observing = false
        private var drawable: Drawable? = null
        private var nativeDrawable: Drawable? = null
        private var nativeScale: ImageView.ScaleType? = null
        private val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        private val keepArtwork = android.view.ViewTreeObserver.OnPreDrawListener {
            applyArtwork()
            true
        }

        init {
            image.addOnAttachStateChangeListener(this)
            if (image.isAttachedToWindow) onViewAttachedToWindow(image)
        }

        fun matches(image: ImageView, address: String): Boolean = view.get() === image && this.address == address

        override fun onViewAttachedToWindow(view: View) {
            if (!observing) {
                observing = runCatching {
                    resolver.registerContentObserver(settingsDetailArtworkUri, true, observer)
                }.isSuccess
            }
            view.viewTreeObserver.addOnPreDrawListener(keepArtwork)
            refresh()
        }

        override fun onViewDetachedFromWindow(view: View) {
            generation++
            if (observing) {
                runCatching { resolver.unregisterContentObserver(observer) }
                observing = false
            }
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(keepArtwork)
        }

        private fun refresh() {
            val request = ++generation
            val uri = settingsDetailArtworkUri.buildUpon().appendPath(address).build()
            decoder.execute {
                val loaded = runCatching {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                        val width = info.size.width
                        val height = info.size.height
                        val longest = maxOf(width, height)
                        if (longest > 1_024) {
                            decoder.setTargetSize((width * 1_024L / longest).toInt().coerceAtLeast(1),
                                (height * 1_024L / longest).toInt().coerceAtLeast(1))
                        }
                    }
                }.getOrNull()
                main.post {
                    val image = view.get() ?: return@post
                    if (request != generation || !image.isAttachedToWindow) return@post
                    restoreNative()
                    drawable = loaded
                    applyArtwork()
                }
            }
        }

        fun applyArtwork() {
            val image = view.get() ?: return
            val artwork = drawable ?: return
            if (image.drawable === artwork) return
            nativeDrawable = image.drawable
            nativeScale = image.scaleType
            image.setImageDrawable(artwork)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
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

        fun dispose() {
            val image = view.get() ?: return
            onViewDetachedFromWindow(image)
            image.removeOnAttachStateChangeListener(this)
            restoreNative()
        }
    }
}
