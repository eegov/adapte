package com.v2ray.ang.handler

import com.v2ray.ang.util.CountryFlag

/** Texts of the service notification, resolved in the service locale. */
internal data class NotificationTexts(
    val appName: String,
    val starting: String,
    val connected: String,
    val searching: String,
    val unresponsive: (String) -> String,
    val switched: (String) -> String,
)

internal data class NotificationLines(val title: String, val text: String)

/**
 * What the service notification says, kept free of Android types so each state is testable.
 *
 * @property profile Name of the running server as the user sees it, flag emoji included.
 * @property speed Speed through the VPN, null while the speed display is off or has no sample yet.
 * @property switchedFrom Name of the server an automatic switch replaced.
 * @property switchedUntil `SystemClock.elapsedRealtime()` until which [switchedFrom] is shown.
 */
internal data class NotificationStatus(
    val searching: Boolean = false,
    val speed: String? = null,
    val idle: Boolean = false,
    val profile: String? = null,
    val connected: Boolean = false,
    val switchedFrom: String? = null,
    val switchedUntil: Long = 0L,
    val exitCountry: String? = null,
) {
    /** The server name for the title: no flag, because the flag is drawn as a picture. */
    val displayName: String?
        get() = profile?.let(CountryFlag::withoutFlag)?.takeIf { it.isNotEmpty() } ?: profile

    val flagCode: String?
        get() = profile?.let(CountryFlag::countryCode) ?: ExitCountryStore.normalizeCountryCode(exitCountry)

    fun lines(now: Long, texts: NotificationTexts): NotificationLines {
        val name = displayName ?: texts.appName
        return when {
            searching -> NotificationLines(texts.unresponsive(name), texts.searching)
            !connected -> NotificationLines(name, texts.starting)
            switchedFrom != null && now < switchedUntil ->
                NotificationLines(name, texts.switched(CountryFlag.withoutFlag(switchedFrom).ifEmpty { switchedFrom }))
            else -> NotificationLines(name, speed ?: texts.connected)
        }
    }

    fun isSpeedHidden(now: Long): Boolean = searching || (switchedFrom != null && now < switchedUntil)

    fun clearExpiredSwitch(now: Long): NotificationStatus =
        if (switchedFrom != null && now >= switchedUntil) copy(switchedFrom = null, switchedUntil = 0L) else this

    fun onProfileChange() = if (idle) this else withoutSpeed()

    fun withoutSpeed() = copy(speed = null, idle = false)
}

internal object NotificationClock {
    /**
     * Wall-clock time at which the VPN was switched on, for the notification chronometer.
     * Null when the start is unknown. It depends only on the start, never on the current server.
     */
    fun startWallTime(startedAt: Long, elapsedNow: Long, wallNow: Long): Long? =
        if (startedAt <= 0L || startedAt > elapsedNow) null else wallNow - (elapsedNow - startedAt)
}

/** First color in [colors] whose RGB channel spread is at least 60, or null when all are near gray. */
internal fun notificationAccent(colors: List<Int>): Int? = colors.firstOrNull { color ->
    val r = (color shr 16) and 0xFF
    val g = (color shr 8) and 0xFF
    val b = color and 0xFF
    maxOf(r, g, b) - minOf(r, g, b) >= 60
}
