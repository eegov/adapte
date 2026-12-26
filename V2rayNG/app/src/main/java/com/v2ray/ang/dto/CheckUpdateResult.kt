package com.v2ray.ang.dto

enum class CheckUpdateStatus {
    UPDATE_AVAILABLE,
    UP_TO_DATE,
    NO_RELEASES,
    NO_STABLE_RELEASES,
    NO_COMPATIBLE_APK
}

data class CheckUpdateResult(
    val hasUpdate: Boolean,
    val latestVersion: String? = null,
    val releaseNotes: String? = null,
    val downloadUrl: String? = null,
    val error: String? = null,
    val isPreRelease: Boolean = false,
    val status: CheckUpdateStatus = if (hasUpdate) CheckUpdateStatus.UPDATE_AVAILABLE else CheckUpdateStatus.UP_TO_DATE
)