package com.v2ray.ang.ui.mobile.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.enums.Language
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteChoiceBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteInputBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSearchField
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSubpageTransition
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchRow
import com.v2ray.ang.ui.mobile.compose.AdapteValueRow
import com.v2ray.ang.ui.mobile.compose.SheetChoice

/** External destinations launched from the settings root or Expert section. */
data class SettingsExternalActions(
    val onOpenSubscriptions: () -> Unit,
    val onOpenAuto: () -> Unit,
    val onOpenApps: () -> Unit,
    val onOpenRouting: () -> Unit,
    val onOpenAssets: () -> Unit,
    val onOpenDiagnostics: () -> Unit,
    val onOpenLogcat: () -> Unit,
    val onOpenBackup: () -> Unit,
    val onOpenCheckUpdate: () -> Unit,
    val onOpenAbout: () -> Unit,
    val onOpenSystemVpnSettings: () -> Unit,
    val onOpenModeHelp: () -> Unit,
)

private data class SettingsNavTarget(
    val page: SettingsPageId,
    val depth: Int,
    val search: String?,
)

private sealed interface ActiveSheet {
    data object Theme : ActiveSheet
    data object AppColor : ActiveSheet
    data object Language : ActiveSheet
    data object BypassLan : ActiveSheet
    data object Mode : ActiveSheet
    data object OutboundResolve : ActiveSheet
    data object FragmentPackets : ActiveSheet
    data object CoreLogLevel : ActiveSheet
    data object InterfaceAddress : ActiveSheet
    data object HevLogLevel : ActiveSheet
    data object LeastLoadMethod : ActiveSheet
    data object ProxyCredentials : ActiveSheet

    data class TextInput(
        val title: String,
        val initialValue: String,
        val note: String? = null,
        val keyboardType: KeyboardType = KeyboardType.Text,
        val singleLine: Boolean = true,
        val onConfirm: (String) -> String?,
    ) : ActiveSheet
}

