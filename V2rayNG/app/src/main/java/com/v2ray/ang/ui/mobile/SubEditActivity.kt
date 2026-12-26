package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.toLongEx
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SubscriptionInfoParser
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteInputBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSearchableChoiceBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchRow
import com.v2ray.ang.ui.mobile.compose.AdapteValueRow
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.subscriptions.ManualCreateScreen
import com.v2ray.ang.ui.mobile.subscriptions.SubscriptionInfoSheet
import com.v2ray.ang.ui.mobile.subscriptions.createManualServerIntent
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.ui.mobile.subscriptions.formatSingleLastUpdated
import com.v2ray.ang.ui.mobile.subscriptions.formatSubscriptionInfo
import com.v2ray.ang.ui.mobile.subscriptions.rememberSubscriptionFormatStrings
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.SubEditViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private enum class SubEditPage { Main, Advanced, ManualCreate }

private enum class SubEditSheetId {
    Info,
    Share,
    DeleteConfirm,
    PrevProfile,
    NextProfile,
    ManualName,
    CustomName,
    UpdateInterval,
    FilterInclude,
    FilterExclude,
    Url,
    UserAgent,
    Headers,
    Regex,
}

private enum class NewSubSheetId { Name, Url, Interval }

class SubEditActivity : BaseComponentActivity() {
    private val viewModel: SubEditViewModel by viewModels()

    private val editSubId by lazy { intent.getStringExtra("subId").orEmpty() }

    private val profileEditorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                SettingsChangeManager.makeSetupGroupTab()
                viewModel.notifyServerCreated()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeViewModel()
        viewModel.reloadForEdit(editSubId)
    }

    override fun onResume() {
        super.onResume()
        viewModel.reloadForEdit(editSubId)
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.viewModelEvent.collect { event ->
                    when (event) {
                        is SubEditViewModel.SubEditViewModelEvent.SaveSuccess,
                        is SubEditViewModel.SubEditViewModelEvent.DeleteSuccess -> {
                            finish()
                        }
                    }
                }
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        val qrBitmap by viewModel.qrCode.collectAsStateWithLifecycle()
        val subItem by viewModel.editedItem.collectAsStateWithLifecycle()
        val suggestions by viewModel.profileSuggestions.collectAsStateWithLifecycle()

        if (editSubId.isEmpty()) {
            NewSubscriptionScreen(
                isLoading = isLoading,
                onBackClick = { finish() },
                onSave = { item -> viewModel.saveSubscriptionWithCurrentMetadata("", item) },
            )
        } else {
            val loadedItem = subItem
            if (loadedItem == null) {
                AdaptePageScaffold(
                    title = "",
                    isLoading = true,
                    onBackClick = { finish() },
                ) {
                    Box {}
                }
            } else {
                AdapteSubEditScreen(
                    item = loadedItem,
                    profileSuggestions = suggestions,
                    isLoading = isLoading,
                    serverCreatedEvents = viewModel.serverCreatedEvents,
                    onBackClick = { finish() },
                    onCommit = { updated -> viewModel.saveSubscriptionInPlace(editSubId, updated) },
                    onUpdateNow = { viewModel.refreshSubscription(editSubId) },
                    onShareQRCode = { viewModel.shareQRCode(it) },
                    onShareClipboard = { viewModel.shareClipboard(it) },
                    onCreateServer = { configType ->
                        profileEditorLauncher.launch(createManualServerIntent(this, configType, editSubId))
                    },
                    onDelete = { viewModel.deleteSubscription(editSubId) },
                )
            }
        }

        if (qrBitmap != null) {
            QRCodeDialog(
                bitmap = qrBitmap,
                onDismiss = viewModel::dismissQRCode,
            )
        }
    }
}

