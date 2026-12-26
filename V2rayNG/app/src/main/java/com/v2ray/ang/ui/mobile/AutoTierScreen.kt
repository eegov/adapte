package com.v2ray.ang.ui.mobile

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.toast
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteInfoRow
import com.v2ray.ang.ui.mobile.compose.AdapteInputBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchRow
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchWithUpRow
import com.v2ray.ang.ui.mobile.compose.AdapteValueRow
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierAction
import com.v2ray.ang.ui.mobile.subscriptions.buildAutoTierGroupRows

private enum class AutoTierPage { Main, FineTuning }

@Composable
internal fun AutoTierScreen(
    subscriptions: List<SubscriptionCache>,
    settings: AutoTierSettings,
    onDismiss: () -> Unit,
    onAction: (AutoTierAction) -> Unit,
) {
    val context = LocalContext.current
    var pageName by rememberSaveable { mutableStateOf(AutoTierPage.Main.name) }
    val page = AutoTierPage.entries.firstOrNull { it.name == pageName } ?: AutoTierPage.Main
    var editingFieldName by rememberSaveable { mutableStateOf<String?>(null) }
    val editingField = editingFieldName?.let { name ->
        AutoTierSettings.Field.entries.firstOrNull { it.name == name }
    }

    val rows = remember(subscriptions, settings.groupIds) {
        buildAutoTierGroupRows(subscriptions, settings.groupIds)
    }
    val isEnabled = remember(rows) { rows.any { it.selected } }

    BackHandler {
        if (page == AutoTierPage.FineTuning) {
            pageName = AutoTierPage.Main.name
        } else {
            onDismiss()
        }
    }

    when (page) {
        AutoTierPage.Main -> {
            val moveDownLabel = stringResource(R.string.tier_down)

            AdaptePageScaffold(
                title = stringResource(R.string.auto_tier_mode_auto),
                note = stringResource(R.string.auto_screen_note),
                onBackClick = onDismiss,
            ) {
                AdapteSettingGroup {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.auto_enabled_title),
                            checked = isEnabled,
                            onCheckedChange = { enable -> onAction(AutoTierAction.SetEnabled(enable)) },
                            shape = shape,
                        )
                    }
                }

                if (isEnabled) {
                    if (rows.isNotEmpty()) {
                        AdapteSettingGroup(title = stringResource(R.string.auto_order_section)) {
                            rows.forEach { groupRow ->
                                row { shape ->
                                    val subtitle = when {
                                        !groupRow.eligible -> stringResource(R.string.auto_chain_not_supported)
                                        !groupRow.selected -> stringResource(R.string.auto_group_unused)
                                        groupRow.isPrimary -> stringResource(R.string.auto_group_primary)
                                        else -> stringResource(R.string.auto_group_backup)
                                    }
                                    val upLabel = stringResource(R.string.auto_move_up_desc, groupRow.name)
                                    AdapteSwitchWithUpRow(
                                        title = groupRow.name,
                                        subtitle = subtitle,
                                        checked = groupRow.selected,
                                        enabled = groupRow.eligible,
                                        shape = shape,
                                        upLabel = if (groupRow.canMoveUp) upLabel else null,
                                        onMoveUp = if (groupRow.canMoveUp) {
                                            { onAction(AutoTierAction.MoveGroup(groupRow.guid, -1)) }
                                        } else null,
                                        moveDownLabel = if (groupRow.canMoveDown) moveDownLabel else null,
                                        onMoveDown = if (groupRow.canMoveDown) {
                                            { onAction(AutoTierAction.MoveGroup(groupRow.guid, +1)) }
                                        } else null,
                                        onCheckedChange = { checked ->
                                            onAction(AutoTierAction.SetGroupSelected(groupRow.guid, checked))
                                        },
                                    )
                                }
                            }
                        }
                    }

                    AdapteSettingGroup(title = stringResource(R.string.auto_main_button_section)) {
                        row { shape ->
                            AdapteInfoRow(
                                title = stringResource(R.string.auto_tier_mode_auto),
                                subtitle = stringResource(R.string.player_hint_auto),
                                shape = shape,
                            )
                        }
                        row { shape ->
                            AdapteInfoRow(
                                title = stringResource(R.string.auto_tier_mode_pinned),
                                subtitle = stringResource(R.string.auto_button_pinned_sub),
                                shape = shape,
                            )
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.auto_fine_tuning_title),
                                subtitle = stringResource(R.string.auto_fine_tuning_sub),
                                shape = shape,
                                onClick = { pageName = AutoTierPage.FineTuning.name },
                            )
                        }
                    }
                }
            }
        }

        AutoTierPage.FineTuning -> {
            AdaptePageScaffold(
                title = stringResource(R.string.auto_fine_tuning_title),
                note = stringResource(R.string.auto_fine_tuning_note),
                onBackClick = { pageName = AutoTierPage.Main.name },
            ) {
                AdapteSettingGroup {
                    AutoTierSettings.Field.entries.forEach { field ->
                        row { shape ->
                            AdapteValueRow(
                                title = stringResource(field.labelRes()),
                                value = field.read(settings).toString(),
                                shape = shape,
                                onClick = { editingFieldName = field.name },
                            )
                        }
                    }
                }
                AdapteSettingGroup {
                    row { shape ->
                        AdapteActionRow(
                            title = stringResource(R.string.auto_fine_reset),
                            shape = shape,
                            onClick = {
                                onAction(AutoTierAction.ResetFields)
                                context.toast(R.string.auto_fine_reset_done)
                            },
                        )
                    }
                }
            }
        }
    }

    editingField?.let { field ->
        val rangeError = stringResource(R.string.auto_tier_range, field.range.first, field.range.last)
        AdapteInputBottomSheet(
            title = stringResource(field.labelRes()),
            initialValue = field.read(settings).toString(),
            keyboardType = KeyboardType.Number,
            onConfirm = { raw ->
                val parsed = field.parse(raw.trim()) ?: return@AdapteInputBottomSheet rangeError
                onAction(AutoTierAction.SetField(field, parsed))
                null
            },
            onDismiss = { editingFieldName = null },
        )
    }
}

@StringRes
private fun AutoTierSettings.Field.labelRes(): Int = when (this) {
    AutoTierSettings.Field.INTERVAL -> R.string.auto_fine_interval
    AutoTierSettings.Field.RETRY -> R.string.auto_fine_retry
    AutoTierSettings.Field.TIMEOUT -> R.string.auto_fine_timeout
    AutoTierSettings.Field.RECOVERY -> R.string.auto_fine_recovery
    AutoTierSettings.Field.DOWNLOAD -> R.string.auto_fine_download
    AutoTierSettings.Field.SPEED -> R.string.auto_fine_speed
}
