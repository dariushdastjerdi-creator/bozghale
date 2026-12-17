package com.dastjerdi.phoneassistant.data

import android.content.Context
import android.net.Uri

/** Stores only the SAF tree URI explicitly selected by the user. */
class WorkspaceAccess(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("workspace_access", Context.MODE_PRIVATE)

    fun treeUri(): Uri? = prefs.getString("tree_uri", null)?.let(Uri::parse)

    fun saveTreeUri(uri: Uri) {
        prefs.edit().putString("tree_uri", uri.toString()).apply()
    }

    fun clearTreeUri() {
        prefs.edit().remove("tree_uri").apply()
    }
}
