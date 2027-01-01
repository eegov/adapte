package com.v2ray.ang.service

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.v2ray.ang.core.CoreServiceManager

/** A stopped daemon has no dynamic receiver. Only an explicit reply can allow a system route. */
class SubscriptionRouteProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != ROUTE) return null
        val port = CoreServiceManager.subscriptionPort() ?: return null
        return Bundle().apply { putInt(PORT, port) }
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    internal companion object {
        const val ROUTE = "subscriptionRoute"
        const val PORT = "port"
    }
}
