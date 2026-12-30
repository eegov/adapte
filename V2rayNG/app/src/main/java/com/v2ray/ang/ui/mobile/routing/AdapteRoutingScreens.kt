package com.v2ray.ang.ui.mobile.routing

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig.TAG_BLOCKED
import com.v2ray.ang.AppConfig.TAG_DIRECT
import com.v2ray.ang.AppConfig.TAG_PROXY
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.RoutingType
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.mobile.AppPickerActivity
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteChoiceBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteInputBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteLazyPageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSearchableChoiceBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchRow
import com.v2ray.ang.ui.mobile.compose.AdapteValueRow
import com.v2ray.ang.ui.mobile.compose.AdapteVpnApplyBanner
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuItems
import com.v2ray.ang.ui.mobile.compose.ROW_GAP
import com.v2ray.ang.ui.mobile.compose.SheetChoice
import com.v2ray.ang.ui.mobile.compose.groupRowShape
import com.v2ray.ang.ui.mobile.resolveRoutingDomains
import com.v2ray.ang.vm.RoutingSettingsViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class AdapteRoutingMenuAction(@param:StringRes val labelRes: Int) {
    ImportClipboard(R.string.routing_settings_import_rulesets_from_clipboard),
    ImportQRCode(R.string.routing_settings_import_rulesets_from_qrcode),
    ExportClipboard(R.string.routing_settings_export_rulesets_to_clipboard),
}

private enum class AdapteRoutingPreset(val type: RoutingType, @param:StringRes val labelRes: Int) {
    RussiaWhitelist(RoutingType.WHITE_RUSSIA, R.string.routing_preset_russia_whitelist),
    Global(RoutingType.GLOBAL, R.string.routing_preset_global),
    ChinaWhitelist(RoutingType.WHITE, R.string.routing_preset_china_whitelist),
    ChinaBlacklist(RoutingType.BLACK, R.string.routing_preset_china_blacklist),
    IranWhitelist(RoutingType.WHITE_IRAN, R.string.routing_preset_iran_whitelist),
}

private enum class RoutingEditSheetId {
    Name,
    Outbound,
    CustomServer,
    Domain,
    Ip,
    Port,
    Network,
    Protocol,
    ProcessActions,
    ProcessManual,
    DeleteConfirm,
}

private const val OUTBOUND_CUSTOM_SENTINEL = "__adapte_custom_server__"

/** Maps built-in routing outbound tags to localized user-facing labels; null means a custom server name. */
@StringRes
internal fun routingOutboundLabelRes(outboundTag: String?): Int? = when (outboundTag?.trim()) {
    TAG_PROXY -> R.string.routing_outbound_proxy
    TAG_DIRECT -> R.string.routing_outbound_direct
    TAG_BLOCKED -> R.string.routing_outbound_block
    else -> null
}

