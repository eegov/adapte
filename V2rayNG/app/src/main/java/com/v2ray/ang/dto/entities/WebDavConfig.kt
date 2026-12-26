package com.v2ray.ang.dto.entities

import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class WebDavConfig(
    val baseUrl: String = "",
    val username: String? = null,
    val password: String? = null,
    val remoteBasePath: String = "/",
    val timeoutSeconds: Long = 30,
    @Transient val approvedHttpUrl: String? = null
)

internal class WebDavApproval(directory: File) {
    private val file = File(directory, "webdav-http-approval")

    private fun fingerprint(url: String) = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())

    fun matches(url: String): Boolean = file.isFile && file.readBytes().contentEquals(fingerprint(url))

    fun approve(url: String) = file.writeBytes(fingerprint(url))

    fun clear() {
        if (file.exists() && !file.delete()) throw IOException("Cannot clear WebDAV approval")
    }
}
