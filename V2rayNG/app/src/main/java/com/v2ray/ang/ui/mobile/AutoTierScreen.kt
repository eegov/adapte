package com.v2ray.ang.ui.mobile

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.service.AutoTierPolicy
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.CollapsiblePreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.FormTextField
import com.v2ray.ang.ui.mobile.compose.reorderableDragHandle
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun AutoTierScreen(
    subscriptions: List<SubscriptionCache>,
    checked: ArrayList<String>,
    expanded: Boolean,
    values: ArrayList<String>,
    onCheckedChange: (ArrayList<String>) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    onValuesChange: (ArrayList<String>) -> Unit,
    onDismiss: () -> Unit,
    onSave: (AutoTierSettings) -> Unit
) {
    BackHandler(onBack = onDismiss)
    val available = subscriptions.associateBy { it.guid }
    val selected = checked.filter { id ->
        val sub = available[id]?.subscription ?: return@filter false
        AutoTierPolicy.isEligibleGroup(sub.prevProfile, sub.nextProfile)
    }
    val remaining = subscriptions.filter { it.guid !in selected }
    val settings = AutoTierSettings.fromDraft(selected, values)
    val list = rememberLazyListState()
    var adding by rememberSaveable { mutableStateOf(checked.size != selected.size) }
    val latest by rememberUpdatedState(selected)
    fun move(id: String, to: String): Boolean {
        val fromIndex = latest.indexOf(id)
        val toIndex = latest.indexOf(to)
        if (fromIndex < 0 || toIndex < 0) return false
        onCheckedChange(ArrayList(latest).apply { add(toIndex, removeAt(fromIndex)) })
        return true
    }
    val reorder = rememberReorderableLazyListState(list) { from, to ->
        if (from.key is String && to.key is String) move(from.key as String, to.key as String)
    }
    val columns = if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale >= 350) 2 else 1
    val up = stringResource(R.string.tier_up)
    val down = stringResource(R.string.tier_down)
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = { AppTopBar(title = stringResource(R.string.auto_tiers), onBackClick = onDismiss) },
        bottomBar = {
            Button(
                onClick = { settings?.let(onSave) },
                enabled = settings != null && (subscriptions.isNotEmpty() || checked.isEmpty()),
                modifier = Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()
            ) { Text(stringResource(R.string.acc_save)) }
        }
    ) { padding ->
        LazyColumn(
            state = list,
            modifier = Modifier.padding(padding).padding(horizontal = 16.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(stringResource(R.string.auto_tiers_hint), style = MaterialTheme.typography.bodyMedium,
                    color = if (selected.size == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(selected, key = { _, id -> id }) { index, id ->
                ReorderableItem(reorder, key = id) { dragging ->
                    val handle = reorderableDragHandle()
                    Surface(shadowElevation = if (dragging) 4.dp else 0.dp) {
                        Row(
                            Modifier.fillMaxWidth().toggleable(true, role = Role.Checkbox) {
                                onCheckedChange(ArrayList(selected - id))
                            }.semantics {
                                customActions = buildList {
                                    if (index > 0) add(CustomAccessibilityAction(up) { move(id, selected[index - 1]) })
                                    if (index < selected.lastIndex) add(CustomAccessibilityAction(down) { move(id, selected[index + 1]) })
                                }
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text((index + 1).toString(), Modifier.width(32.dp), color = MaterialTheme.colorScheme.primary)
                            Text(available.getValue(id).subscription.remarks, Modifier.weight(1f))
                            Checkbox(checked = true, onCheckedChange = null, modifier = Modifier.size(48.dp))
                            Box(Modifier.size(48.dp).then(handle), contentAlignment = Alignment.Center) {
                                Text("☰", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
            }
            if (remaining.isNotEmpty()) {
                item {
                    TextButton(onClick = { adding = !adding }) { Text(stringResource(R.string.acc_add_subscription)) }
                }
                if (adding || selected.isEmpty()) {
                    itemsIndexed(remaining, key = { _, sub -> sub.guid }) { _, sub ->
                        val allowed = AutoTierPolicy.isEligibleGroup(sub.subscription.prevProfile, sub.subscription.nextProfile)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(false, enabled = allowed, role = Role.Checkbox) {
                                onCheckedChange(ArrayList(selected + sub.guid))
                                adding = true
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(if (allowed) sub.subscription.remarks else sub.subscription.remarks + " · " +
                                stringResource(R.string.tier_chain), Modifier.weight(1f))
                            Checkbox(checked = false, enabled = allowed, onCheckedChange = null, modifier = Modifier.size(48.dp))
                        }
                    }
                }
            }
            item {
                CollapsiblePreferenceGroupHeader(
                    title = stringResource(R.string.title_advanced),
                    expanded = expanded, onExpandedChange = onExpandedChange
                )
                if (!expanded && settings == null && selected.size != 1) {
                    Text(stringResource(R.string.acc_invalid_field_value), color = MaterialTheme.colorScheme.error)
                }
            }
            if (expanded) {
                AutoTierSettings.Field.entries.chunked(columns).forEach { fields ->
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            fields.forEach { field ->
                                Box(Modifier.weight(1f)) {
                                    val index = field.ordinal
                                    val value = values[index]
                                    val invalid = field.parse(value) == null
                                    FormTextField(
                                        label = stringResource(field.labelRes()),
                                        value = value,
                                        onValueChange = { input ->
                                            val sanitized = input.replace("\n", "").replace("\r", "")
                                            onValuesChange(ArrayList(values).apply { set(index, sanitized) })
                                        },
                                        keyboardType = KeyboardType.Number,
                                        maxLines = 1,
                                        isError = invalid,
                                        supportingText = if (invalid) {
                                            stringResource(R.string.auto_tier_range, field.range.first, field.range.last)
                                        } else null
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    TextButton(onClick = { onValuesChange(AutoTierSettings().draft()) }) {
                        Text(stringResource(R.string.auto_tier_defaults))
                    }
                }
            }
        }
    }
}

@StringRes
private fun AutoTierSettings.Field.labelRes(): Int = when (this) {
    AutoTierSettings.Field.INTERVAL -> R.string.auto_tier_interval
    AutoTierSettings.Field.RETRY -> R.string.auto_tier_retry
    AutoTierSettings.Field.TIMEOUT -> R.string.auto_tier_timeout
    AutoTierSettings.Field.RECOVERY -> R.string.auto_tier_recovery
    AutoTierSettings.Field.DOWNLOAD -> R.string.auto_tier_download
    AutoTierSettings.Field.SPEED -> R.string.auto_tier_speed
}
