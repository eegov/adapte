package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import com.v2ray.ang.ui.mobile.main.MainAction

/**
 * Pins the current server or gives it back to auto failover. It sits above the connection bar, so the
 * bar keeps its own tap and long press. Without selected groups a tap opens the auto tier screen.
 */
@Composable
internal fun AutoTierToggle(mode: AutoTierMode, onAction: (MainAction) -> Unit, modifier: Modifier = Modifier) {
    val pinned = mode == AutoTierMode.PINNED
    Surface(
        onClick = {
            onAction(
                if (mode == AutoTierMode.OFF) MainAction.ConfigureAutoTiers
                else MainAction.SetAutoTiersPaused(!pinned)
            )
        },
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = if (pinned) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painterResource(if (pinned) R.drawable.ic_lock_24dp else R.drawable.ic_refresh_24dp),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Column {
                Text(
                    stringResource(
                        when (mode) {
                            AutoTierMode.OFF -> R.string.auto_tier_mode_off
                            AutoTierMode.AUTO -> R.string.auto_tier_mode_auto
                            AutoTierMode.PINNED -> R.string.auto_tier_mode_pinned
                        }
                    ),
                    style = MaterialTheme.typography.labelLarge
                )
                if (pinned) {
                    Text(
                        stringResource(R.string.auto_tier_mode_pinned_hint),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
