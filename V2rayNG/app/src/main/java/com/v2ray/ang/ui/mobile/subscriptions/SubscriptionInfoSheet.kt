package com.v2ray.ang.ui.mobile.subscriptions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteInfoRow
import com.v2ray.ang.util.Utils
import java.util.Locale

@Composable
internal fun rememberSubscriptionFormatStrings(): SubscriptionFormatStrings {
    val resources = LocalResources.current
    val trafficOfFmt = stringResource(R.string.sub_info_traffic_of)
    val trafficUnlimitedFmt = stringResource(R.string.sub_info_traffic_unlimited)
    val expiryUntilFmt = stringResource(R.string.sub_info_expiry_until)
    val expiryExpired = stringResource(R.string.sub_info_expired)
    val manualSub = stringResource(R.string.sub_manual_subtitle)
    val disabledSub = stringResource(R.string.sub_update_disabled_subtitle)
    val updatedTodayFmt = stringResource(R.string.sub_updated_today_at)
    val updatedYesterdayFmt = stringResource(R.string.sub_updated_yesterday_at)
    val updatedAllTodayFmt = stringResource(R.string.sub_updated_all_today_at)
    val updatedAllYesterdayFmt = stringResource(R.string.sub_updated_all_yesterday_at)
    val updatedAllOnFmt = stringResource(R.string.sub_updated_all_on)

    return remember(
        resources,
        trafficOfFmt,
        trafficUnlimitedFmt,
        expiryUntilFmt,
        expiryExpired,
        manualSub,
        disabledSub,
        updatedTodayFmt,
        updatedYesterdayFmt,
        updatedAllTodayFmt,
        updatedAllYesterdayFmt,
        updatedAllOnFmt,
    ) {
        SubscriptionFormatStrings(
            trafficOf = { used, total -> String.format(trafficOfFmt, used, total) },
            trafficUnlimited = { used -> String.format(trafficUnlimitedFmt, used) },
            expiryUntil = { date -> String.format(expiryUntilFmt, date) },
            expiryDaysLeft = { days -> resources.getQuantityString(R.plurals.sub_info_days_left, days, days) },
            expiryExpired = expiryExpired,
            manualGroupSubtitle = manualSub,
            updateDisabledSubtitle = disabledSub,
            updatedTodayAt = { time -> String.format(updatedTodayFmt, time) },
            updatedYesterdayAt = { time -> String.format(updatedYesterdayFmt, time) },
            updatedAllTodayAt = { time -> String.format(updatedAllTodayFmt, time) },
            updatedAllYesterdayAt = { time -> String.format(updatedAllYesterdayFmt, time) },
            updatedAllOn = { dateTime -> String.format(updatedAllOnFmt, dateTime) },
        )
    }
}

@Composable
internal fun currentUiLocale(): Locale {
    val config = LocalConfiguration.current
    return remember(config) {
        config.locales[0] ?: Locale.getDefault()
    }
}

/**
 * Compact subscription strip placed above the sort bar inside the server list scroll.
 * Shows traffic, expiry, a thin 3 dp progress bar, and quick Info + Refresh icon actions.
 * Provider announcement text stays inside [SubscriptionInfoSheet] rather than cluttering the list.
 */
@Composable
internal fun SubscriptionCompactStrip(
    info: FormattedSubscriptionInfo,
    onOpenInfo: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    hasUnreadAnnouncement: Boolean = info.announcement != null,
    refreshEnabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val summaryLeft = info.trafficText ?: if (info.expiryText == null) stringResource(R.string.sub_from_provider) else null

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = scheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (summaryLeft != null) {
                        Text(
                            text = summaryLeft,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                    if (summaryLeft != null && info.expiryText != null) {
                        Text(
                            text = "\u00B7",
                            fontSize = 13.sp,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    if (info.expiryText != null) {
                        Text(
                            text = info.expiryText,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = if (info.expirySoon) scheme.error else scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenInfo,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_info_24dp),
                            contentDescription = stringResource(
                                if (hasUnreadAnnouncement) R.string.sub_new_announcement else R.string.sub_info_details
                            ),
                            tint = if (hasUnreadAnnouncement) scheme.primary else scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onRefresh,
                        enabled = refreshEnabled,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh_24dp),
                            contentDescription = stringResource(R.string.sub_refresh_now),
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (info.progress != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, end = 8.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(scheme.surfaceContainerHighest),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(info.progress)
                            .clip(RoundedCornerShape(2.dp))
                            .background(scheme.primary),
                    )
                }
            }
        }
    }
}