/** Concise condition summary for a rule row, avoiding raw Kotlin list brackets. */
internal fun formatRuleConditionSummary(rule: RulesetItem): String? {
    val parts = buildList {
        rule.domain?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
        rule.ip?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
        rule.process?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
        rule.port?.takeIf { it.isNotBlank() }?.let { add(it.trim()) }
        rule.protocol?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
        rule.network?.trim()?.takeIf { it.isNotEmpty() && !it.equals("tcp,udp", ignoreCase = true) }
            ?.let { add(it.uppercase()) }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

@Composable
internal fun AdapteRoutingSettingScreen(
    viewModel: RoutingSettingsViewModel,
    showApplyBanner: Boolean,
    onBackClick: () -> Unit,
    onApplyRestart: () -> Unit,
    onAddRule: () -> Unit,
    onEditRule: (Int) -> Unit,
    onDomainStrategySelected: (String) -> Unit,
    onImportPredefined: (RoutingType) -> Unit,
    onImportClipboard: () -> Unit,
    onImportQRcode: () -> Unit,
    onExportClipboard: () -> Unit,
) {
    val rulesets by viewModel.rulesetsFlow.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val domainStrategy by viewModel.domainStrategy.collectAsStateWithLifecycle()
    var showMenu by remember { mutableStateOf(false) }
    var showPresetSheet by rememberSaveable { mutableStateOf(false) }
    var showStrategySheet by rememberSaveable { mutableStateOf(false) }

    val domainStrategies = stringArrayResource(R.array.routing_domain_strategy).toList()
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromId = from.key as? String ?: return@rememberReorderableLazyListState
        val toId = to.key as? String ?: return@rememberReorderableLazyListState
        viewModel.moveById(fromId, toId)
    }
    val moveUpLabel = stringResource(R.string.server_move_up)
    val moveDownLabel = stringResource(R.string.server_move_down)
    val totalRuleRows = rulesets.size + 1

    AdapteLazyPageScaffold(
        title = stringResource(R.string.routing_settings_title),
        onBackClick = onBackClick,
        listState = lazyListState,
        isLoading = isLoading,
        actions = {
            IconButton(onClick = onAddRule, enabled = !isLoading) {
                Icon(
                    painter = painterResource(R.drawable.ic_add_24dp),
                    contentDescription = stringResource(R.string.acc_add_rule),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Box {
                IconButton(onClick = { showMenu = true }, enabled = !isLoading) {
                    Icon(
                        painter = painterResource(R.drawable.ic_more_vert_24dp),
                        contentDescription = stringResource(R.string.acc_more),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    AppDropdownMenuItems(AdapteRoutingMenuAction.entries, { it.labelRes }) { action ->
                        showMenu = false
                        when (action) {
                            AdapteRoutingMenuAction.ImportClipboard -> onImportClipboard()
                            AdapteRoutingMenuAction.ImportQRCode -> onImportQRcode()
                            AdapteRoutingMenuAction.ExportClipboard -> onExportClipboard()
                        }
                    }
                }
            }
        },
        pinned = {
            AdapteVpnApplyBanner(
                visible = showApplyBanner,
                message = stringResource(R.string.routing_changed_banner),
                onApply = onApplyRestart,
            )
        },
    ) {
        item(key = "routing_rules_top_gap") {
            Spacer(modifier = Modifier.height(24.dp))
        }

        itemsIndexed(
            items = rulesets,
            key = { _, ruleset -> ruleset.id },
        ) { index, ruleset ->
            ReorderableItem(reorderableState, key = ruleset.id, enabled = !isLoading) { isDragging ->
                AdapteRoutingRuleRow(
                    ruleset = ruleset,
                    shape = groupRowShape(index, totalRuleRows),
                    enabled = !isLoading,
                    shadowElevation = if (isDragging) 4.dp else 0.dp,
                    dragHandleModifier = Modifier.draggableHandle(enabled = !isLoading),
                    modifier = Modifier.padding(bottom = ROW_GAP),
                    onEdit = { onEditRule(index) },
                    onEnabledChange = { checked -> viewModel.update(index, ruleset.copy(enabled = checked)) },
                    moveUpAction = if (index > 0) {
                        moveUpLabel to {
                            viewModel.moveById(ruleset.id, rulesets[index - 1].id)
                            true
                        }
                    } else null,
                    moveDownAction = if (index < rulesets.lastIndex) {
                        moveDownLabel to {
                            viewModel.moveById(ruleset.id, rulesets[index + 1].id)
                            true
                        }
                    } else null,
                )
            }
        }

        item(key = "routing_everything_else") {
            val scheme = MaterialTheme.colorScheme
            val shape = groupRowShape(rulesets.size, totalRuleRows)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape),
                shape = shape,
                color = scheme.surfaceContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.routing_everything_else),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = scheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.routing_outbound_proxy),
                        fontSize = 14.sp,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "routing_actions") {
            AdapteSettingGroup {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.routing_settings_add_rule),
                        enabled = !isLoading,
                        shape = shape,
                        onClick = onAddRule,
                    )
                }
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.routing_presets_title),
                        enabled = !isLoading,
                        shape = shape,
                        onClick = { showPresetSheet = true },
                    )
                }
                row { shape ->
                    AdapteValueRow(
                        title = stringResource(R.string.routing_settings_domain_strategy),
                        value = domainStrategy,
                        enabled = !isLoading,
                        shape = shape,
                        onClick = { showStrategySheet = true },
                    )
                }
            }
        }
    }

    if (showPresetSheet) {
        AdapteChoiceBottomSheet<RoutingType?>(
            title = stringResource(R.string.routing_presets_title),
            note = stringResource(R.string.routing_settings_import_rulesets_tip),
            options = AdapteRoutingPreset.entries.map { preset ->
                SheetChoice<RoutingType?>(value = preset.type, title = stringResource(preset.labelRes))
            },
            selectedValue = null,
            onSelect = { type ->
                showPresetSheet = false
                if (type != null) onImportPredefined(type)
            },
            onDismiss = { showPresetSheet = false },
        )
    }

    if (showStrategySheet) {
        AdapteChoiceBottomSheet(
            title = stringResource(R.string.routing_settings_domain_strategy),
            options = domainStrategies.map { strategy -> SheetChoice(value = strategy, title = strategy) },
            selectedValue = domainStrategy,
            onSelect = { selected ->
                showStrategySheet = false
                onDomainStrategySelected(selected)
            },
            onDismiss = { showStrategySheet = false },
        )
    }
}