@Composable
private fun AdapteSubEditScreen(
    item: SubscriptionItem,
    profileSuggestions: List<String>,
    isLoading: Boolean,
    serverCreatedEvents: Flow<Unit>,
    onBackClick: () -> Unit,
    onCommit: (SubscriptionItem) -> Unit,
    onUpdateNow: () -> Unit,
    onShareQRCode: (String) -> Unit,
    onShareClipboard: (String) -> Unit,
    onCreateServer: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var pageName by rememberSaveable { mutableStateOf(SubEditPage.Main.name) }
    LaunchedEffect(serverCreatedEvents) {
        serverCreatedEvents.collect {
            if (pageName == SubEditPage.ManualCreate.name) {
                pageName = SubEditPage.Main.name
            }
        }
    }
    val page = SubEditPage.entries.firstOrNull { it.name == pageName } ?: SubEditPage.Main
    var activeSheetName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeSheet = activeSheetName?.let { name -> SubEditSheetId.entries.firstOrNull { it.name == name } }

    BackHandler(enabled = page != SubEditPage.Main) {
        pageName = SubEditPage.Main.name
    }

    val formatStrings = rememberSubscriptionFormatStrings()
    val locale = currentUiLocale()
    val nowMillis = remember(item.lastUpdated, item.usageInfo) { System.currentTimeMillis() }
    val info = remember(item.usageInfo, nowMillis, locale, formatStrings) {
        formatSubscriptionInfo(item.usageInfo, nowMillis, locale, formatStrings)
    }
    val updatedSubtitle = remember(item.lastUpdated, nowMillis, locale, formatStrings) {
        formatSingleLastUpdated(item.lastUpdated, nowMillis, locale, formatStrings)
    }

    val notSet = stringResource(R.string.sub_not_set_neuter)
    val noneLabel = stringResource(R.string.settings_none)
    val anyLabel = stringResource(R.string.sub_any_value)
    val defaultLabel = stringResource(R.string.sub_default_value)
    val hiddenLabel = stringResource(R.string.sub_url_hidden)
    val headersSetLabel = stringResource(R.string.sub_headers_set)
    val invalidUrlError = stringResource(R.string.toast_invalid_url)
    val invalidIntervalError = stringResource(R.string.toast_invalid_update_interval)
    val invalidRemarksError = stringResource(R.string.acc_invalid_field_value)
    val providerTitle = item.usageInfo?.title?.takeIf { it.isNotBlank() }
    val editable = !isLoading

    when (page) {
        SubEditPage.ManualCreate -> {
            ManualCreateScreen(
                onSelectConfigType = onCreateServer,
                onBackClick = { pageName = SubEditPage.Main.name },
            )
            return
        }

        SubEditPage.Advanced -> {
            val urlTitle = stringResource(R.string.sub_advanced_url)
            val uaTitle = stringResource(R.string.sub_setting_user_agent)
            val headersTitle = stringResource(R.string.sub_advanced_headers)
            val regexTitle = stringResource(R.string.sub_advanced_regex)
            val prevTitle = stringResource(R.string.sub_setting_pre_profile)
            val nextTitle = stringResource(R.string.sub_setting_next_profile)
            val chainNote = stringResource(R.string.sub_proxy_chain_no_auto)

            AdaptePageScaffold(
                title = stringResource(R.string.sub_advanced_title),
                isLoading = isLoading,
                onBackClick = { pageName = SubEditPage.Main.name },
            ) {
                AdapteSettingGroup(title = stringResource(R.string.sub_advanced_section_request)) {
                    row { shape ->
                        AdapteValueRow(
                            title = urlTitle,
                            value = if (item.url.isBlank()) notSet else hiddenLabel,
                            enabled = editable,
                            shape = shape,
                            onClick = { activeSheetName = SubEditSheetId.Url.name },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = uaTitle,
                            value = item.userAgent?.takeIf { it.isNotBlank() } ?: defaultLabel,
                            enabled = editable,
                            shape = shape,
                            onClick = { activeSheetName = SubEditSheetId.UserAgent.name },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = headersTitle,
                            value = if (item.requestHeaders.isNullOrBlank()) noneLabel else headersSetLabel,
                            enabled = editable,
                            shape = shape,
                            onClick = { activeSheetName = SubEditSheetId.Headers.name },
                        )
                    }
                    row { shape ->
                        AdapteSwitchRow(
                            title = stringResource(R.string.sub_allow_http),
                            subtitle = stringResource(R.string.sub_allow_http_sub),
                            checked = item.allowInsecureUrl,
                            enabled = editable,
                            onCheckedChange = { allow ->
                                if (!allow && item.url.isNotBlank() && !Utils.isValidSubUrl(item.url)) {
                                    context.toastError(R.string.toast_invalid_url)
                                } else {
                                    onCommit(item.copy(allowInsecureUrl = allow))
                                }
                            },
                            shape = shape,
                        )
                    }
                }

                AdapteSettingGroup(title = stringResource(R.string.sub_advanced_section_servers)) {
                    row { shape ->
                        AdapteValueRow(
                            title = regexTitle,
                            value = item.filter?.takeIf { it.isNotBlank() } ?: noneLabel,
                            enabled = editable,
                            shape = shape,
                            onClick = { activeSheetName = SubEditSheetId.Regex.name },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = prevTitle,
                            subtitle = chainNote,
                            value = item.prevProfile?.takeIf { it.isNotBlank() } ?: noneLabel,
                            enabled = editable,
                            shape = shape,
                            onClick = { activeSheetName = SubEditSheetId.PrevProfile.name },
                        )
                    }
                    row { shape ->
                        AdapteValueRow(
                            title = nextTitle,
                            subtitle = chainNote,
                            value = item.nextProfile?.takeIf { it.isNotBlank() } ?: noneLabel,
                            enabled = editable,
                            shape = shape,
                            onClick = { activeSheetName = SubEditSheetId.NextProfile.name },
                        )
                    }
                }
            }
        }

        SubEditPage.Main -> {
            val isManualGroup = item.url.isBlank()
            val pageTitle = item.remarks.ifBlank { stringResource(R.string.sub_fallback_title) }
            val pageNote = if (isManualGroup) {
                stringResource(R.string.sub_manual_note)
            } else {
                info?.summaryLine
            }

            AdaptePageScaffold(
                title = pageTitle,
                note = pageNote,
                isLoading = isLoading,
                onBackClick = onBackClick,
            ) {
                if (isManualGroup) {
                    val nameTitle = stringResource(R.string.sub_name_section)
                    AdapteSettingGroup {
                        row { shape ->
                            AdapteValueRow(
                                title = nameTitle,
                                value = item.remarks.ifBlank { notSet },
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.ManualName.name },
                            )
                        }
                        row { shape ->
                            AdapteActionRow(
                                title = stringResource(R.string.sub_create_server),
                                shape = shape,
                                onClick = { pageName = SubEditPage.ManualCreate.name },
                            )
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.sub_advanced_title),
                                subtitle = stringResource(R.string.sub_advanced_sub),
                                shape = shape,
                                onClick = { pageName = SubEditPage.Advanced.name },
                            )
                        }
                        row { shape ->
                            AdapteActionRow(
                                title = stringResource(R.string.sub_delete),
                                danger = true,
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.DeleteConfirm.name },
                            )
                        }
                    }
                } else {
                    val customNameTitle = stringResource(R.string.sub_custom_name)
                    val intervalTitle = stringResource(R.string.sub_update_interval)
                    val includeTitle = stringResource(R.string.sub_filter_include_title)
                    val excludeTitle = stringResource(R.string.sub_filter_exclude_title)

                    AdapteSettingGroup(title = stringResource(R.string.sub_name_section)) {
                        row { shape ->
                            AdapteSwitchRow(
                                title = stringResource(R.string.sub_name_from_sub),
                                subtitle = providerTitle?.let { stringResource(R.string.sub_provider_named, it) },
                                checked = item.autoRemarks,
                                enabled = editable,
                                onCheckedChange = { auto ->
                                    val resolved = SubscriptionInfoParser.resolveEditedRemarks(
                                        inputRemarks = item.remarks,
                                        url = item.url,
                                        autoRemarks = auto,
                                        cachedProviderTitle = providerTitle,
                                    )
                                    if (resolved != null) {
                                        onCommit(item.copy(remarks = resolved.first, autoRemarks = resolved.second))
                                    }
                                },
                                shape = shape,
                            )
                        }
                        row { shape ->
                            AdapteValueRow(
                                title = customNameTitle,
                                value = if (item.autoRemarks) notSet else item.remarks.ifBlank { notSet },
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.CustomName.name },
                            )
                        }
                    }

                    if (info != null && info.hasProviderSection) {
                        AdapteSettingGroup(title = stringResource(R.string.sub_from_provider)) {
                            if (info.announcement != null) {
                                row { shape ->
                                    AdapteActionRow(
                                        title = stringResource(R.string.sub_announcement),
                                        subtitle = info.announcement.take(64).trim() +
                                            if (info.announcement.length > 64) "…" else "",
                                        shape = shape,
                                        onClick = { activeSheetName = SubEditSheetId.Info.name },
                                    )
                                }
                            }
                            if (info.supportUrl != null) {
                                row { shape ->
                                    AdapteActionRow(
                                        title = stringResource(R.string.sub_info_support),
                                        shape = shape,
                                        onClick = { Utils.openUri(context, info.supportUrl) },
                                    )
                                }
                            }
                            if (info.webPageUrl != null) {
                                row { shape ->
                                    AdapteActionRow(
                                        title = stringResource(R.string.sub_info_web_page),
                                        shape = shape,
                                        onClick = { Utils.openUri(context, info.webPageUrl) },
                                    )
                                }
                            }
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteActionRow(
                                title = stringResource(R.string.sub_update_now),
                                subtitle = updatedSubtitle,
                                enabled = editable,
                                shape = shape,
                                onClick = onUpdateNow,
                            )
                        }
                        row { shape ->
                            AdapteActionRow(
                                title = stringResource(R.string.action_share),
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.Share.name },
                            )
                        }
                    }

                    AdapteSettingGroup(title = stringResource(R.string.sub_update_section)) {
                        row { shape ->
                            AdapteSwitchRow(
                                title = stringResource(R.string.sub_setting_enable),
                                checked = item.enabled,
                                enabled = editable,
                                onCheckedChange = { enabled ->
                                    onCommit(item.copy(enabled = enabled))
                                },
                                shape = shape,
                            )
                        }
                        row { shape ->
                            AdapteSwitchRow(
                                title = stringResource(R.string.sub_auto_update_title),
                                checked = item.autoUpdate,
                                enabled = editable,
                                onCheckedChange = { autoUpdate ->
                                    val interval = if (autoUpdate && item.updateInterval < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES) {
                                        AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES
                                    } else {
                                        item.updateInterval
                                    }
                                    onCommit(item.copy(autoUpdate = autoUpdate, updateInterval = interval))
                                },
                                shape = shape,
                            )
                        }
                        row { shape ->
                            AdapteValueRow(
                                title = intervalTitle,
                                value = item.updateInterval.toString(),
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.UpdateInterval.name },
                            )
                        }
                    }

                    AdapteSettingGroup(title = stringResource(R.string.sub_filter_section)) {
                        row { shape ->
                            AdapteValueRow(
                                title = includeTitle,
                                value = item.filterInclude?.takeIf { it.isNotBlank() } ?: anyLabel,
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.FilterInclude.name },
                            )
                        }
                        row { shape ->
                            AdapteValueRow(
                                title = excludeTitle,
                                value = item.filterExclude?.takeIf { it.isNotBlank() } ?: notSet,
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.FilterExclude.name },
                            )
                        }
                    }

                    AdapteSettingGroup {
                        row { shape ->
                            AdapteNavRow(
                                title = stringResource(R.string.sub_advanced_title),
                                subtitle = stringResource(R.string.sub_advanced_sub),
                                shape = shape,
                                onClick = { pageName = SubEditPage.Advanced.name },
                            )
                        }
                        row { shape ->
                            AdapteActionRow(
                                title = stringResource(R.string.sub_delete),
                                danger = true,
                                enabled = editable,
                                shape = shape,
                                onClick = { activeSheetName = SubEditSheetId.DeleteConfirm.name },
                            )
                        }
                    }
                }
            }
        }
    }

    when (activeSheet) {
        null -> Unit
        SubEditSheetId.Info -> {
            if (info != null) {
                SubscriptionInfoSheet(
                    title = item.remarks.ifBlank { stringResource(R.string.sub_fallback_title) },
                    info = info,
                    onDismiss = { activeSheetName = null },
                )
            } else {
                activeSheetName = null
            }
        }

        SubEditSheetId.Share -> {
            AdapteActionBottomSheet(
                title = stringResource(R.string.action_share),
                onDismiss = { activeSheetName = null },
            ) {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.sub_share_show_qr),
                        shape = shape,
                        onClick = {
                            activeSheetName = null
                            onShareQRCode(item.url)
                        },
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.sub_share_copy_link),
                        shape = shape,
                        onClick = {
                            activeSheetName = null
                            onShareClipboard(item.url)
                        },
                    )
                }
            }
        }

        SubEditSheetId.DeleteConfirm -> {
            AdapteActionBottomSheet(
                title = stringResource(R.string.sub_delete_confirm_title),
                note = stringResource(R.string.sub_delete_confirm_note),
                confirmLabel = stringResource(R.string.action_delete),
                onConfirm = {
                    activeSheetName = null
                    onDelete()
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.PrevProfile -> {
            AdapteSearchableChoiceBottomSheet(
                title = stringResource(R.string.sub_setting_pre_profile),
                note = stringResource(R.string.sub_setting_entry_proxy_tip),
                options = profileSuggestions,
                selectedValue = item.prevProfile.orEmpty(),
                emptyLabel = noneLabel,
                searchPlaceholder = stringResource(R.string.server_search),
                emptySearchText = stringResource(R.string.server_nothing_found),
                onSelect = { chosen ->
                    activeSheetName = null
                    onCommit(item.copy(prevProfile = chosen))
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.NextProfile -> {
            AdapteSearchableChoiceBottomSheet(
                title = stringResource(R.string.sub_setting_next_profile),
                note = stringResource(R.string.sub_setting_exit_proxy_tip),
                options = profileSuggestions,
                selectedValue = item.nextProfile.orEmpty(),
                emptyLabel = noneLabel,
                searchPlaceholder = stringResource(R.string.server_search),
                emptySearchText = stringResource(R.string.server_nothing_found),
                onSelect = { chosen ->
                    activeSheetName = null
                    onCommit(item.copy(nextProfile = chosen))
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.ManualName -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_name_section),
                initialValue = item.remarks,
                onConfirm = { raw ->
                    val resolved = SubscriptionInfoParser.resolveEditedRemarks(
                        inputRemarks = raw,
                        url = "",
                        autoRemarks = false,
                    ) ?: return@AdapteInputBottomSheet invalidRemarksError
                    onCommit(item.copy(remarks = resolved.first, autoRemarks = resolved.second))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.CustomName -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_custom_name),
                initialValue = if (item.autoRemarks) "" else item.remarks,
                onConfirm = { raw ->
                    val trimmed = raw.trim()
                    val nextAuto = trimmed.isEmpty()
                    val resolved = SubscriptionInfoParser.resolveEditedRemarks(
                        inputRemarks = trimmed,
                        url = item.url,
                        autoRemarks = nextAuto,
                        cachedProviderTitle = providerTitle,
                    ) ?: return@AdapteInputBottomSheet invalidRemarksError
                    onCommit(item.copy(remarks = resolved.first, autoRemarks = resolved.second))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.UpdateInterval -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_update_interval),
                initialValue = item.updateInterval.toString(),
                keyboardType = KeyboardType.Number,
                onConfirm = { raw ->
                    val parsed = raw.trim().toLongEx()
                    if (parsed < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES) {
                        return@AdapteInputBottomSheet invalidIntervalError
                    }
                    onCommit(item.copy(updateInterval = parsed))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.FilterInclude -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_filter_include_title),
                initialValue = item.filterInclude.orEmpty(),
                note = stringResource(R.string.sub_setting_filter_include_hint),
                singleLine = false,
                onConfirm = { raw ->
                    onCommit(item.copy(filterInclude = raw.trim()))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.FilterExclude -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_filter_exclude_title),
                initialValue = item.filterExclude.orEmpty(),
                note = stringResource(R.string.sub_setting_filter_exclude_hint),
                singleLine = false,
                onConfirm = { raw ->
                    onCommit(item.copy(filterExclude = raw.trim()))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.Url -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_advanced_url),
                initialValue = "",
                keyboardType = KeyboardType.Uri,
                onConfirm = { raw ->
                    val trimmed = raw.trim()
                    // Keep the hidden link unchanged when the user confirms an empty field.
                    if (trimmed.isEmpty()) return@AdapteInputBottomSheet null
                    if (!Utils.isValidUrl(trimmed) || (!Utils.isValidSubUrl(trimmed) && !item.allowInsecureUrl)) {
                        return@AdapteInputBottomSheet invalidUrlError
                    }
                    val resolved = SubscriptionInfoParser.resolveEditedRemarks(
                        inputRemarks = item.remarks,
                        url = trimmed,
                        autoRemarks = item.autoRemarks,
                        cachedProviderTitle = providerTitle,
                    ) ?: return@AdapteInputBottomSheet invalidRemarksError
                    onCommit(
                        item.copy(
                            url = trimmed,
                            remarks = resolved.first,
                            autoRemarks = resolved.second,
                        )
                    )
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.UserAgent -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_setting_user_agent),
                initialValue = item.userAgent.orEmpty(),
                onConfirm = { raw ->
                    onCommit(item.copy(userAgent = raw.trim()))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.Headers -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_advanced_headers),
                initialValue = item.requestHeaders.orEmpty(),
                note = stringResource(R.string.sub_setting_request_headers),
                singleLine = false,
                onConfirm = { raw ->
                    onCommit(item.copy(requestHeaders = raw.trim()))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        SubEditSheetId.Regex -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_advanced_regex),
                initialValue = item.filter.orEmpty(),
                onConfirm = { raw ->
                    onCommit(item.copy(filter = raw.trim()))
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }
    }
}

@Composable
private fun NewSubscriptionScreen(
    isLoading: Boolean,
    onBackClick: () -> Unit,
    onSave: (SubscriptionItem) -> Unit,
) {
    val context = LocalContext.current
    var remarks by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var allowInsecureUrl by rememberSaveable { mutableStateOf(false) }
    var autoUpdate by rememberSaveable { mutableStateOf(false) }
    var updateInterval by rememberSaveable { mutableStateOf("1440") }
    var activeSheetName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeSheet = activeSheetName?.let { name -> NewSubSheetId.entries.firstOrNull { it.name == name } }

    val notSet = stringResource(R.string.sub_not_set_neuter)
    val hiddenLabel = stringResource(R.string.sub_url_hidden)
    val autoNameLabel = stringResource(R.string.sub_name_from_sub)
    val nameTitle = stringResource(R.string.sub_name_section)
    val urlTitle = stringResource(R.string.sub_advanced_url)
    val intervalTitle = stringResource(R.string.sub_update_interval)
    val invalidUrlError = stringResource(R.string.toast_invalid_url)
    val invalidIntervalError = stringResource(R.string.toast_invalid_update_interval)

    AdaptePageScaffold(
        title = stringResource(R.string.manual_subscription_or_group),
        isLoading = isLoading,
        onBackClick = onBackClick,
    ) {
        AdapteSettingGroup {
            row { shape ->
                AdapteValueRow(
                    title = nameTitle,
                    value = remarks.ifBlank { if (url.isNotBlank()) autoNameLabel else notSet },
                    shape = shape,
                    onClick = { activeSheetName = NewSubSheetId.Name.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = urlTitle,
                    value = if (url.isBlank()) notSet else hiddenLabel,
                    shape = shape,
                    onClick = { activeSheetName = NewSubSheetId.Url.name },
                )
            }
            row { shape ->
                AdapteSwitchRow(
                    title = stringResource(R.string.sub_allow_http),
                    subtitle = stringResource(R.string.sub_allow_http_sub),
                    checked = allowInsecureUrl,
                    onCheckedChange = { allowInsecureUrl = it },
                    shape = shape,
                )
            }
        }

        if (url.isNotBlank()) {
            AdapteSettingGroup(title = stringResource(R.string.sub_update_section)) {
                row { shape ->
                    AdapteSwitchRow(
                        title = stringResource(R.string.sub_auto_update_title),
                        checked = autoUpdate,
                        onCheckedChange = { autoUpdate = it },
                        shape = shape,
                    )
                }
                row { shape ->
                    AdapteValueRow(
                        title = intervalTitle,
                        value = updateInterval,
                        shape = shape,
                        onClick = { activeSheetName = NewSubSheetId.Interval.name },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = {
                val trimmedUrl = url.trim()
                val urlInvalid = trimmedUrl.isNotEmpty() &&
                    (!Utils.isValidUrl(trimmedUrl) || (!Utils.isValidSubUrl(trimmedUrl) && !allowInsecureUrl))
                if (urlInvalid) {
                    context.toastError(R.string.toast_invalid_url)
                    return@Button
                }
                val parsedInterval = updateInterval.toLongEx()
                if (autoUpdate && parsedInterval < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES) {
                    context.toastError(R.string.toast_invalid_update_interval)
                    return@Button
                }
                val resolved = SubscriptionInfoParser.resolveEditedRemarks(
                    inputRemarks = remarks,
                    url = trimmedUrl,
                    autoRemarks = remarks.isBlank() && trimmedUrl.isNotEmpty(),
                )
                if (resolved == null) {
                    context.toastError(R.string.acc_invalid_field_value)
                    return@Button
                }
                onSave(
                    SubscriptionItem(
                        remarks = resolved.first,
                        autoRemarks = resolved.second,
                        url = trimmedUrl,
                        allowInsecureUrl = allowInsecureUrl,
                        autoUpdate = autoUpdate,
                        updateInterval = parsedInterval,
                    )
                )
            },
            enabled = !isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp),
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
        NewSubSheetId.Name -> {
            AdapteInputBottomSheet(
                title = nameTitle,
                initialValue = remarks,
                onConfirm = { raw ->
                    remarks = raw.trim()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        NewSubSheetId.Url -> {
            AdapteInputBottomSheet(
                title = urlTitle,
                initialValue = url,
                keyboardType = KeyboardType.Uri,
                onConfirm = { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty() &&
                        (!Utils.isValidUrl(trimmed) || (!Utils.isValidSubUrl(trimmed) && !allowInsecureUrl))
                    ) {
                        return@AdapteInputBottomSheet invalidUrlError
                    }
                    url = trimmed
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        NewSubSheetId.Interval -> {
            AdapteInputBottomSheet(
                title = intervalTitle,
                initialValue = updateInterval,
                keyboardType = KeyboardType.Number,
                onConfirm = { raw ->
                    val parsed = raw.trim().toLongEx()
                    if (parsed < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES) {
                        return@AdapteInputBottomSheet invalidIntervalError
                    }
                    updateInterval = parsed.toString()
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }
    }
}
