package moe.chenxy.oppopods.artwork

import android.bluetooth.BluetoothAdapter
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import moe.chenxy.oppopods.bluetooth.EarphoneAddresses
import moe.chenxy.oppopods.config.ConfigManager
import java.io.File

private const val SETTINGS_DETAIL_PATH = "settings-detail"

internal val settingsDetailArtworkUri: Uri = Uri.Builder()
    .scheme("content")
    .authority(PodImagePrefs.AUTHORITY)
    .appendPath(SETTINGS_DETAIL_PATH)
    .build()

class PodImageProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("Pod images are read-only")
        val context = context ?: return null
        val prefs = context.getSharedPreferences(ConfigManager.PREFS_NAME, Context.MODE_PRIVATE)
        val segments = uri.pathSegments
        if (segments.firstOrNull() == SETTINGS_DETAIL_PATH) {
            if (callingPackage != "com.android.settings" || segments.size != 2) return null
            val address = segments[1].uppercase()
            if (!BluetoothAdapter.checkBluetoothAddress(address)) return null
            return openSettingsDetail(context, prefs, address)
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

    private fun openSettingsDetail(context: Context, prefs: SharedPreferences, address: String): ParcelFileDescriptor? {
        val addresses = EarphoneAddresses.decode(prefs.getStringSet(EarphoneAddresses.PREF_KEY, emptySet()).orEmpty())
        val directory = PodImagePrefs.imageDir(context).canonicalFile
        // The existing downloader stores the official detail image in the BOX slot.
        val candidates = PodImagePrefs.load(prefs)
            .filter { addresses.same(it.address, address) && it.boxImagePath != null }
            .sortedWith(compareByDescending<EarphonePref> { it.customBoxImage }
                .thenByDescending { it.address.equals(address, ignoreCase = true) }
                .thenByDescending { it.lastConnectedAt })
        for (entry in candidates) {
            val file = runCatching { entry.boxImagePath?.let { File(it).canonicalFile } }.getOrNull() ?: continue
            if (file.parentFile != directory || !file.isFile) continue
            runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()?.let { return it }
        }
        return null
    }

    override fun getType(uri: Uri): String = "image/*"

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
}