@Composable
private fun AdapteRoutingRuleRow(
    ruleset: RulesetItem,
    shape: Shape,
    enabled: Boolean,
    shadowElevation: Dp,
    dragHandleModifier: Modifier,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    moveUpAction: Pair<String, () -> Boolean>? = null,
    moveDownAction: Pair<String, () -> Boolean>? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val outboundLabel = routingOutboundLabelRes(ruleset.outboundTag)?.let { stringResource(it) }
        ?: ruleset.outboundTag.orEmpty()
    val condition = remember(ruleset) { formatRuleConditionSummary(ruleset) }
    val subtitle = remember(outboundLabel, condition) {
        listOfNotNull(outboundLabel.takeIf { it.isNotBlank() }, condition).joinToString(" \u00B7 ")
    }
    val ruleName = ruleset.remarks.orEmpty()
    val ruleToggleDescription = stringResource(R.string.routing_settings_enable_rule)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = scheme.surfaceContainer,
        shadowElevation = shadowElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .then(dragHandleModifier)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_drag_handle_24dp),
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 64.dp)
                    .clickable(enabled = enabled, onClick = onEdit)
                    .semantics {
                        val actions = buildList {
                            moveUpAction?.let { (label, fn) -> add(CustomAccessibilityAction(label, fn)) }
                            moveDownAction?.let { (label, fn) -> add(CustomAccessibilityAction(label, fn)) }
                        }
                        if (actions.isNotEmpty()) customActions = actions
                    }
                    .padding(end = 10.dp, top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = ruleName,
                        fontSize = 16.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.Medium,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (ruleset.locked == true) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lock_24dp),
                            contentDescription = stringResource(R.string.acc_locked),
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                if (subtitle.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Switch(
                checked = ruleset.enabled == true,
                onCheckedChange = onEnabledChange,
                enabled = enabled,
                modifier = Modifier
                    .padding(end = 14.dp)
                    .semantics { contentDescription = "$ruleToggleDescription: $ruleName" },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = scheme.onPrimary,
                    checkedTrackColor = scheme.primary,
                    uncheckedThumbColor = scheme.onSurfaceVariant,
                    uncheckedTrackColor = scheme.surfaceContainerHighest,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }
    }
}

