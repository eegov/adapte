package com.v2ray.ang.ui.mobile.subscriptions

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow

/**
 * Delivers the confirmed group list before dismissing the sheet so clearing UI state in [onDismiss]
 * can never wipe the payload passed to [onEnable].
 */
internal fun dispatchAutoIntroConfirm(
    groupIds: List<String>,
    onEnable: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val snapshot = groupIds.toList()
    if (snapshot.isNotEmpty()) {
        onEnable(snapshot)
    }
    onDismiss()
}

/**
 * Confirmation sheet shown when tapping "Enable Auto" on the main screen (prototype AIntro.dc.html).
 */
@Composable
internal fun AutoIntroSheet(
    proposedGroupIds: List<String>,
    proposedGroupNames: List<String>,
    onEnable: (List<String>) -> Unit,
    onChangeOrder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val join = stringResource(R.string.settings_auto_join)
    val note = stringResource(R.string.auto_intro_note, proposedGroupNames.joinToString(join))
    AdapteActionBottomSheet(
        title = stringResource(R.string.auto_intro_title),
        note = note,
        confirmLabel = stringResource(R.string.auto_intro_enable),
        onConfirm = { dispatchAutoIntroConfirm(proposedGroupIds, onEnable, onDismiss) },
        onDismiss = onDismiss,
    ) {
        row { shape ->
            AdapteActionRow(
                title = stringResource(R.string.auto_intro_change_order),
                shape = shape,
                onClick = {
                    onDismiss()
                    onChangeOrder()
                },
            )
        }
    }
}
