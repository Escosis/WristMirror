package io.github.escosis.hwtfaceswap.platform

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract

/** 优先系统文档选择器；不可用时退回普通的内容选择器。 */
object HwtPicker {
    private val systemPickers = setOf("com.android.documentsui", "com.google.android.documentsui")

    fun intent(context: Context, mimeTypes: Array<String>, preferSystemPicker: Boolean = true): Intent {
        val type = mimeTypes.firstOrNull()?.takeIf { it.isNotBlank() } ?: "*/*"
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(type)
        if (mimeTypes.size > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
        HwtLocation.lastDocument(context)?.let { intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        if (preferSystemPicker) {
            val picker = context.packageManager
                .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo }
                .firstOrNull { it.packageName in systemPickers }
            if (picker != null) intent.setClassName(picker.packageName, picker.name)
        }
        return intent
    }
}

/** 只记住文档 URI；路径内容与文件名不写入偏好。 */
internal object HwtLocation {
    private const val PREFS = "ui"
    private const val KEY = "hwt_last_document"

    fun lastDocument(context: Context): Uri? {
        val stored = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return null
        val uri = runCatching { Uri.parse(stored) }.getOrNull() ?: return null
        return uri.takeIf { it.scheme == "content" && it.authority != null }
    }

    fun remember(context: Context, uri: Uri) {
        if (uri.scheme != "content") return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, uri.toString()).apply()
    }
}
