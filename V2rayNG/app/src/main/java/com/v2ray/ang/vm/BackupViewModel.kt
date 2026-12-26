package com.v2ray.ang.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.WebDavApproval
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.WebDavManager
import com.v2ray.ang.handler.WebDavManager.Access
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.ZipUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

class BackupViewModel(application: Application) : BaseViewModel(application) {

    private val _webDavConfig = MutableStateFlow(MmkvManager.decodeWebDavConfig())
    val webDavConfig: StateFlow<WebDavConfig?> = _webDavConfig.asStateFlow()

    sealed interface BackupViewModelEvent : ViewModelEvent {
        data class ShareFile(val filePath: String) : BackupViewModelEvent
        object RestoreSuccess : BackupViewModelEvent
    }

    private val approval by lazy { WebDavApproval(app.noBackupFilesDir) }
    private val _confirmHttp = MutableStateFlow(false)
    val confirmHttp = _confirmHttp.asStateFlow()
    private var pendingWebDav: (() -> Unit)? = null

    fun answerHttpWarning(accepted: Boolean) {
        val pending = pendingWebDav
        pendingWebDav = null
        _confirmHttp.value = false
        if (accepted) pending?.invoke()
    }

    private fun addressError(access: Access): Int? = when (access) {
        Access.INVALID -> R.string.adapte_dav_invalid
        Access.HTTPS_REQUIRED -> R.string.adapte_dav_https
        else -> null
    }