@Composable
internal fun AdapteRoutingEditScreen(
    position: Int,
    initial: RulesetItem?,
    outboundSuggestions: List<String>,
    canUseProcess: Boolean,
    onBackClick: () -> Unit,
    onSave: (RulesetItem) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val processSelectTitle = stringResource(R.string.routing_settings_process_select)
    val anyLabel = stringResource(R.string.routing_rule_any)
    val networkAnyLabel = stringResource(R.string.routing_network_any)
    val notSetLabel = stringResource(R.string.settings_not_set)
    val invalidFieldError = stringResource(R.string.acc_invalid_field_value)

    var remarks by rememberSaveable { mutableStateOf(initial?.remarks ?: "") }
    var locked by rememberSaveable { mutableStateOf(initial?.locked == true) }
    var domain by rememberSaveable { mutableStateOf(initial?.domain?.joinToString(",") ?: "") }
    var ip by rememberSaveable { mutableStateOf(initial?.ip?.joinToString(",") ?: "") }
    var processText by rememberSaveable { mutableStateOf(initial?.process?.joinToString(",") ?: "") }
    var protocol by rememberSaveable { mutableStateOf(initial?.protocol?.joinToString(",") ?: "") }
    var network by rememberSaveable { mutableStateOf(initial?.network ?: "") }
    var port by rememberSaveable { mutableStateOf(initial?.port ?: "") }
    var outboundTag by rememberSaveable { mutableStateOf(initial?.outboundTag ?: TAG_PROXY) }
    var activeSheetName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeSheet = activeSheetName?.let { name ->
        RoutingEditSheetId.entries.firstOrNull { it.name == name }
    }

    val processPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val selectedPackages = AppPickerActivity.getSelectedPackages(result.data)
            processText = selectedPackages.joinToString(",")
        }
    }

    fun buildRuleset(): RulesetItem {
        val rulesetItem = SettingsManager.getRoutingRuleset(position) ?: RulesetItem()
        rulesetItem.apply {
            this.remarks = remarks.trim()
            this.locked = locked
            this.domain = resolveRoutingDomains(domain, initial?.domain)
            this.ip = ip.nullIfBlank()
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
            this.process = processText.nullIfBlank()
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
            this.protocol = protocol.nullIfBlank()
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
            this.port = port.nullIfBlank()
            this.network = network.nullIfBlank()
            this.outboundTag = outboundTag.trim().ifEmpty { TAG_PROXY }
        }
        return rulesetItem
    }

    fun saveIfValid() {
        if (remarks.isBlank()) {
            context.toastError(R.string.acc_invalid_field_value)
            activeSheetName = RoutingEditSheetId.Name.name
            return
        }
        onSave(buildRuleset())
    }

    val outboundDisplay = routingOutboundLabelRes(outboundTag)?.let { stringResource(it) }
        ?: outboundTag.ifBlank { stringResource(R.string.routing_outbound_proxy) }
    val networkDisplay = when (network.trim().lowercase()) {
        "tcp" -> "TCP"
        "udp" -> "UDP"
        else -> networkAnyLabel
    }

    AdaptePageScaffold(
        title = remarks.ifBlank { stringResource(R.string.routing_settings_add_rule) },
        note = stringResource(R.string.routing_settings_tips),
        onBackClick = onBackClick,
        actions = {
            IconButton(onClick = ::saveIfValid) {
                Icon(
                    painter = painterResource(R.drawable.ic_fab_check),
                    contentDescription = stringResource(R.string.acc_save),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
    ) {
        AdapteSettingGroup {
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.sub_setting_remarks),
                    value = remarks.ifBlank { notSetLabel },
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Name.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_direction),
                    value = outboundDisplay,
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Outbound.name },
                )
            }
        }

        AdapteSettingGroup {
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_domains),
                    value = domain.ifBlank { anyLabel },
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Domain.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_ips),
                    value = ip.ifBlank { anyLabel },
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Ip.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_ports),
                    value = port.ifBlank { anyLabel },
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Port.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_network),
                    value = networkDisplay,
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Network.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_protocols),
                    value = protocol.ifBlank { anyLabel },
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.Protocol.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.routing_rule_apps),
                    subtitle = if (canUseProcess) null else stringResource(R.string.routing_settings_process),
                    value = processText.ifBlank { anyLabel },
                    enabled = canUseProcess,
                    shape = shape,
                    onClick = { activeSheetName = RoutingEditSheetId.ProcessActions.name },
                )
            }
        }

        AdapteSettingGroup {
            row { shape ->
                AdapteSwitchRow(
                    title = stringResource(R.string.routing_rule_locked_short),
                    checked = locked,
                    onCheckedChange = { locked = it },
                    shape = shape,
                )
            }
            if (position >= 0) {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.routing_rule_delete),
                        danger = true,
                        shape = shape,
                        onClick = { activeSheetName = RoutingEditSheetId.DeleteConfirm.name },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = ::saveIfValid,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(vertical = 16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Text(
                text = stringResource(R.string.acc_save),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    when (activeSheet) {
        null -> Unit
        RoutingEditSheetId.Name -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_setting_remarks),
                initialValue = remarks,
                onConfirm = { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return@AdapteInputBottomSheet invalidFieldError
                    remarks = trimmed
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.Outbound -> {
            val normalizedOutbound = outboundTag.trim()
            val isBuiltin = normalizedOutbound == TAG_PROXY ||
                normalizedOutbound == TAG_DIRECT ||
                normalizedOutbound == TAG_BLOCKED
            val choices = buildList {
                add(SheetChoice(TAG_PROXY, stringResource(R.string.routing_outbound_proxy)))
                add(SheetChoice(TAG_DIRECT, stringResource(R.string.routing_outbound_direct)))
                add(SheetChoice(TAG_BLOCKED, stringResource(R.string.routing_outbound_block)))
                if (outboundSuggestions.isNotEmpty()) {
                    add(
                        SheetChoice(
                            value = OUTBOUND_CUSTOM_SENTINEL,
                            title = stringResource(R.string.routing_rule_custom_server),
                            subtitle = if (!isBuiltin) normalizedOutbound else null,
                        )
                    )
                }
            }
            AdapteChoiceBottomSheet(
                title = stringResource(R.string.routing_rule_direction),
                options = choices,
                selectedValue = if (isBuiltin) normalizedOutbound else OUTBOUND_CUSTOM_SENTINEL,
                onSelect = { selected ->
                    if (selected == OUTBOUND_CUSTOM_SENTINEL) {
                        activeSheetName = RoutingEditSheetId.CustomServer.name
                    } else {
                        outboundTag = selected
                        activeSheetName = null
                    }
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.CustomServer -> {
            val normalizedOutbound = outboundTag.trim()
            AdapteSearchableChoiceBottomSheet(
                title = stringResource(R.string.routing_rule_direction),
                options = outboundSuggestions,
                selectedValue = if (normalizedOutbound in outboundSuggestions) normalizedOutbound else "",
                emptyLabel = stringResource(R.string.routing_outbound_proxy),
                searchPlaceholder = stringResource(R.string.menu_item_search),
                emptySearchText = stringResource(R.string.server_nothing_found),
                onSelect = { chosen ->
                    outboundTag = chosen.ifBlank { TAG_PROXY }
                    activeSheetName = null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.Domain -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.routing_rule_domains),
                note = stringResource(R.string.routing_settings_comma_tip),
                initialValue = domain,
                singleLine = false,
                onConfirm = { raw ->
                    domain = raw.trim()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.Ip -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.routing_rule_ips),
                note = stringResource(R.string.routing_settings_comma_tip),
                initialValue = ip,
                singleLine = false,
                onConfirm = { raw ->
                    ip = raw.trim()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.Port -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.routing_rule_ports),
                note = stringResource(R.string.routing_settings_comma_tip),
                initialValue = port,
                onConfirm = { raw ->
                    port = raw.trim()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.Network -> {
            val selectedNet = network.trim().lowercase().ifEmpty { "tcp,udp" }
            AdapteChoiceBottomSheet(
                title = stringResource(R.string.routing_rule_network),
                options = listOf(
                    SheetChoice("tcp,udp", networkAnyLabel),
                    SheetChoice("tcp", "TCP"),
                    SheetChoice("udp", "UDP"),
                ),
                selectedValue = selectedNet,
                onSelect = { chosen ->
                    network = chosen
                    activeSheetName = null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.Protocol -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.routing_rule_protocols),
                placeholder = stringResource(R.string.routing_settings_protocol_tip),
                note = stringResource(R.string.routing_settings_comma_tip),
                initialValue = protocol,
                onConfirm = { raw ->
                    protocol = raw.trim()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.ProcessActions -> {
            AdapteActionBottomSheet(
                title = stringResource(R.string.routing_rule_apps),
                onDismiss = { activeSheetName = null },
            ) {
                row { shape ->
                    AdapteActionRow(
                        title = processSelectTitle,
                        shape = shape,
                        onClick = {
                            activeSheetName = null
                            val current = processText
                                .split(",")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .distinct()
                            processPickerLauncher.launch(
                                AppPickerActivity.createIntent(
                                    context = context,
                                    selectedPackages = current,
                                    title = processSelectTitle,
                                )
                            )
                        },
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.acc_edit),
                        shape = shape,
                        onClick = { activeSheetName = RoutingEditSheetId.ProcessManual.name },
                    )
                }
                if (processText.isNotBlank()) {
                    row { shape ->
                        AdapteActionRow(
                            title = stringResource(R.string.action_clear),
                            danger = true,
                            shape = shape,
                            onClick = {
                                processText = ""
                                activeSheetName = null
                            },
                        )
                    }
                }
            }
        }

        RoutingEditSheetId.ProcessManual -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.routing_rule_apps),
                note = stringResource(R.string.routing_settings_comma_tip),
                initialValue = processText,
                singleLine = false,
                onConfirm = { raw ->
                    processText = raw.trim()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        RoutingEditSheetId.DeleteConfirm -> {
            AdapteActionBottomSheet(
                title = stringResource(R.string.routing_rule_delete),
                note = stringResource(R.string.confirm_delete_routing_rule),
                confirmLabel = stringResource(R.string.acc_delete),
                onConfirm = {
                    activeSheetName = null
                    onDelete()
                },
                onDismiss = { activeSheetName = null },
            )
        }
    }
}