@Composable
fun AdapteSettingsScreen(
    state: AdapteSettingsState,
    isLoading: Boolean,
    systemVpnSettingsAvailable: Boolean,
    external: SettingsExternalActions,
    onClose: () -> Unit,
    onApplyPendingChanges: () -> Unit = {},
    embedded: Boolean = false,
    bottomPadding: Dp = 0.dp,
) {
    var stackNames by rememberSaveable { mutableStateOf(listOf(SettingsPageId.Root.name)) }
    val currentPage = SettingsPageId.entries.firstOrNull { it.name == stackNames.lastOrNull() } ?: SettingsPageId.Root
    val pageStates = rememberSaveableStateHolder()
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeSheet by remember { mutableStateOf<ActiveSheet?>(null) }
    val currentOnApplyPendingChanges by rememberUpdatedState(onApplyPendingChanges)
    val currentOnClose by rememberUpdatedState(onClose)
    val focusManager = LocalFocusManager.current

    fun navigateTo(page: SettingsPageId) {
        if (stackNames.lastOrNull() == page.name) return
        if (searchActive) focusManager.clearFocus()
        searchActive = false
        searchQuery = ""
        stackNames = stackNames + page.name
    }

    fun navigateBack() {
        when {
            searchActive -> {
                searchActive = false
                searchQuery = ""
                currentOnApplyPendingChanges()
            }
            stackNames.size > 1 -> {
                val popped = stackNames.last()
                val remaining = stackNames.dropLast(1)
                stackNames = remaining
                pageStates.removeState(popped)
                if (remaining.size == 1) {
                    currentOnApplyPendingChanges()
                }
            }
            else -> currentOnClose()
        }
    }

    BackHandler(enabled = searchActive || stackNames.size > 1) {
        navigateBack()
    }

    val deps = state.deps
    val notSet = stringResource(R.string.settings_not_set)
    val noneLabel = stringResource(R.string.settings_none)
    val unlimitedLabel = stringResource(R.string.settings_unlimited)

    // Choice arrays resolved once per composition
    val themeEntries = stringArrayResource(R.array.ui_mode_night).toList()
    val themeValues = stringArrayResource(R.array.ui_mode_night_value).toList()
    val bypassLanEntries = stringArrayResource(R.array.settings_bypass_lan_entries).toList()
    val bypassLanValues = stringArrayResource(R.array.vpn_bypass_lan_value).toList()
    val modeEntries = stringArrayResource(R.array.settings_mode_entries).toList()
    val modeValues = stringArrayResource(R.array.mode_value).toList()
    val outboundResolveEntries = stringArrayResource(R.array.settings_outbound_resolve_entries).toList()
    val outboundResolveValues = stringArrayResource(R.array.outbound_domain_resolve_method_value).toList()
    val fragmentPacketsValues = stringArrayResource(R.array.fragment_packets).toList()
    val coreLogValues = stringArrayResource(R.array.core_loglevel).toList()
    val coreLogEntries = coreLogValues.map { coreLogLabel(it) }
    val interfaceAddrEntries = stringArrayResource(R.array.vpn_interface_address).toList()
    val interfaceAddrValues = stringArrayResource(R.array.vpn_interface_address_value).toList()
    val hevLogValues = stringArrayResource(R.array.hev_tunnel_loglevel).toList()
    val hevLogEntries = hevLogValues.map { hevLogLabel(it) }
    val leastLoadMethodValues = stringArrayResource(R.array.observatory_least_load_method).toList()

    val languageAutoLabel = stringResource(R.string.settings_language_system)
    val languageChoices = remember(languageAutoLabel) {
        Language.entries.map { lang ->
            SheetChoice(
                value = lang.code,
                title = if (lang == Language.AUTO) languageAutoLabel else lang.nativeName,
            )
        }
    }

    fun labelFor(entries: List<String>, values: List<String>, selected: String): String {
        val index = values.indexOf(selected)
        return entries.getOrNull(index) ?: entries.firstOrNull().orEmpty()
    }

    val colorFlagTitle = stringResource(R.string.settings_color_flag_title)
    val colorFlagSub = stringResource(R.string.settings_color_flag_sub)
    val colorWallpaperTitle = stringResource(R.string.settings_color_wallpaper_title)
    val colorWallpaperSub = stringResource(R.string.settings_color_wallpaper_sub)
    val colorWallpaperUnsupportedSub = stringResource(
        R.string.settings_color_wallpaper_unsupported,
        colorWallpaperSub,
        stringResource(R.string.summary_pref_dynamic_color),
    )

    val invalidDurationError = stringResource(R.string.toast_invalid_observatory_duration)
    val invalidSamplingError = stringResource(R.string.toast_invalid_observatory_sampling)

    fun openTextInput(
        title: String,
        initialValue: String,
        note: String? = null,
        keyboardType: KeyboardType = KeyboardType.Text,
        singleLine: Boolean = true,
        onConfirm: (String) -> String?,
    ) {
        activeSheet = ActiveSheet.TextInput(
            title = title,
            initialValue = initialValue,
            note = note,
            keyboardType = keyboardType,
            singleLine = singleLine,
            onConfirm = onConfirm,
        )
    }

    // Labels used by both pages and root search
    val connTitle = stringResource(R.string.settings_conn_title)
    val lookTitle = stringResource(R.string.settings_look_title)
    val checkTitle = stringResource(R.string.settings_check_title)
    val expertTitle = stringResource(R.string.settings_expert_title)
    val dnsTitle = stringResource(R.string.settings_dns_title)
    val proxyTitle = stringResource(R.string.settings_proxy_title)
    val fragTitle = stringResource(R.string.settings_frag_title)
    val coreTitle = stringResource(R.string.settings_core_title)
    val tunTitle = stringResource(R.string.settings_tun_title)
    val obsTitle = stringResource(R.string.settings_obs_title)
    val rootModeTitle = stringResource(R.string.settings_root_title)

    LaunchedEffect(currentPage) {
        if (currentPage == SettingsPageId.Core) {
            state.loadCoreVersion()
        }
    }

    val navTarget = SettingsNavTarget(currentPage, stackNames.size, searchQuery.takeIf { searchActive })
    AdapteSubpageTransition(
        targetState = navTarget,
        depth = { it.depth },
        contentKey = { it.page.name },
        label = "SettingsSubpageTransition",
    ) { target ->
        val page = target.page
        val pageTitle = settingsPageTitle(page)
        val pageNote = settingsPageNote(page, state.summaries.coreVersion)
        pageStates.SaveableStateProvider(page.name) {
            AdaptePageScaffold(
                title = pageTitle,
                note = pageNote.takeUnless { page == SettingsPageId.Root && !target.search.isNullOrBlank() },
                isLoading = isLoading,
                onBackClick = { navigateBack() },
                showBack = !embedded || page != SettingsPageId.Root,
                bottomPadding = bottomPadding,
                includeNavigationBarsInset = !embedded,
                actions = {
                    if (page == SettingsPageId.Root) {
                        IconButton(
                            onClick = {
                                searchActive = !searchActive
                                if (!searchActive) {
                                    searchQuery = ""
                                    currentOnApplyPendingChanges()
                                }
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_search_24dp),
                                contentDescription = stringResource(R.string.settings_search_label),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                },
                headerExtra = if (page == SettingsPageId.Root && target.search != null) {
                    {
                        AdapteSearchField(
                            query = target.search,
                            onQueryChange = { if (searchActive) searchQuery = it },
                            placeholder = stringResource(R.string.settings_search_placeholder),
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                } else null,
            ) {
            when (page) {
            SettingsPageId.Root -> {
                val subsSummary = formatRootSubscriptionsSummary(
                    names = state.summaries.subscriptionNames,
                    emptyText = stringResource(R.string.settings_subs_empty),
                )
                val autoJoin = stringResource(R.string.settings_auto_join)
                val autoEnabledFmt = stringResource(R.string.settings_auto_on)
                val autoPausedFmt = stringResource(R.string.settings_auto_paused)
                val autoSummary = formatRootAutoSummary(
                    groupNames = state.summaries.autoTierGroupNames,
                    paused = state.summaries.autoTierPaused,
                    enabledFormat = { String.format(autoEnabledFmt, it) },
                    pausedFormat = { String.format(autoPausedFmt, it) },
                    joinSeparator = autoJoin,
                    offText = stringResource(R.string.settings_auto_off),
                )
                val appsSummary = formatRootAppsSummary(
                    perAppEnabled = state.summaries.perAppProxyEnabled,
                    bypassApps = state.summaries.bypassAppsEnabled,
                    allText = stringResource(R.string.settings_apps_all),
                    selectedOnlyText = stringResource(R.string.settings_apps_selected),
                    exceptSelectedText = stringResource(R.string.settings_apps_except),
                )
                if (!target.search.isNullOrBlank()) {
                    SettingsSearchResults(
                        query = target.search,
                        state = state,
                        deps = deps,
                        systemVpnSettingsAvailable = systemVpnSettingsAvailable,
                        subsSummary = subsSummary,
                        autoSummary = autoSummary,
                        appsSummary = appsSummary,
                        invalidDurationError = invalidDurationError,
                        invalidSamplingError = invalidSamplingError,
                        external = external,
                        navigateTo = { navigateTo(it) },
                        onOpenSheet = { activeSheet = it },
                        onOpenTextInput = { title, initialValue, note, keyboardType, singleLine, onConfirm ->
                            openTextInput(title, initialValue, note, keyboardType, singleLine, onConfirm)
                        },
                        themeValue = labelFor(themeEntries, themeValues, state.uiModeNight),
                        colorValue = if (state.dynamicColor && state.dynamicColorSupported) colorWallpaperTitle else colorFlagTitle,
                        languageValue = languageChoices.firstOrNull { it.value == state.language }?.title ?: languageAutoLabel,
                        bypassLanValue = labelFor(bypassLanEntries, bypassLanValues, state.vpnBypassLan),
                        modeValue = labelFor(modeEntries, modeValues, state.mode),
                        outboundResolveValue = labelFor(outboundResolveEntries, outboundResolveValues, state.outboundResolveMethod),
                        coreLogValue = labelFor(coreLogEntries, coreLogValues, state.coreLogLevel),
                        interfaceAddrValue = labelFor(interfaceAddrEntries, interfaceAddrValues, state.vpnInterfaceAddress),
                        hevLogValue = labelFor(hevLogEntries, hevLogValues, state.hevTunLogLevel),
                        notSet = notSet,
                        noneLabel = noneLabel,
                        unlimitedLabel = unlimitedLabel,
                    )
                } else {

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.settings_root_subs),
                                subtitle = subsSummary,
                                shape = shape,
                                onClick = external.onOpenSubscriptions,
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.auto_tier_mode_auto),
                                subtitle = autoSummary,
                                shape = shape,
                                onClick = external.onOpenAuto,
                            )
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.settings_root_apps),
                                subtitle = appsSummary,
                                shape = shape,
                                onClick = external.onOpenApps,
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.routing_settings_title),
                                subtitle = stringResource(R.string.settings_root_routing_sub),
                                shape = shape,
                                onClick = external.onOpenRouting,
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = connTitle,
                                subtitle = stringResource(R.string.settings_root_conn_sub),
                                shape = shape,
                                onClick = { navigateTo(SettingsPageId.Connection) },
                            )
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = lookTitle,
                                subtitle = stringResource(R.string.settings_root_look_sub),
                                shape = shape,
                                onClick = { navigateTo(SettingsPageId.Appearance) },
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = checkTitle,
                                subtitle = stringResource(R.string.settings_root_check_sub),
                                shape = shape,
                                onClick = { navigateTo(SettingsPageId.ServerCheck) },
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = expertTitle,
                                subtitle = stringResource(R.string.settings_root_expert_sub),
                                shape = shape,
                                onClick = { navigateTo(SettingsPageId.Expert) },
                            )
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.diag_title),
                                subtitle = stringResource(R.string.settings_root_diag_sub),
                                shape = shape,
                                onClick = external.onOpenDiagnostics,
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.settings_root_backup),
                                shape = shape,
                                onClick = external.onOpenBackup,
                            )
                        }
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.title_about),
                                subtitle = stringResource(R.string.settings_root_about_sub),
                                shape = shape,
                                onClick = external.onOpenAbout,
                            )
                        }
                    }
                }
            }

            SettingsPageId.Connection -> {
                AdapteSettingGroup(title = stringResource(R.string.settings_conn_start_section)) {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_boot_title),
                            checked = state.isBooted,
                            onCheckedChange = state::updateIsBooted,
                            shape = shape,
                        )
                    }
                    if (systemVpnSettingsAvailable) {
                        row { shape ->
                            AdapteActionRow(
                                title = stringResource(R.string.settings_always_on_vpn_title),
                                subtitle = stringResource(R.string.settings_always_on_vpn_sub),
                                shape = shape,
                                onClick = external.onOpenSystemVpnSettings,
                            )
                        }
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_conn_network_section)) {
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_bypass_lan_title),
                            subtitle = stringResource(R.string.settings_bypass_lan_sub),
                            value = labelFor(bypassLanEntries, bypassLanValues, state.vpnBypassLan),
                            enabled = deps.isVpn,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.BypassLan },
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_ipv6_title),
                            subtitle = stringResource(R.string.settings_ipv6_sub),
                            checked = state.ipv6Enabled,
                            onCheckedChange = state::updateIpv6Enabled,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_prefer_ipv6_title),
                            checked = state.preferIpv6,
                            onCheckedChange = state::updatePreferIpv6,
                            shape = shape,
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_conn_mode_section)) {
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_mode_title),
                            value = labelFor(modeEntries, modeValues, state.mode),
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.Mode },
                        )
                    }
                    row { shape ->
                        AdapteActionRow(
                            title = stringResource(R.string.settings_mode_help_title),
                            shape = shape,
                            onClick = external.onOpenModeHelp,
                        )
                    }
                }
            }

            SettingsPageId.Appearance -> {
                AdapteSettingGroup(title = stringResource(R.string.settings_look_colors_section)) {
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_theme_title),
                            value = labelFor(themeEntries, themeValues, state.uiModeNight),
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.Theme },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_color_title),
                            value = if (state.dynamicColor && state.dynamicColorSupported) {
                                colorWallpaperTitle
                            } else {
                                colorFlagTitle
                            },
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.AppColor },
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_look_list_section)) {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_two_columns_title),
                            subtitle = stringResource(R.string.settings_two_columns_sub),
                            checked = state.doubleColumnDisplay,
                            onCheckedChange = state::updateDoubleColumnDisplay,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_group_all_title),
                            subtitle = stringResource(R.string.settings_group_all_sub),
                            checked = state.groupAllDisplay,
                            onCheckedChange = state::updateGroupAllDisplay,
                            shape = shape,
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_look_other_section)) {
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.title_language),
                            value = languageChoices.firstOrNull { it.value == state.language }?.title
                                ?: languageAutoLabel,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.Language },
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_speed_title),
                            subtitle = stringResource(R.string.settings_speed_sub),
                            checked = state.speedEnabled,
                            onCheckedChange = state::updateSpeedEnabled,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_confirm_remove_title),
                            checked = state.confirmRemove,
                            onCheckedChange = state::updateConfirmRemove,
                            shape = shape,
                        )
                    }
                }
            }

            SettingsPageId.ServerCheck -> {
                val delayUrlTitle = stringResource(R.string.settings_delay_url_title)
                val concurrencyTitle = stringResource(R.string.settings_concurrency_title)
                val editTimeout = pingTimeoutEditor(state, ::openTextInput)
                val ipUrlTitle = stringResource(R.string.settings_ip_url_title)

                AdapteSettingGroup(title = stringResource(R.string.settings_check_after_section)) {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_auto_sort_title),
                            checked = state.autoSortAfterTest,
                            onCheckedChange = state::updateAutoSortAfterTest,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_auto_remove_title),
                            subtitle = stringResource(R.string.settings_auto_remove_sub),
                            checked = state.autoRemoveInvalidAfterTest,
                            onCheckedChange = state::updateAutoRemoveInvalidAfterTest,
                            shape = shape,
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_check_with_section)) {
                    row { shape ->
                        AdapteValueRow(
                            title = delayUrlTitle,
                            value = formatOptionalValue(state.delayTestUrl, notSet),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = delayUrlTitle,
                                    initialValue = state.delayTestUrl,
                                    keyboardType = KeyboardType.Uri,
                                ) { state.updateDelayTestUrl(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.title_pref_real_ping_timeout),
                            value = state.realPingTimeout,
                            shape = shape,
                            onClick = editTimeout,
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = concurrencyTitle,
                            value = formatOptionalValue(state.realPingConcurrency, notSet),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = concurrencyTitle,
                                    initialValue = state.realPingConcurrency,
                                    keyboardType = KeyboardType.Number,
                                ) { state.updateRealPingConcurrency(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = ipUrlTitle,
                            value = formatOptionalValue(state.ipApiUrl, notSet),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = ipUrlTitle,
                                    initialValue = state.ipApiUrl,
                                    keyboardType = KeyboardType.Uri,
                                ) { state.updateIpApiUrl(it.trim()); null }
                            },
                        )
                    }
                }
            }

            SettingsPageId.Expert -> {
                AdapteSettingGroup {
                    row { shape ->
                        AdapteNavRow(
                            title = dnsTitle,
                            subtitle = stringResource(R.string.settings_expert_dns_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.Dns) },
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = proxyTitle,
                            subtitle = stringResource(R.string.settings_expert_proxy_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.LocalProxy) },
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = fragTitle,
                            subtitle = stringResource(R.string.settings_expert_frag_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.Fragment) },
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = coreTitle,
                            subtitle = stringResource(R.string.settings_expert_core_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.Core) },
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = tunTitle,
                            subtitle = stringResource(R.string.settings_expert_tun_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.Tunnel) },
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = obsTitle,
                            subtitle = stringResource(R.string.settings_expert_obs_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.Observatory) },
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = stringResource(R.string.title_user_asset_setting),
                            subtitle = stringResource(R.string.settings_expert_assets_sub),
                            shape = shape,
                            onClick = external.onOpenAssets,
                        )
                    }
                    row { shape ->
                        AdapteNavRow(
                            title = rootModeTitle,
                            subtitle = stringResource(R.string.settings_expert_root_sub),
                            shape = shape,
                            onClick = { navigateTo(SettingsPageId.RootMode) },
                        )
                    }
                }
            }

            SettingsPageId.Dns -> {
                val remoteDnsTitle = stringResource(R.string.settings_dns_remote_title)
                val domesticDnsTitle = stringResource(R.string.settings_dns_direct_title)
                val vpnDnsTitle = stringResource(R.string.settings_dns_vpn_title)
                val hostsTitle = stringResource(R.string.settings_dns_hosts_title)
                val hostsSub = stringResource(R.string.settings_dns_hosts_sub)

                AdapteSettingGroup(title = stringResource(R.string.settings_dns_servers_section)) {
                    row { shape ->
                        AdapteValueRow(
                            title = remoteDnsTitle,
                            value = formatOptionalValue(state.remoteDns, notSet),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = remoteDnsTitle,
                                    initialValue = state.remoteDns,
                                ) { state.updateRemoteDns(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = domesticDnsTitle,
                            value = formatOptionalValue(state.domesticDns, notSet),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = domesticDnsTitle,
                                    initialValue = state.domesticDns,
                                ) { state.updateDomesticDns(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = vpnDnsTitle,
                            value = formatOptionalValue(state.vpnDns, notSet),
                            enabled = deps.vpnDnsEnabled,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = vpnDnsTitle,
                                    initialValue = state.vpnDns,
                                ) { state.updateVpnDns(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = hostsTitle,
                            subtitle = hostsSub,
                            value = formatOptionalValue(state.dnsHosts, noneLabel),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = hostsTitle,
                                    initialValue = state.dnsHosts,
                                    note = hostsSub,
                                ) { state.updateDnsHosts(it.trim()); null }
                            },
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_dns_behavior_section)) {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_local_dns_title),
                            subtitle = stringResource(R.string.settings_local_dns_sub),
                            checked = state.localDns,
                            enabled = deps.localDnsEnabled,
                            onCheckedChange = state::updateLocalDns,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_fake_dns_title),
                            subtitle = stringResource(R.string.settings_fake_dns_sub),
                            checked = state.fakeDns,
                            enabled = deps.fakeDnsEnabled,
                            onCheckedChange = state::updateFakeDns,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_dns_parallel_title),
                            checked = state.dnsParallelQuery,
                            onCheckedChange = state::updateDnsParallelQuery,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_dns_stale_title),
                            subtitle = stringResource(R.string.settings_dns_stale_sub),
                            checked = state.dnsServeStale,
                            onCheckedChange = state::updateDnsServeStale,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_dns_region_title),
                            checked = state.validateRegion,
                            onCheckedChange = state::updateValidateRegion,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_outbound_resolve_title),
                            value = labelFor(outboundResolveEntries, outboundResolveValues, state.outboundResolveMethod),
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.OutboundResolve },
                        )
                    }
                }
            }

            SettingsPageId.LocalProxy -> {
                val portTitle = stringResource(R.string.settings_proxy_port_title)

                AdapteSettingGroup {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_proxy_enabled_title),
                            subtitle = proxyRequirement(deps),
                            checked = deps.effectiveLocalProxy,
                            enabled = !deps.localProxyForced,
                            onCheckedChange = state::updateEnableLocalProxy,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = portTitle,
                            value = formatOptionalValue(state.socksPort, notSet),
                            enabled = deps.socksPortEnabled,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = portTitle,
                                    initialValue = state.socksPort,
                                    keyboardType = KeyboardType.Number,
                                ) { state.updateSocksPort(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_proxy_dynamic_port_title),
                            checked = state.dynamicSocksPort,
                            enabled = deps.effectiveLocalProxy,
                            onCheckedChange = state::updateDynamicSocksPort,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteActionRow(
                            title = stringResource(R.string.adapte_proxy_credentials),
                            subtitle = if (deps.authenticated) null else stringResource(R.string.adapte_proxy_anonymous),
                            enabled = deps.effectiveLocalProxy,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.ProxyCredentials },
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_proxy_udp_title),
                            subtitle = stringResource(R.string.settings_proxy_udp_sub),
                            checked = state.socksEnableUdp,
                            enabled = deps.effectiveLocalProxy,
                            onCheckedChange = state::updateSocksEnableUdp,
                            shape = shape,
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_proxy_access_section)) {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_proxy_share_title),
                            subtitle = stringResource(R.string.settings_proxy_share_sub),
                            checked = state.proxySharing,
                            enabled = deps.effectiveLocalProxy,
                            onCheckedChange = state::updateProxySharing,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_proxy_http_title),
                            subtitle = proxyHttpSummary(deps),
                            checked = state.appendHttpProxy && deps.httpProxyAvailable,
                            enabled = deps.httpProxyAvailable,
                            onCheckedChange = state::updateAppendHttpProxy,
                            shape = shape,
                        )
                    }
                }
            }

            SettingsPageId.Fragment -> {
                val lenTitle = stringResource(R.string.settings_frag_length_title)
                val intervalTitle = stringResource(R.string.settings_frag_interval_title)
                val maxSplitTitle = stringResource(R.string.settings_frag_max_title)

                AdapteSettingGroup {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_frag_enabled_title),
                            checked = state.fragment,
                            onCheckedChange = state::updateFragment,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_frag_packets_title),
                            value = state.fragmentPackets,
                            enabled = deps.fragmentChildrenEnabled,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.FragmentPackets },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = lenTitle,
                            value = formatOptionalValue(state.fragmentLength, notSet),
                            enabled = deps.fragmentChildrenEnabled,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = lenTitle,
                                    initialValue = state.fragmentLength,
                                ) { state.updateFragmentLength(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = intervalTitle,
                            value = formatOptionalValue(state.fragmentInterval, notSet),
                            enabled = deps.fragmentChildrenEnabled,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = intervalTitle,
                                    initialValue = state.fragmentInterval,
                                ) { state.updateFragmentInterval(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = maxSplitTitle,
                            value = formatOptionalValue(state.fragmentMaxSplit, unlimitedLabel),
                            enabled = deps.fragmentChildrenEnabled,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = maxSplitTitle,
                                    initialValue = state.fragmentMaxSplit,
                                ) { state.updateFragmentMaxSplit(it.trim()); null }
                            },
                        )
                    }
                }
            }

            SettingsPageId.Core -> {
                val hopTitle = stringResource(R.string.settings_core_hop_title)

                AdapteSettingGroup {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_core_sniff_title),
                            subtitle = stringResource(R.string.settings_core_sniff_sub),
                            checked = state.sniffingEnabled,
                            onCheckedChange = state::updateSniffingEnabled,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_core_route_only_title),
                            subtitle = stringResource(R.string.settings_core_route_only_sub),
                            checked = state.routeOnlyEnabled,
                            onCheckedChange = state::updateRouteOnlyEnabled,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_core_log_title),
                            value = labelFor(coreLogEntries, coreLogValues, state.coreLogLevel),
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.CoreLogLevel },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = hopTitle,
                            value = formatOptionalValue(state.hysteriaPortHoppingInterval, notSet),
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = hopTitle,
                                    initialValue = state.hysteriaPortHoppingInterval,
                                ) { state.updateHysteriaPortHoppingInterval(it.trim()); null }
                            },
                        )
                    }
                }
            }

            SettingsPageId.Tunnel -> {
                val mtuTitle = stringResource(R.string.settings_tun_mtu_title)
                val hevTimeoutTitle = stringResource(R.string.settings_tun_hev_timeout_title)

                AdapteSettingGroup {
                    row { shape ->
                        AdapteValueRow(
                            title = mtuTitle,
                            value = formatOptionalValue(state.vpnMtu, notSet),
                            enabled = deps.isVpn,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = mtuTitle,
                                    initialValue = state.vpnMtu,
                                    keyboardType = KeyboardType.Number,
                                ) { state.updateVpnMtu(it.trim()); null }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_tun_addr_title),
                            value = labelFor(interfaceAddrEntries, interfaceAddrValues, state.vpnInterfaceAddress),
                            enabled = deps.isVpn,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.InterfaceAddress },
                        )
                    }
                }
                AdapteSettingGroup(title = stringResource(R.string.settings_tun_hev_section)) {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_tun_hev_title),
                            subtitle = stringResource(R.string.settings_tun_hev_sub),
                            checked = state.useHevTun,
                            enabled = deps.isVpn,
                            onCheckedChange = state::updateUseHevTun,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_tun_hev_log_title),
                            value = labelFor(hevLogEntries, hevLogValues, state.hevTunLogLevel),
                            enabled = deps.hevTunEnabled,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.HevLogLevel },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = hevTimeoutTitle,
                            value = formatOptionalValue(state.hevTunRwTimeout, notSet),
                            enabled = deps.hevTunEnabled,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = hevTimeoutTitle,
                                    initialValue = state.hevTunRwTimeout,
                                ) { state.updateHevTunRwTimeout(it.trim()); null }
                            },
                        )
                    }
                }
            }

            SettingsPageId.Observatory -> {
                val intervalTitle = stringResource(R.string.settings_obs_interval_title)
                val samplingTitle = stringResource(R.string.settings_obs_sampling_title)
                val timeoutTitle = stringResource(R.string.settings_obs_timeout_title)

                AdapteSettingGroup(title = "leastPing") {
                    row { shape ->
                        AdapteValueRow(
                            title = intervalTitle,
                            value = state.observatoryLeastPingInterval,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = intervalTitle,
                                    initialValue = state.observatoryLeastPingInterval,
                                ) {
                                    if (state.updateObservatoryLeastPingInterval(it)) null else invalidDurationError
                                }
                            },
                        )
                    }
                }
                AdapteSettingGroup(title = "leastLoad") {
                    row { shape ->
                        AdapteValueRow(
                            title = intervalTitle,
                            value = state.observatoryLeastLoadInterval,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = intervalTitle,
                                    initialValue = state.observatoryLeastLoadInterval,
                                ) {
                                    if (state.updateObservatoryLeastLoadInterval(it)) null else invalidDurationError
                                }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = stringResource(R.string.settings_obs_method_title),
                            value = state.observatoryLeastLoadMethod,
                            shape = shape,
                            onClick = { activeSheet = ActiveSheet.LeastLoadMethod },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = samplingTitle,
                            value = state.observatoryLeastLoadSampling,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = samplingTitle,
                                    initialValue = state.observatoryLeastLoadSampling,
                                    keyboardType = KeyboardType.Number,
                                ) {
                                    if (state.updateObservatoryLeastLoadSampling(it)) null else invalidSamplingError
                                }
                            },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = timeoutTitle,
                            value = state.observatoryLeastLoadTimeout,
                            shape = shape,
                            onClick = {
                                openTextInput(
                                    title = timeoutTitle,
                                    initialValue = state.observatoryLeastLoadTimeout,
                                ) {
                                    if (state.updateObservatoryLeastLoadTimeout(it)) null else invalidDurationError
                                }
                            },
                        )
                    }
                }
            }

            SettingsPageId.RootMode -> {
                AdapteSettingGroup {
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_root_proxy_title),
                            subtitle = stringResource(R.string.settings_root_proxy_sub),
                            checked = state.enableRootMode,
                            onCheckedChange = state::updateEnableRootMode,
                            shape = shape,
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.settings_root_share_title),
                            subtitle = stringResource(R.string.settings_root_share_sub),
                            checked = state.lanSharing,
                            onCheckedChange = state::updateLanSharing,
                            shape = shape,
                        )
                    }
                }
            }
            }
            }
        }
    }

    // Active bottom sheets
    when (val sheet = activeSheet) {
        ActiveSheet.Theme -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_theme_title),
            options = themeEntries.zip(themeValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.uiModeNight,
            onSelect = {
                state.updateUiModeNight(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.AppColor -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_color_title),
            options = listOf(
                SheetChoice(
                    value = AppColorChoice.Flag,
                    title = colorFlagTitle,
                    subtitle = colorFlagSub,
                    enabled = true,
                ),
                SheetChoice(
                    value = AppColorChoice.Wallpaper,
                    title = colorWallpaperTitle,
                    subtitle = if (state.dynamicColorSupported) colorWallpaperSub else colorWallpaperUnsupportedSub,
                    enabled = state.dynamicColorSupported,
                ),
            ),
            selectedValue = AppColorChoice.fromDynamicColor(state.dynamicColor && state.dynamicColorSupported),
            onSelect = {
                state.updateAppColor(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.Language -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.title_language),
            options = languageChoices,
            selectedValue = state.language,
            onSelect = {
                activeSheet = null
                state.updateLanguage(it)
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.BypassLan -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_bypass_lan_title),
            note = stringResource(R.string.settings_bypass_lan_sub),
            options = bypassLanEntries.zip(bypassLanValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.vpnBypassLan,
            onSelect = {
                state.updateVpnBypassLan(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.Mode -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_mode_title),
            options = modeEntries.zip(modeValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.mode,
            onSelect = {
                state.updateMode(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.OutboundResolve -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_outbound_resolve_title),
            options = outboundResolveEntries.zip(outboundResolveValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.outboundResolveMethod,
            onSelect = {
                state.updateOutboundResolveMethod(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.FragmentPackets -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_frag_packets_title),
            options = fragmentPacketsValues.map { SheetChoice(it, it) },
            selectedValue = state.fragmentPackets,
            onSelect = {
                state.updateFragmentPackets(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.CoreLogLevel -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_core_log_title),
            options = coreLogEntries.zip(coreLogValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.coreLogLevel,
            onSelect = {
                state.updateCoreLogLevel(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.InterfaceAddress -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_tun_addr_title),
            options = interfaceAddrEntries.zip(interfaceAddrValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.vpnInterfaceAddress,
            onSelect = {
                state.updateVpnInterfaceAddress(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.HevLogLevel -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_tun_hev_log_title),
            options = hevLogEntries.zip(hevLogValues) { label, value -> SheetChoice(value, label) },
            selectedValue = state.hevTunLogLevel,
            onSelect = {
                state.updateHevTunLogLevel(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.LeastLoadMethod -> AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_obs_method_title),
            options = leastLoadMethodValues.map { SheetChoice(it, it) },
            selectedValue = state.observatoryLeastLoadMethod,
            onSelect = {
                state.updateObservatoryLeastLoadMethod(it)
                activeSheet = null
            },
            onDismiss = { activeSheet = null },
        )

        ActiveSheet.ProxyCredentials -> ProxyCredentialsDialog(state) { activeSheet = null }

        is ActiveSheet.TextInput -> AdapteInputBottomSheet(
            title = sheet.title,
            note = sheet.note,
            initialValue = sheet.initialValue,
            keyboardType = sheet.keyboardType,
            singleLine = sheet.singleLine,
            onConfirm = sheet.onConfirm,
            onDismiss = { activeSheet = null },
        )

        null -> Unit
    }
}

private val SETTINGS_PAGE_TITLE_RES: Map<SettingsPageId, Int> = mapOf(
    SettingsPageId.Root to R.string.title_settings,
    SettingsPageId.Connection to R.string.settings_conn_title,
    SettingsPageId.Appearance to R.string.settings_look_title,
    SettingsPageId.ServerCheck to R.string.settings_check_title,
    SettingsPageId.Expert to R.string.settings_expert_title,
    SettingsPageId.Dns to R.string.settings_dns_title,
    SettingsPageId.LocalProxy to R.string.settings_proxy_title,
    SettingsPageId.Fragment to R.string.settings_frag_title,
    SettingsPageId.Core to R.string.settings_core_title,
    SettingsPageId.Tunnel to R.string.settings_tun_title,
    SettingsPageId.Observatory to R.string.settings_obs_title,
    SettingsPageId.RootMode to R.string.settings_root_title,
)

@Composable
private fun settingsPageTitle(page: SettingsPageId): String =
    stringResource(SETTINGS_PAGE_TITLE_RES[page] ?: R.string.title_settings)

@Composable
private fun settingsPageNote(page: SettingsPageId, coreVersion: String): String? = when (page) {
    SettingsPageId.Expert -> stringResource(R.string.settings_expert_note)
    SettingsPageId.LocalProxy -> stringResource(R.string.settings_proxy_note)
    SettingsPageId.Fragment -> stringResource(R.string.settings_frag_note)
    SettingsPageId.Core -> coreVersion.takeIf { it.isNotBlank() }
        ?.let { stringResource(R.string.settings_core_version, it) }
    SettingsPageId.Observatory -> stringResource(R.string.settings_obs_note)
    else -> null
}

@Composable
private fun coreLogLabel(value: String): String = when (value) {
    "debug" -> stringResource(R.string.settings_log_debug)
    "info" -> stringResource(R.string.settings_log_info)
    "warning" -> stringResource(R.string.settings_log_warning)
    "error" -> stringResource(R.string.settings_log_error)
    "none" -> stringResource(R.string.settings_none)
    else -> value
}

@Composable
private fun hevLogLabel(value: String): String = when (value) {
    "error" -> stringResource(R.string.settings_log_error)
    "warn" -> stringResource(R.string.settings_log_warning)
    "info" -> stringResource(R.string.settings_log_info)
    "debug" -> stringResource(R.string.settings_log_debug)
    else -> value
}

private data class SearchableRow(
    val entry: SettingsSearchEntry,
    val render: @Composable (Shape) -> Unit,
)

@Composable
private fun SettingsSearchResults(
    query: String,
    state: AdapteSettingsState,
    deps: SettingsDependencies,
    systemVpnSettingsAvailable: Boolean,
    subsSummary: String,
    autoSummary: String,
    appsSummary: String,
    invalidDurationError: String,
    invalidSamplingError: String,
    external: SettingsExternalActions,
    navigateTo: (SettingsPageId) -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    onOpenTextInput: (String, String, String?, KeyboardType, Boolean, (String) -> String?) -> Unit,
    themeValue: String,
    colorValue: String,
    languageValue: String,
    bypassLanValue: String,
    modeValue: String,
    outboundResolveValue: String,
    coreLogValue: String,
    interfaceAddrValue: String,
    hevLogValue: String,
    notSet: String,
    noneLabel: String,
    unlimitedLabel: String,
) {
    val connTitle = stringResource(R.string.settings_conn_title)
    val lookTitle = stringResource(R.string.settings_look_title)
    val checkTitle = stringResource(R.string.settings_check_title)
    val expertTitle = stringResource(R.string.settings_expert_title)
    val dnsTitle = stringResource(R.string.settings_dns_title)
    val proxyTitle = stringResource(R.string.settings_proxy_title)
    val fragTitle = stringResource(R.string.settings_frag_title)
    val coreTitle = stringResource(R.string.settings_core_title)
    val tunTitle = stringResource(R.string.settings_tun_title)
    val obsTitle = stringResource(R.string.settings_obs_title)
    val rootModeTitle = stringResource(R.string.settings_root_title)

    val allRows = buildList {
        fun addNav(id: String, title: String, sub: String?, section: String, keywords: String, onClick: () -> Unit) {
            add(
                SearchableRow(
                    SettingsSearchEntry(id, title, sub, section, keywords),
                    render = { shape -> AdapteNavRow(title, shape, onClick, subtitle = section.ifEmpty { sub }) },
                )
            )
        }
        fun addSwitch(
            id: String,
            title: String,
            sub: String?,
            section: String,
            keywords: String,
            checked: Boolean,
            enabled: Boolean = true,
            onChange: (Boolean) -> Unit,
        ) {
            add(
                SearchableRow(
                    SettingsSearchEntry(id, title, sub, section, keywords),
                    render = { shape ->
                        AdapteSwitchRow(
                            title = title,
                            subtitle = section,
                            checked = checked,
                            enabled = enabled,
                            onCheckedChange = onChange,
                            shape = shape,
                        )
                    },
                )
            )
        }
        fun addValue(
            id: String,
            title: String,
            sub: String?,
            section: String,
            keywords: String,
            value: String,
            enabled: Boolean = true,
            onClick: () -> Unit,
        ) {
            add(
                SearchableRow(
                    SettingsSearchEntry(id, title, sub, section, keywords),
                    render = { shape ->
                        AdapteValueRow(
                            title = title,
                            subtitle = section,
                            value = value,
                            enabled = enabled,
                            shape = shape,
                            onClick = onClick,
                        )
                    },
                )
            )
        }
        fun addAction(
            id: String,
            title: String,
            sub: String?,
            section: String,
            keywords: String,
            onClick: () -> Unit,
        ) {
            add(
                SearchableRow(
                    SettingsSearchEntry(id, title, sub, section, keywords),
                    render = { shape -> AdapteActionRow(title, shape, onClick, subtitle = section) },
                )
            )
        }

        // Root entries
        addNav("root.subs", stringResource(R.string.settings_root_subs), subsSummary, "", "subscriptions groups", external.onOpenSubscriptions)
        addNav("root.auto", stringResource(R.string.auto_tier_mode_auto), autoSummary, "", "auto failover tier", external.onOpenAuto)
        addNav("root.apps", stringResource(R.string.settings_root_apps), appsSummary, "", "per app proxy bypass", external.onOpenApps)
        addNav("root.routing", stringResource(R.string.routing_settings_title), stringResource(R.string.settings_root_routing_sub), "", "routing rules", external.onOpenRouting)
        addNav("root.conn", connTitle, stringResource(R.string.settings_root_conn_sub), "", "connection", { navigateTo(SettingsPageId.Connection) })
        addNav("root.look", lookTitle, stringResource(R.string.settings_root_look_sub), "", "appearance theme color", { navigateTo(SettingsPageId.Appearance) })
        addNav("root.check", checkTitle, stringResource(R.string.settings_root_check_sub), "", "ping delay test", { navigateTo(SettingsPageId.ServerCheck) })
        addNav("root.expert", expertTitle, stringResource(R.string.settings_root_expert_sub), "", "advanced expert", { navigateTo(SettingsPageId.Expert) })
        addNav("root.diag", stringResource(R.string.diag_title), stringResource(R.string.settings_root_diag_sub), "", "diagnostics", external.onOpenDiagnostics)
        addNav("root.logs", stringResource(R.string.settings_root_logs), stringResource(R.string.title_logcat), "", "logcat logs", external.onOpenLogcat)
        addNav("root.backup", stringResource(R.string.settings_root_backup), null, "", "backup restore webdav", external.onOpenBackup)
        addNav("root.update", stringResource(R.string.update_check_for_update), null, "", "update release", external.onOpenCheckUpdate)
        addNav("root.about", stringResource(R.string.title_about), null, "", "about version license", external.onOpenAbout)

        // Expert links
        addNav("exp.dns", dnsTitle, stringResource(R.string.settings_expert_dns_sub), expertTitle, "dns fakedns", { navigateTo(SettingsPageId.Dns) })
        addNav("exp.proxy", proxyTitle, stringResource(R.string.settings_expert_proxy_sub), expertTitle, "socks http proxy", { navigateTo(SettingsPageId.LocalProxy) })
        addNav("exp.frag", fragTitle, stringResource(R.string.settings_expert_frag_sub), expertTitle, "fragment tlshello", { navigateTo(SettingsPageId.Fragment) })
        addNav("exp.core", coreTitle, stringResource(R.string.settings_expert_core_sub), expertTitle, "xray core", { navigateTo(SettingsPageId.Core) })
        addNav("exp.tun", tunTitle, stringResource(R.string.settings_expert_tun_sub), expertTitle, "tun mtu hev", { navigateTo(SettingsPageId.Tunnel) })
        addNav("exp.obs", obsTitle, stringResource(R.string.settings_expert_obs_sub), expertTitle, "observatory leastPing leastLoad", { navigateTo(SettingsPageId.Observatory) })
        addNav("exp.assets", stringResource(R.string.title_user_asset_setting), stringResource(R.string.settings_expert_assets_sub), expertTitle, "geoip geosite assets", external.onOpenAssets)
        addNav("exp.root", rootModeTitle, stringResource(R.string.settings_expert_root_sub), expertTitle, "root", { navigateTo(SettingsPageId.RootMode) })

        // Connection settings
        addSwitch("conn.boot", stringResource(R.string.settings_boot_title), null, connTitle, "boot autostart", state.isBooted, onChange = state::updateIsBooted)
        if (systemVpnSettingsAvailable) {
            addAction("conn.always", stringResource(R.string.settings_always_on_vpn_title), stringResource(R.string.settings_always_on_vpn_sub), connTitle, "always on vpn android", external.onOpenSystemVpnSettings)
        }
        addValue("conn.lan", stringResource(R.string.settings_bypass_lan_title), stringResource(R.string.settings_bypass_lan_sub), connTitle, "lan bypass local", bypassLanValue, deps.isVpn) { onOpenSheet(ActiveSheet.BypassLan) }
        addSwitch("conn.ip6", stringResource(R.string.settings_ipv6_title), stringResource(R.string.settings_ipv6_sub), connTitle, "ipv6", state.ipv6Enabled, onChange = state::updateIpv6Enabled)
        addSwitch("conn.pip6", stringResource(R.string.settings_prefer_ipv6_title), null, connTitle, "prefer ipv6", state.preferIpv6, onChange = state::updatePreferIpv6)
        addValue("conn.mode", stringResource(R.string.settings_mode_title), null, connTitle, "mode vpn proxy", modeValue) { onOpenSheet(ActiveSheet.Mode) }
        addAction("conn.help", stringResource(R.string.settings_mode_help_title), null, connTitle, "mode help wiki", external.onOpenModeHelp)

        // Appearance settings
        addValue("look.theme", stringResource(R.string.settings_theme_title), null, lookTitle, "theme dark light night", themeValue) { onOpenSheet(ActiveSheet.Theme) }
        addValue("look.color", stringResource(R.string.settings_color_title), null, lookTitle, "color dynamic flag material you wallpaper", colorValue) { onOpenSheet(ActiveSheet.AppColor) }
        addSwitch("look.cols", stringResource(R.string.settings_two_columns_title), stringResource(R.string.settings_two_columns_sub), lookTitle, "double column", state.doubleColumnDisplay, onChange = state::updateDoubleColumnDisplay)
        addSwitch("look.all", stringResource(R.string.settings_group_all_title), stringResource(R.string.settings_group_all_sub), lookTitle, "group all tab", state.groupAllDisplay, onChange = state::updateGroupAllDisplay)
        addValue("look.lang", stringResource(R.string.title_language), null, lookTitle, "language locale", languageValue) { onOpenSheet(ActiveSheet.Language) }
        addSwitch("look.speed", stringResource(R.string.settings_speed_title), stringResource(R.string.settings_speed_sub), lookTitle, "speed notification", state.speedEnabled, onChange = state::updateSpeedEnabled)
        addSwitch("look.confirm", stringResource(R.string.settings_confirm_remove_title), null, lookTitle, "confirm delete remove", state.confirmRemove, onChange = state::updateConfirmRemove)

        // Server check settings
        addSwitch("check.sort", stringResource(R.string.settings_auto_sort_title), null, checkTitle, "sort latency delay", state.autoSortAfterTest, onChange = state::updateAutoSortAfterTest)
        addSwitch("check.prune", stringResource(R.string.settings_auto_remove_title), stringResource(R.string.settings_auto_remove_sub), checkTitle, "delete remove invalid", state.autoRemoveInvalidAfterTest, onChange = state::updateAutoRemoveInvalidAfterTest)
        val delayUrlTitle = stringResource(R.string.settings_delay_url_title)
        addValue("check.durl", delayUrlTitle, null, checkTitle, "delay test url generate_204", formatOptionalValue(state.delayTestUrl, notSet)) {
            onOpenTextInput(delayUrlTitle, state.delayTestUrl, null, KeyboardType.Uri, true) { state.updateDelayTestUrl(it.trim()); null }
        }
        val concurrencyTitle = stringResource(R.string.settings_concurrency_title)
        addValue(
            "check.timeout", stringResource(R.string.title_pref_real_ping_timeout), null,
            checkTitle, "ping timeout seconds", state.realPingTimeout,
            onClick = pingTimeoutEditor(state, onOpenTextInput),
        )
        addValue("check.dpar", concurrencyTitle, null, checkTitle, "concurrency ping parallel", formatOptionalValue(state.realPingConcurrency, notSet)) {
            onOpenTextInput(concurrencyTitle, state.realPingConcurrency, null, KeyboardType.Number, true) { state.updateRealPingConcurrency(it.trim()); null }
        }
        val ipUrlTitle = stringResource(R.string.settings_ip_url_title)
        addValue("check.ipurl", ipUrlTitle, null, checkTitle, "ip api url geoip", formatOptionalValue(state.ipApiUrl, notSet)) {
            onOpenTextInput(ipUrlTitle, state.ipApiUrl, null, KeyboardType.Uri, true) { state.updateIpApiUrl(it.trim()); null }
        }

        // DNS settings
        val remoteDnsTitle = stringResource(R.string.settings_dns_remote_title)
        addValue("dns.remote", remoteDnsTitle, null, dnsTitle, "remote dns doh", formatOptionalValue(state.remoteDns, notSet)) {
            onOpenTextInput(remoteDnsTitle, state.remoteDns, null, KeyboardType.Text, true) { state.updateRemoteDns(it.trim()); null }
        }
        val domesticDnsTitle = stringResource(R.string.settings_dns_direct_title)
        addValue("dns.direct", domesticDnsTitle, null, dnsTitle, "domestic direct dns", formatOptionalValue(state.domesticDns, notSet)) {
            onOpenTextInput(domesticDnsTitle, state.domesticDns, null, KeyboardType.Text, true) { state.updateDomesticDns(it.trim()); null }
        }
        val vpnDnsTitle = stringResource(R.string.settings_dns_vpn_title)
        addValue("dns.vpn", vpnDnsTitle, null, dnsTitle, "vpn dns", formatOptionalValue(state.vpnDns, notSet), deps.vpnDnsEnabled) {
            onOpenTextInput(vpnDnsTitle, state.vpnDns, null, KeyboardType.Text, true) { state.updateVpnDns(it.trim()); null }
        }
        val hostsTitle = stringResource(R.string.settings_dns_hosts_title)
        val hostsSub = stringResource(R.string.settings_dns_hosts_sub)
        addValue("dns.hosts", hostsTitle, hostsSub, dnsTitle, "dns hosts domain", formatOptionalValue(state.dnsHosts, noneLabel)) {
            onOpenTextInput(hostsTitle, state.dnsHosts, hostsSub, KeyboardType.Text, true) { state.updateDnsHosts(it.trim()); null }
        }
        addSwitch("dns.local", stringResource(R.string.settings_local_dns_title), stringResource(R.string.settings_local_dns_sub), dnsTitle, "local dns", state.localDns, deps.localDnsEnabled, state::updateLocalDns)
        addSwitch("dns.fake", stringResource(R.string.settings_fake_dns_title), stringResource(R.string.settings_fake_dns_sub), dnsTitle, "fakedns", state.fakeDns, deps.fakeDnsEnabled, state::updateFakeDns)
        addSwitch("dns.parallel", stringResource(R.string.settings_dns_parallel_title), null, dnsTitle, "dns parallel query", state.dnsParallelQuery, onChange = state::updateDnsParallelQuery)
        addSwitch("dns.stale", stringResource(R.string.settings_dns_stale_title), stringResource(R.string.settings_dns_stale_sub), dnsTitle, "dns serve stale", state.dnsServeStale, onChange = state::updateDnsServeStale)
        addSwitch("dns.region", stringResource(R.string.settings_dns_region_title), null, dnsTitle, "dns validate region", state.validateRegion, onChange = state::updateValidateRegion)
        addValue("dns.resolve", stringResource(R.string.settings_outbound_resolve_title), null, dnsTitle, "outbound domain resolve", outboundResolveValue) { onOpenSheet(ActiveSheet.OutboundResolve) }

        // Local proxy settings
        addSwitch("proxy.on", stringResource(R.string.settings_proxy_enabled_title), proxyRequirement(deps), proxyTitle, "local proxy socks", deps.effectiveLocalProxy, !deps.localProxyForced, state::updateEnableLocalProxy)
        val portTitle = stringResource(R.string.settings_proxy_port_title)
        addValue("proxy.port", portTitle, null, proxyTitle, "socks port", formatOptionalValue(state.socksPort, notSet), deps.socksPortEnabled) {
            onOpenTextInput(portTitle, state.socksPort, null, KeyboardType.Number, true) { state.updateSocksPort(it.trim()); null }
        }
        addSwitch("proxy.dport", stringResource(R.string.settings_proxy_dynamic_port_title), null, proxyTitle, "dynamic socks port", state.dynamicSocksPort, deps.effectiveLocalProxy, state::updateDynamicSocksPort)
        addNav("proxy.credentials", stringResource(R.string.adapte_proxy_credentials), null, proxyTitle, "socks username login password") {
            navigateTo(SettingsPageId.LocalProxy)
        }
        addSwitch("proxy.udp", stringResource(R.string.settings_proxy_udp_title), stringResource(R.string.settings_proxy_udp_sub), proxyTitle, "socks5 udp", state.socksEnableUdp, deps.effectiveLocalProxy, state::updateSocksEnableUdp)
        addSwitch("proxy.share", stringResource(R.string.settings_proxy_share_title), stringResource(R.string.settings_proxy_share_sub), proxyTitle, "lan sharing proxy", state.proxySharing, deps.effectiveLocalProxy, state::updateProxySharing)
        addSwitch("proxy.http", stringResource(R.string.settings_proxy_http_title), proxyHttpSummary(deps), proxyTitle, "append http proxy", state.appendHttpProxy && deps.httpProxyAvailable, deps.httpProxyAvailable, state::updateAppendHttpProxy)

        // Fragment settings
        addSwitch("frag.on", stringResource(R.string.settings_frag_enabled_title), null, fragTitle, "fragment", state.fragment, onChange = state::updateFragment)
        addValue("frag.packets", stringResource(R.string.settings_frag_packets_title), null, fragTitle, "fragment packets tlshello", state.fragmentPackets, deps.fragmentChildrenEnabled) { onOpenSheet(ActiveSheet.FragmentPackets) }
        val fragLenTitle = stringResource(R.string.settings_frag_length_title)
        addValue("frag.len", fragLenTitle, null, fragTitle, "fragment length", formatOptionalValue(state.fragmentLength, notSet), deps.fragmentChildrenEnabled) {
            onOpenTextInput(fragLenTitle, state.fragmentLength, null, KeyboardType.Text, true) { state.updateFragmentLength(it.trim()); null }
        }
        val fragIntTitle = stringResource(R.string.settings_frag_interval_title)
        addValue("frag.int", fragIntTitle, null, fragTitle, "fragment interval", formatOptionalValue(state.fragmentInterval, notSet), deps.fragmentChildrenEnabled) {
            onOpenTextInput(fragIntTitle, state.fragmentInterval, null, KeyboardType.Text, true) { state.updateFragmentInterval(it.trim()); null }
        }
        val fragMaxTitle = stringResource(R.string.settings_frag_max_title)
        addValue("frag.max", fragMaxTitle, null, fragTitle, "fragment max split", formatOptionalValue(state.fragmentMaxSplit, unlimitedLabel), deps.fragmentChildrenEnabled) {
            onOpenTextInput(fragMaxTitle, state.fragmentMaxSplit, null, KeyboardType.Text, true) { state.updateFragmentMaxSplit(it.trim()); null }
        }

        // Core settings
        addSwitch("core.sniff", stringResource(R.string.settings_core_sniff_title), stringResource(R.string.settings_core_sniff_sub), coreTitle, "sniffing", state.sniffingEnabled, onChange = state::updateSniffingEnabled)
        addSwitch("core.routeOnly", stringResource(R.string.settings_core_route_only_title), stringResource(R.string.settings_core_route_only_sub), coreTitle, "routeOnly", state.routeOnlyEnabled, onChange = state::updateRouteOnlyEnabled)
        addValue("core.log", stringResource(R.string.settings_core_log_title), null, coreTitle, "core log level", coreLogValue) { onOpenSheet(ActiveSheet.CoreLogLevel) }
        val hopTitle = stringResource(R.string.settings_core_hop_title)
        addValue("core.hop", hopTitle, null, coreTitle, "hysteria2 port hopping", formatOptionalValue(state.hysteriaPortHoppingInterval, notSet)) {
            onOpenTextInput(hopTitle, state.hysteriaPortHoppingInterval, null, KeyboardType.Text, true) { state.updateHysteriaPortHoppingInterval(it.trim()); null }
        }

        // Tunnel settings
        val mtuTitle = stringResource(R.string.settings_tun_mtu_title)
        addValue("tun.mtu", mtuTitle, null, tunTitle, "vpn mtu", formatOptionalValue(state.vpnMtu, notSet), deps.isVpn) {
            onOpenTextInput(mtuTitle, state.vpnMtu, null, KeyboardType.Number, true) { state.updateVpnMtu(it.trim()); null }
        }
        addValue("tun.addr", stringResource(R.string.settings_tun_addr_title), null, tunTitle, "vpn interface address", interfaceAddrValue, deps.isVpn) { onOpenSheet(ActiveSheet.InterfaceAddress) }
        addSwitch("tun.hev", stringResource(R.string.settings_tun_hev_title), stringResource(R.string.settings_tun_hev_sub), tunTitle, "hev tun", state.useHevTun, deps.isVpn, state::updateUseHevTun)
        addValue("tun.hevl", stringResource(R.string.settings_tun_hev_log_title), null, tunTitle, "hev log level", hevLogValue, deps.hevTunEnabled) { onOpenSheet(ActiveSheet.HevLogLevel) }
        val hevTimeoutTitle = stringResource(R.string.settings_tun_hev_timeout_title)
        addValue("tun.hevt", hevTimeoutTitle, null, tunTitle, "hev timeout tcp udp", formatOptionalValue(state.hevTunRwTimeout, notSet), deps.hevTunEnabled) {
            onOpenTextInput(hevTimeoutTitle, state.hevTunRwTimeout, null, KeyboardType.Text, true) { state.updateHevTunRwTimeout(it.trim()); null }
        }

        // Observatory settings
        val obsIntTitle = stringResource(R.string.settings_obs_interval_title)
        addValue("obs.lpi", "leastPing: $obsIntTitle", null, obsTitle, "observatory leastPing interval", state.observatoryLeastPingInterval) {
            onOpenTextInput(obsIntTitle, state.observatoryLeastPingInterval, null, KeyboardType.Text, true) {
                if (state.updateObservatoryLeastPingInterval(it)) null else invalidDurationError
            }
        }
        addValue("obs.lli", "leastLoad: $obsIntTitle", null, obsTitle, "observatory leastLoad interval", state.observatoryLeastLoadInterval) {
            onOpenTextInput(obsIntTitle, state.observatoryLeastLoadInterval, null, KeyboardType.Text, true) {
                if (state.updateObservatoryLeastLoadInterval(it)) null else invalidDurationError
            }
        }
        addValue("obs.llm", stringResource(R.string.settings_obs_method_title), null, obsTitle, "observatory leastLoad http method", state.observatoryLeastLoadMethod) { onOpenSheet(ActiveSheet.LeastLoadMethod) }
        val obsSamplingTitle = stringResource(R.string.settings_obs_sampling_title)
        addValue("obs.lls", obsSamplingTitle, null, obsTitle, "observatory leastLoad sampling", state.observatoryLeastLoadSampling) {
            onOpenTextInput(obsSamplingTitle, state.observatoryLeastLoadSampling, null, KeyboardType.Number, true) {
                if (state.updateObservatoryLeastLoadSampling(it)) null else invalidSamplingError
            }
        }
        val obsTimeoutTitle = stringResource(R.string.settings_obs_timeout_title)
        addValue("obs.llt", obsTimeoutTitle, null, obsTitle, "observatory leastLoad timeout", state.observatoryLeastLoadTimeout) {
            onOpenTextInput(obsTimeoutTitle, state.observatoryLeastLoadTimeout, null, KeyboardType.Text, true) {
                if (state.updateObservatoryLeastLoadTimeout(it)) null else invalidDurationError
            }
        }

        // Root settings
        addSwitch("root.proxy", stringResource(R.string.settings_root_proxy_title), stringResource(R.string.settings_root_proxy_sub), rootModeTitle, "root transparent proxy", state.enableRootMode, onChange = state::updateEnableRootMode)
        addSwitch("root.share", stringResource(R.string.settings_root_share_title), stringResource(R.string.settings_root_share_sub), rootModeTitle, "root lan tether share", state.lanSharing, onChange = state::updateLanSharing)
    }

    val matchedIds = filterSettingsEntries(allRows.map { it.entry }, query).mapTo(LinkedHashSet()) { it.id }
    val matches = allRows.filter { it.entry.id in matchedIds }

    if (matches.isEmpty()) {
        Text(
            text = stringResource(R.string.settings_search_empty),
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 24.dp),
        )
    } else {
        AdapteSettingGroup {
            matches.forEach { item ->
                row { shape -> item.render(shape) }
            }
        }
    }
}

@Composable
private fun pingTimeoutEditor(
    state: AdapteSettingsState,
    open: (String, String, String?, KeyboardType, Boolean, (String) -> String?) -> Unit,
): () -> Unit {
    val title = stringResource(R.string.title_pref_real_ping_timeout)
    val invalid = stringResource(R.string.acc_invalid_field_value)
    return {
        open(title, state.realPingTimeout, "1-60", KeyboardType.Number, true) {
            if (state.updateRealPingTimeout(it)) null else invalid
        }
    }
}