/**
 * Compact subscription card placed above servers in the server list.
 * Shows traffic, expiry, progress bar, and an unread announcement preview.
 */
@Composable
internal fun SubscriptionInfoCard(
    info: FormattedSubscriptionInfo,
    announcementRead: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showHeader = info.trafficText != null || info.expiryText != null
    val showAnnouncementPreview = info.announcement != null && (!announcementRead || !showHeader)
    val showFallbackLabel = !showHeader && !showAnnouncementPreview

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            if (showHeader) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (info.trafficText != null) {
                        Text(
                            text = info.trafficText,
                            fontSize = 15.sp,
                            letterSpacing = 0.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(end = if (info.expiryText != null) 12.dp else 0.dp),
                        )
                    }
                    if (info.expiryText != null) {
                        Text(
                            text = info.expiryText,
                            fontSize = 15.sp,
                            letterSpacing = 0.sp,
                            lineHeight = 20.sp,
                            color = if (info.expirySoon) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (info.progress != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(info.progress)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }

            if (showAnnouncementPreview) {
                Text(
                    text = info.announcement,
                    fontSize = 15.sp,
                    letterSpacing = 0.sp,
                    lineHeight = 21.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (showHeader || info.progress != null) 12.dp else 0.dp),
                )
            } else if (showFallbackLabel) {
                Text(
                    text = stringResource(R.string.sub_from_provider),
                    fontSize = 15.sp,
                    letterSpacing = 0.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * Bottom sheet displaying full provider announcement (plain text, no linkified URLs),
 * traffic, expiry, provider links, and optional shortcut to subscription settings.
 */
@Composable
internal fun SubscriptionInfoSheet(
    title: String,
    info: FormattedSubscriptionInfo,
    onDismiss: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val locale = currentUiLocale()

    AdapteActionBottomSheet(
        title = title,
        note = info.announcement,
        onDismiss = onDismiss,
    ) {
        if (info.trafficText != null) {
            row { shape ->
                AdapteInfoRow(
                    title = stringResource(R.string.sub_info_traffic_label),
                    subtitle = info.trafficText,
                    shape = shape,
                )
            }
        }
        if (info.expiryText != null) {
            row { shape ->
                AdapteInfoRow(
                    title = stringResource(R.string.sub_info_expiry_label),
                    subtitle = info.expiryText.capitalizeFirst(locale),
                    shape = shape,
                )
            }
        }
        if (info.supportUrl != null) {
            row { shape ->
                AdapteActionRow(
                    title = stringResource(R.string.sub_info_support),
                    shape = shape,
                    onClick = {
                        onDismiss()
                        Utils.openUri(context, info.supportUrl)
                    },
                )
            }
        }
        if (info.webPageUrl != null) {
            row { shape ->
                AdapteActionRow(
                    title = stringResource(R.string.sub_info_web_page),
                    shape = shape,
                    onClick = {
                        onDismiss()
                        Utils.openUri(context, info.webPageUrl)
                    },
                )
            }
        }
        if (onOpenSettings != null) {
            row { shape ->
                AdapteActionRow(
                    title = stringResource(R.string.sub_info_open_settings),
                    shape = shape,
                    onClick = {
                        onDismiss()
                        onOpenSettings()
                    },
                )
            }
        }
    }
}
