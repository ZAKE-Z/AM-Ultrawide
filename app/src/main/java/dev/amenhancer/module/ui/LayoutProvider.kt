package dev.amenhancer.module.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import dev.amenhancer.module.ModuleConstants
import dev.amenhancer.module.hook.CarDpiHook

class LayoutProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "readLayout" || callingPackage != ModuleConstants.TARGET_PACKAGE) return null
        val prefs = context?.getSharedPreferences(CarDpiHook.REMOTE_PREFS_GROUP, Context.MODE_PRIVATE) ?: return null
        if (!prefs.contains(CarDpiHook.KEY_BROWSE)) return null
        val layout = CarDpiHook.readLayout(prefs)
        prefs.edit().putString("layout_read", layout.toString()).apply()
        return Bundle().apply {
            putInt(CarDpiHook.KEY_BROWSE, layout.browsePercent)
            putInt(CarDpiHook.KEY_SONG, layout.songPercent)
            putInt(CarDpiHook.KEY_GAP, layout.gapPercent)
            putInt(CarDpiHook.KEY_LEFT, layout.leftPercent)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