    fun saveWebDavConfig(config: WebDavConfig, onResult: (Int?) -> Unit) {
        // An empty address turns WebDAV off.
        if (config.baseUrl.isNotEmpty()) {
            addressError(WebDavManager.access(config))?.let { return onResult(it) }
        }
        if (isLoading.value) return onResult(R.string.adapte_dav_save_failed)
        launchLoading {
            try {
                val saved = withContext(Dispatchers.IO) {
                    if (config.baseUrl != _webDavConfig.value?.baseUrl) approval.clear()
                    MmkvManager.encodeWebDavConfig(config)
                }
                if (saved) {
                    _webDavConfig.value = config
                    onResult(null)
                    toastSuccess(R.string.toast_success)
                } else {
                    LogUtil.e(AppConfig.TAG, "WebDAV configuration write rejected")
                    onResult(R.string.adapte_dav_save_failed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to save WebDAV configuration", e)
                onResult(R.string.adapte_dav_save_failed)
            }
        }
    }

    fun cleanupProfileStorage() {
        if (isLoading.value) return
        launchLoading {
            try {
                val removed = withContext(Dispatchers.IO) {
                    MmkvManager.removeOrphanedServerProfiles()
                }
                if (removed == null) {
                    toastError(R.string.toast_profile_storage_cleanup_skipped)
                } else {
                    toastSuccess(getString(R.string.toast_profile_storage_cleanup, removed))
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to clean up profile storage", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun generateBackupFileName(appName: String): String {
        val dateFormatted = SimpleDateFormat(
            "yyyy-MM-dd-HH-mm-ss",
            Locale.getDefault()
        ).format(System.currentTimeMillis())
        return "${appName}_${dateFormatted}.zip"
    }

    fun shareBackup(cacheDir: File, appName: String) {
        launchFileOperation("share backup") {
            val archive = backupConfigurationToCache(cacheDir, appName, forShare = true) ?: return@launchFileOperation
            try {
                _viewModelEvent.send(BackupViewModelEvent.ShareFile(archive.absolutePath))
            } catch (e: CancellationException) {
                archive.delete()
                throw e
            }
        }
    }

    fun exportBackupToUri(cacheDir: File, appName: String, targetUri: Uri) {
        if (isLoading.value) return
        launchLoading {
            withContext(Dispatchers.IO) {
                var cacheFile: File? = null
                try {
                    cacheFile = backupConfigurationToCache(cacheDir, appName) ?: return@withContext
                    app.contentResolver.openOutputStream(targetUri)?.use { output ->
                        cacheFile.inputStream().use { input ->
                            input.copyTo(output)
                        }
                    } ?: throw IOException("Unable to open output stream for targetUri: $targetUri")

                    toastSuccess(R.string.toast_success)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to copy backup to Uri", e)
                    toastError(R.string.toast_failure)
                } finally {
                    cacheFile?.delete()
                }
            }
        }
    }

    fun restoreFromUri(cacheDir: File, uri: Uri) {
        if (isLoading.value) return
        launchLoading {
            withContext(Dispatchers.IO) {
                var tempFile: File? = null
                try {
                    tempFile = File(cacheDir.absolutePath, "${System.currentTimeMillis()}.zip")
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { fileOut ->
                            input.copyTo(fileOut)
                        }
                    } ?: throw IOException("Unable to open input stream for Uri: $uri")

                    val success = performRestore(cacheDir, tempFile)
                    if (success) {
                        toastSuccess(R.string.toast_success)
                        _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
                    } else {
                        toastError(R.string.toast_failure)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Error during file restore from Uri", e)
                    toastError(R.string.toast_failure)
                } finally {
                    tempFile?.delete()
                }
            }
        }
    }

    private fun withWebDav(action: (WebDavConfig) -> Unit) {
        val config = _webDavConfig.value?.takeIf { it.baseUrl.isNotEmpty() }
            ?: return toastError(R.string.title_webdav_config_setting_unknown)
        val access = WebDavManager.access(config)
        addressError(access)?.let { return toastError(it) }
        if (isLoading.value) return
        if (access == Access.ALLOWED) return action(config)
        fun proceed(remember: Boolean) {
            viewModelScope.launch {
                try {
                    val allowed = withContext(Dispatchers.IO) {
                        if (remember) approval.approve(config.baseUrl)
                        approval.matches(config.baseUrl)
                    }
                    if (config != _webDavConfig.value || isLoading.value) return@launch
                    if (allowed) {
                        action(config.copy(approvedHttpUrl = config.baseUrl))
                    } else {
                        pendingWebDav = { proceed(true) }
                        _confirmHttp.value = true
                    }
                } catch (_: IOException) {
                    toastError(R.string.toast_failure)
                }
            }
        }
        proceed(false)
    }

    fun backupViaWebDav(cacheDir: File, appName: String) = withWebDav { config ->
        launchFileOperation("upload WebDAV backup") {
            val archive = backupConfigurationToCache(cacheDir, appName) ?: return@launchFileOperation
            try {
                if (WebDavManager.create(config)?.uploadFile(archive, AppConfig.WEBDAV_BACKUP_FILE_NAME) == true) {
                    toastSuccess(R.string.toast_success)
                } else {
                    toastError(R.string.toast_failure)
                }
            } finally {
                archive.delete()
            }
        }
    }

    fun restoreViaWebDav(cacheDir: File) = withWebDav { config ->
        launchFileOperation("download WebDAV backup") {
            val target = File.createTempFile("download_", ".zip", cacheDir)
            try {
                val ok = WebDavManager.create(config)?.downloadFile(AppConfig.WEBDAV_BACKUP_FILE_NAME, target) == true
                if (ok && performRestore(cacheDir, target)) {
                    toastSuccess(R.string.toast_success)
                    _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
                } else {
                    toastError(R.string.toast_failure)
                }
            } finally {
                target.delete()
            }
        }
    }

    private fun launchFileOperation(operation: String, block: suspend () -> Unit) {
        if (isLoading.value) return
        launchLoading {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to $operation", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun backupConfigurationToCache(cacheDir: File, appName: String, forShare: Boolean = false): File? {
        val snapshot = File(cacheDir, "backup_${System.nanoTime()}")
        try {
            if (MMKV.backupAllToDirectory(snapshot.absolutePath) > 0) {
                val archive = if (forShare) {
                    File(cacheDir, generateBackupFileName(appName))
                } else {
                    File.createTempFile(appName, ".zip", cacheDir)
                }
                if (ZipUtil.zipFromFolder(snapshot.absolutePath, archive.absolutePath)) return archive
                archive.delete()
            }
            toastError(R.string.toast_failure)
            return null
        } finally {
            snapshot.deleteRecursively()
        }
    }

    private suspend fun performRestore(cacheDir: File, zipFile: File): Boolean =
        withContext(Dispatchers.IO) {
            val backupDir = File(cacheDir, "restore_${System.nanoTime()}")
            try {
                if (!ZipUtil.unzipToFolder(zipFile, backupDir.absolutePath)) {
                    return@withContext false
                }

                if (MMKV.restoreAllFromDirectory(backupDir.absolutePath) <= 0) {
                    return@withContext false
                }

                val restored = MmkvManager.decodeWebDavConfig()
                if (restored?.baseUrl != _webDavConfig.value?.baseUrl) {
                    try {
                        approval.clear()
                    } catch (_: IOException) {
                        LogUtil.w(AppConfig.TAG, "Failed to clear WebDAV approval after restore")
                    }
                }
                _webDavConfig.value = restored
                SettingsChangeManager.makeSetupGroupTab()
                SettingsChangeManager.makeRestartService()
                true
            } finally {
                backupDir.deleteRecursively()
            }
        }
}
