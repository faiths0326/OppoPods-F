package moe.chenxy.oppopods.artwork

import android.bluetooth.BluetoothAdapter
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import moe.chenxy.oppopods.R
import moe.chenxy.oppopods.bluetooth.EarphoneAddresses
import moe.chenxy.oppopods.config.ConfigManager
import java.io.File

private const val SETTINGS_DETAIL_PATH = "settings-detail"
private const val EARBUD_PART_PATH = "earbud-part"
private const val EARBUD_PAIR_PATH = "earbud-pair"
private const val PAIR_CACHE_DIR = "earbud_pair_cache"
private const val MAX_PART_DECODE_DIMENSION = 512

private val DETAIL_ARTWORK_CALLERS = setOf("com.android.settings", "com.milink.service")
private val PAIR_ARTWORK_CALLERS = setOf(
    "com.android.settings",
    "com.milink.service",
    "com.android.systemui",
    "miui.systemui.plugin",
    "com.xiaomi.smarthome",
    "com.miui.home",
    "com.xiaomi.bluetooth",
    "com.xiaomi.mi_connect_service",
    "com.xiaomi.mirror",
)

internal val settingsDetailArtworkUri: Uri = Uri.Builder()
    .scheme("content")
    .authority(PodImagePrefs.AUTHORITY)
    .appendPath(SETTINGS_DETAIL_PATH)
    .build()

internal val earbudPartArtworkUri: Uri = Uri.Builder()
    .scheme("content")
    .authority(PodImagePrefs.AUTHORITY)
    .appendPath(EARBUD_PART_PATH)
    .build()

internal val earbudPairArtworkUri: Uri = Uri.Builder()
    .scheme("content")
    .authority(PodImagePrefs.AUTHORITY)
    .appendPath(EARBUD_PAIR_PATH)
    .build()

class PodImageProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("Pod images are read-only")
        val context = context ?: return null
        val prefs = context.getSharedPreferences(ConfigManager.PREFS_NAME, Context.MODE_PRIVATE)
        val segments = uri.pathSegments
        if (segments.firstOrNull() == SETTINGS_DETAIL_PATH) {
            if (callingPackage !in DETAIL_ARTWORK_CALLERS || segments.size != 2) return null
            val address = segments[1].uppercase()
            if (!BluetoothAdapter.checkBluetoothAddress(address)) return null
            return openEarphoneResource(context, prefs, address, PodImageResource.BOX)
        }
        if (segments.firstOrNull() == EARBUD_PART_PATH) {
            if (callingPackage !in DETAIL_ARTWORK_CALLERS || segments.size != 3) return null
            val resource = when (segments[1].lowercase()) {
                "left" -> PodImageResource.LEFT
                "right" -> PodImageResource.RIGHT
                "box" -> PodImageResource.BOX
                else -> return null
            }
            val address = segments[2].uppercase()
            if (!BluetoothAdapter.checkBluetoothAddress(address)) return null
            return openEarphoneResource(context, prefs, address, resource)
        }
        if (segments.firstOrNull() == EARBUD_PAIR_PATH) {
            if (!isAllowedPairArtworkCaller() || segments.size != 2) return null
            val address = segments[1].uppercase()
            if (!BluetoothAdapter.checkBluetoothAddress(address)) return null
            val allowFallback = uri.getBooleanQueryParameter("fallback", true)
            return openEarbudPair(context, prefs, address, allowFallback)
        }
        val fileName = segments.singleOrNull() ?: return null
        val allowedNames = PodImagePrefs.load(prefs).flatMap { earphone ->
            PodImageResource.entries.mapNotNull { resource ->
                earphone.imagePath(resource)?.let { File(it).name }
            }
        }.toSet()
        if (fileName !in allowedNames) return null
        val dir = PodImagePrefs.imageDir(context)
        val file = File(dir, fileName).canonicalFile
        if (file.parentFile != dir.canonicalFile || !file.isFile) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun isAllowedPairArtworkCaller(): Boolean {
        val pkg = callingPackage
        return pkg in PAIR_ARTWORK_CALLERS ||
            pkg?.startsWith("com.miui.") == true ||
            pkg?.startsWith("com.xiaomi.") == true ||
            pkg?.startsWith("com.android.") == true ||
            Binder.getCallingUid() == Process.SYSTEM_UID
    }

    private fun openEarphoneResource(
        context: Context,
        prefs: SharedPreferences,
        address: String,
        resource: PodImageResource,
    ): ParcelFileDescriptor? {
        val file = findEarphoneResourceFile(context, prefs, address, resource) ?: return null
        return runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
    }

    private fun findEarphoneResourceFile(
        context: Context,
        prefs: SharedPreferences,
        address: String,
        resource: PodImageResource,
    ): File? {
        val addresses = EarphoneAddresses.decode(prefs.getStringSet(EarphoneAddresses.PREF_KEY, emptySet()).orEmpty())
        val directory = PodImagePrefs.imageDir(context).canonicalFile
        val candidates = PodImagePrefs.load(prefs)
            .filter { addresses.same(it.address, address) && it.imagePath(resource) != null }
            .sortedWith(compareByDescending<EarphonePref> { resource == PodImageResource.BOX && it.customBoxImage }
                .thenByDescending { it.address.equals(address, ignoreCase = true) }
                .thenByDescending { it.lastConnectedAt })
        for (entry in candidates) {
            val file = runCatching { entry.imagePath(resource)?.let { File(it).canonicalFile } }.getOrNull() ?: continue
            if (file.parentFile == directory && file.isFile) return file
        }
        return null
    }

    private fun openEarbudPair(
        context: Context,
        prefs: SharedPreferences,
        address: String,
        allowFallback: Boolean,
    ): ParcelFileDescriptor? {
        val leftFile = findEarphoneResourceFile(context, prefs, address, PodImageResource.LEFT)
        val rightFile = findEarphoneResourceFile(context, prefs, address, PodImageResource.RIGHT)
        if (leftFile != null && rightFile != null) {
            val key = "${safeKey(address)}_v${EarbudPairLayout.LAYOUT_VERSION}_${leftFile.name}_${rightFile.name}.png"
            val cached = renderOrGetCachedPair(context, safeKey(address), key) {
                val left = decodeScaledFile(leftFile)
                val right = decodeScaledFile(rightFile)
                if (left != null && right != null) {
                    try {
                        EarbudPairComposer.compose(left, right)
                    } finally {
                        left.recycle()
                        right.recycle()
                    }
                } else {
                    left?.recycle()
                    right?.recycle()
                    null
                }
            }
            if (cached != null) {
                return runCatching { ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
            }
        }

        // If the user only imported a custom box image without left/right parts, honor it.
        val boxFile = findEarphoneResourceFile(context, prefs, address, PodImageResource.BOX)
        if (boxFile != null) {
            return runCatching { ParcelFileDescriptor.open(boxFile, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
        }

        if (!allowFallback) return null

        val fallbackKey = "default_v${EarbudPairLayout.LAYOUT_VERSION}.png"
        val fallbackFile = renderOrGetCachedPair(context, "default", fallbackKey) {
            val left = BitmapFactory.decodeResource(context.resources, R.drawable.img_left)
            val right = BitmapFactory.decodeResource(context.resources, R.drawable.img_right)
            if (left != null && right != null) {
                try {
                    EarbudPairComposer.compose(left, right)
                } finally {
                    left.recycle()
                    right.recycle()
                }
            } else {
                left?.recycle()
                right?.recycle()
                null
            }
        } ?: return null
        return runCatching { ParcelFileDescriptor.open(fallbackFile, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
    }

    private fun renderOrGetCachedPair(
        context: Context,
        addressPrefix: String,
        fileName: String,
        render: () -> Bitmap?,
    ): File? = synchronized(pairCacheLock) {
        val cacheDir = File(context.cacheDir, PAIR_CACHE_DIR).apply { mkdirs() }
        val target = File(cacheDir, fileName)
        if (target.isFile && target.length() > 0) return target
        val bitmap = render() ?: return null
        val temp = File(cacheDir, "$fileName.tmp")
        val saved = try {
            temp.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) } &&
                temp.length() > 0
        } catch (_: Exception) {
            false
        } finally {
            bitmap.recycle()
        }
        if (!saved) {
            temp.delete()
            return null
        }
        cacheDir.listFiles()?.forEach { existing ->
            if (existing.name.startsWith("${addressPrefix}_") && existing.name != fileName && existing != temp) {
                existing.delete()
            }
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        target.takeIf { it.isFile && it.length() > 0 }
    }

    private fun decodeScaledFile(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / (sample * 2) >= MAX_PART_DECODE_DIMENSION) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    private fun safeKey(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_")

    override fun getType(uri: Uri): String = "image/png"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        val pairCacheLock = Any()
    }
}
