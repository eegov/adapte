package com.v2ray.ang.handler

import androidx.annotation.Keep
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil

@Keep
internal data class AutoTierSettings(
    val intervalSeconds: Int = 30,
    val retrySeconds: Int = 5,
    val timeoutSeconds: Int = 5,
    val recoverySeconds: Int = 90,
    val downloadSeconds: Int = 300,
    val minKibPerSecond: Int = 16,
    val groupIds: List<String> = emptyList(),
    val paused: Boolean = false,
    private val ordered: Boolean = true,
    private val automaticSelection: Boolean = false
) {
    val enabled: Boolean get() = groupIds.isNotEmpty() && !paused

    enum class Field(val range: IntRange, val read: (AutoTierSettings) -> Int) {
        INTERVAL(5..3600, { it.intervalSeconds }),
        RETRY(1..60, { it.retrySeconds }),
        TIMEOUT(1..60, { it.timeoutSeconds }),
        RECOVERY(5..3600, { it.recoverySeconds }),
        DOWNLOAD(10..86400, { it.downloadSeconds }),
        SPEED(1..1024, { it.minKibPerSecond });

        fun parse(text: String): Int? = text.toIntOrNull()?.takeIf { it in range }
    }

    fun draft() = Field.entries.mapTo(ArrayList()) { it.read(this).toString() }

    private fun valid() = groupIds.distinct() == groupIds && groupIds.all { it.isNotBlank() } &&
        Field.entries.all { it.read(this) in it.range }

    private fun save(): Boolean {
        require(valid())
        return MmkvManager.encodeSettings(AppConfig.PREF_AUTO_TIER_SETTINGS, JsonUtil.toJson(this))
    }

    @Keep
    private data class Stored(
        val intervalSeconds: Int? = null,
        val retrySeconds: Int? = null,
        val timeoutSeconds: Int? = null,
        val recoverySeconds: Int? = null,
        val downloadSeconds: Int? = null,
        val minKibPerSecond: Int? = null,
        val groupIds: List<String?>? = null,
        val paused: Boolean? = null,
        val ordered: Boolean? = null,
        val automaticSelection: Boolean? = null
    )

    companion object {
        fun fromDraft(groupIds: List<String>, values: List<String>): AutoTierSettings? {
            if (values.size != Field.entries.size) return null
            fun value(field: Field) = field.parse(values[field.ordinal])
            return AutoTierSettings(
                intervalSeconds = value(Field.INTERVAL) ?: return null,
                retrySeconds = value(Field.RETRY) ?: return null,
                timeoutSeconds = value(Field.TIMEOUT) ?: return null,
                recoverySeconds = value(Field.RECOVERY) ?: return null,
                downloadSeconds = value(Field.DOWNLOAD) ?: return null,
                minKibPerSecond = value(Field.SPEED) ?: return null,
                groupIds = groupIds
            ).takeIf { it.valid() }
        }

        // The main screen owns the pause, the auto tier screen owns everything else, and both store one JSON.
        // Each writer keeps the other's part, so their read-modify-write steps must not interleave.
        private val writeLock = Any()

        fun saveDraft(draft: AutoTierSettings): AutoTierSettings = synchronized(writeLock) {
            draft.copy(paused = load().paused, automaticSelection = false).also {
                check(it.save()) { "Auto tier settings were not saved" }
            }
        }

        /** Without groups there is nothing to pause; this also keeps unreadable settings from being overwritten. */
        fun setPaused(paused: Boolean): AutoTierSettings = synchronized(writeLock) {
            val current = load()
            if (current.groupIds.isEmpty() || current.paused == paused) return current
            current.copy(paused = paused, automaticSelection = false).also {
                check(it.save()) { "Auto tier pause was not saved" }
            }
        }

        fun selectFirstSubscription(id: String): Unit = synchronized(writeLock) {
            if (MmkvManager.hasSetting(AppConfig.PREF_AUTO_TIER_GROUPS)) return
            if (MmkvManager.hasSetting(AppConfig.PREF_AUTO_TIER_SETTINGS)) {
                val current = load()
                if (!current.automaticSelection || !current.enabled) return
                val previous = current.groupIds.singleOrNull() ?: return
                val emptyDefault = previous == AppConfig.DEFAULT_SUBSCRIPTION_ID &&
                    MmkvManager.decodeSubscription(previous)?.url?.isBlank() == true
                if (!emptyDefault && previous in MmkvManager.decodeSubsList()) return
            }
            check(AutoTierSettings(groupIds = listOf(id), automaticSelection = true).save()) {
                "First subscription selection was not saved"
            }
        }

        fun load(): AutoTierSettings {
            val stored = MmkvManager.decodeSettingsString(AppConfig.PREF_AUTO_TIER_SETTINGS)
            return try {
                decode(stored, { MmkvManager.decodeSubsList() }) {
                    MmkvManager.decodeSettingsStringSet(AppConfig.PREF_AUTO_TIER_GROUPS).orEmpty().toSet()
                }
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: invalid settings", e)
                AutoTierSettings()
            }
        }

        internal fun decode(
            stored: String?,
            subscriptionOrder: () -> List<String>,
            legacyGroups: () -> Set<String>
        ): AutoTierSettings {
            fun migrate(ids: Collection<String>): List<String> {
                if (ids.isEmpty()) return emptyList()
                val available = subscriptionOrder().distinct().filter { it in ids }
                return available + (ids - available.toSet()).sorted()
            }
            val settings = if (stored == null) {
                AutoTierSettings(groupIds = migrate(legacyGroups()))
            } else {
                val raw = requireNotNull(JsonUtil.fromJson(stored, Stored::class.java))
                val defaults = AutoTierSettings()
                val groups = requireNotNull(raw.groupIds).map { requireNotNull(it) }
                AutoTierSettings(
                    intervalSeconds = raw.intervalSeconds ?: defaults.intervalSeconds,
                    retrySeconds = raw.retrySeconds ?: defaults.retrySeconds,
                    timeoutSeconds = raw.timeoutSeconds ?: defaults.timeoutSeconds,
                    recoverySeconds = raw.recoverySeconds ?: defaults.recoverySeconds,
                    downloadSeconds = raw.downloadSeconds ?: defaults.downloadSeconds,
                    minKibPerSecond = raw.minKibPerSecond ?: defaults.minKibPerSecond,
                    groupIds = if (raw.ordered == true) groups else migrate(groups),
                    paused = raw.paused ?: defaults.paused,
                    automaticSelection = raw.automaticSelection == true
                )
            }
            require(settings.valid())
            return settings
        }
    }
}
