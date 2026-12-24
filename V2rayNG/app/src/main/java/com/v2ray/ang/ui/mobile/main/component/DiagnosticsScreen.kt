package com.v2ray.ang.ui.mobile.main.component

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.*
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.vm.MainViewModel
import com.v2ray.ang.vm.ServerReport
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun DiagnosticsScreen(vm: MainViewModel, state: MainUiState, close: () -> Unit) {
    BackHandler(onBack = close)
    val tierState by vm.tierState.collectAsStateWithLifecycle()
    val history = tierState.history
    var configuredGroupIds by remember { mutableStateOf<List<String>?>(null) }
    val activeGroupId = state.activeProfile?.groupId
    val autoTierState = remember(state.isRunning, activeGroupId, configuredGroupIds, history) {
        resolveAutoTierState(state.isRunning, activeGroupId, configuredGroupIds, history)
    }

    var selectedTabOrdinal by rememberSaveable { mutableIntStateOf(DiagnosticsTab.SERVER_TESTS.ordinal) }
    var userChosenTab by rememberSaveable { mutableStateOf(false) }
    var initialTabResolved by rememberSaveable { mutableStateOf(false) }

    val tabState = DiagnosticsTabState(
        selected = DiagnosticsTab.entries.getOrElse(selectedTabOrdinal) { DiagnosticsTab.SERVER_TESTS },
        userChosen = userChosenTab,
        initialResolved = initialTabResolved
    )

    fun applyTabState(next: DiagnosticsTabState) {
        selectedTabOrdinal = next.selected.ordinal
        userChosenTab = next.userChosen
        initialTabResolved = next.initialResolved
    }

    val latestTabState by rememberUpdatedState(tabState)
    val lifecycle = LocalLifecycleOwner.current
    var visitStartedAt by remember(lifecycle, state.isRunning, tabState.selected) { mutableStateOf<Long?>(null) }

    LaunchedEffect(autoTierState, userChosenTab, initialTabResolved) {
        val next = latestTabState.applyInitialAutoTier(autoTierState)
        if (next != latestTabState) applyTabState(next)
    }

    LaunchedEffect(lifecycle, initialTabResolved, state.isRunning) {
        if (!initialTabResolved && state.isRunning) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(INITIAL_TAB_WAIT_MS)
                applyTabState(latestTabState.finishInitialWait())
            }
        }
    }

    LaunchedEffect(lifecycle, state.isRunning, tabState.selected) {
        if (!state.isRunning) {
            configuredGroupIds = null
        } else {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                visitStartedAt = SystemClock.elapsedRealtime()
                try {
                    vm.requestHistory()
                    configuredGroupIds = withContext(Dispatchers.IO) { readConfiguredTierGroups() }
                    while (tabState.selected == DiagnosticsTab.AUTO_TIERS) {
                        delay(2000)
                        vm.requestHistory()
                        configuredGroupIds = withContext(Dispatchers.IO) { readConfiguredTierGroups() }
                    }
                } finally {
                    visitStartedAt = null
                }
            }
        }
    }

    Scaffold(topBar = { AppTopBar(title = stringResource(R.string.diag_title), onBackClick = close) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tabState.selected.ordinal) {
                Tab(
                    selected = tabState.selected == DiagnosticsTab.SERVER_TESTS,
                    onClick = { applyTabState(tabState.select(DiagnosticsTab.SERVER_TESTS)) },
                    text = {
                        Text(
                            text = stringResource(R.string.diag_servers),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                )
                Tab(
                    selected = tabState.selected == DiagnosticsTab.AUTO_TIERS,
                    onClick = { applyTabState(tabState.select(DiagnosticsTab.AUTO_TIERS)) },
                    text = {
                        Text(
                            text = stringResource(R.string.auto_tiers),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                )
            }
            if (tabState.selected == DiagnosticsTab.AUTO_TIERS) {
                val firstSeenAt = remember(visitStartedAt, tierState.status?.cursor) {
                    tierState.status?.respondedAtElapsedMs
                }
                val summary = presentTierSummary(state.isRunning, tierState, visitStartedAt, autoTierState, firstSeenAt)
                History(vm, state, history, summary)
            } else {
                Report(vm, state)
            }
        }
    }
}

private fun readConfiguredTierGroups(): List<String>? = try {
    AutoTierSettings.load().groupIds
} catch (error: Exception) {
    LogUtil.w(AppConfig.TAG, "Diagnostics: failed to load auto-tier settings", error)
    null
}

@Composable
private fun currentLocale(): Locale {
    val locales = LocalConfiguration.current.locales
    return if (!locales.isEmpty) locales[0] else Locale.getDefault()
}

@Composable
private fun Report(vm: MainViewModel, state: MainUiState) {
    val groups = state.groups.filter { it.id.isNotEmpty() }
    var selectedGroup by rememberSaveable { mutableStateOf(state.selectedGroupId) }
    val group = groups.find { it.id == selectedGroup } ?: groups.firstOrNull()
    if (group == null) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            DiagnosticCard {
                Text(stringResource(R.string.diag_servers) + " · 0", style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.diag_no_test_data),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }
    var menu by remember { mutableStateOf(false) }
    var filter by rememberSaveable(group.id) { mutableIntStateOf(0) }
    val run by vm.reportRun.collectAsStateWithLifecycle()
    val request = run?.takeIf { it.covers(group.id) }
    var report by remember(group.id, request) { mutableStateOf(ServerReport(emptyList())) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(group.id, request, state.isTesting, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                report = vm.readReport(group.id, request)
                if (state.isTesting) delay(1000)
            } while (state.isTesting)
        }
    }
    val locale = currentLocale()
    val formatter = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    val summary = remember(report, request) { summarizeServerReport(report, request) }
    val failed = stringResource(R.string.diag_error)
    val timeout = stringResource(R.string.diag_timeout)
    val unknown = stringResource(R.string.diag_unknown)
    val dateUnknown = stringResource(R.string.diag_date_unknown)
    val rows = remember(report, filter, state.isTesting) {
        val ordered = if (state.isTesting) report.rows else report.byLatency()
        ordered.filter {
            when (filter) {
                1 -> it.result == ProbeOutcome.OK
                2 -> it.result != null && it.result != ProbeOutcome.OK
                3 -> it.result == null
                4 -> it.result == ProbeOutcome.TIMEOUT
                else -> true
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            DiagnosticCard {
                Box {
                    TextButton(onClick = { menu = true }) {
                        Text(
                            text = group.remarks + " ▾",
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        groups.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.remarks) },
                                onClick = { selectedGroup = option.id; menu = false }
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.diag_tests_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val sourceLabel = when (summary.source) {
                    ReportSourceKind.SAVED -> stringResource(R.string.diag_source_saved)
                    ReportSourceKind.TEMPORARY -> stringResource(R.string.diag_source_temporary)
                    ReportSourceKind.PARTIAL_SAVED ->
                        stringResource(R.string.diag_source_saved) + " · " + stringResource(R.string.diag_source_partial)
                    ReportSourceKind.PARTIAL_TEMPORARY ->
                        stringResource(R.string.diag_source_temporary) + " · " + stringResource(R.string.diag_source_partial)
                }
                Text(sourceLabel, style = MaterialTheme.typography.labelLarge)
                if (summary.testedCount == 0) {
                    Text(
                        text = stringResource(R.string.diag_no_test_data),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val methodLine = if (summary.methods.isNotEmpty()) {
                        val joined = summary.methods.joinToString(", ")
                        val text = stringResource(R.string.diag_method_value, joined)
                        if (summary.hasUnknownMethod) "$text · ${stringResource(R.string.diag_method_unknown)}" else text
                    } else {
                        stringResource(R.string.diag_method_unknown)
                    }
                    Text(
                        text = methodLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (summary.methods.isNotEmpty()) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val dateLine = if (summary.latestTestedAt != null) {
                        val latestText = formatter.format(Date(summary.latestTestedAt))
                        val earliestText = summary.earliestTestedAt?.let { formatter.format(Date(it)) }
                        val formatted = if (earliestText != null && earliestText != latestText) {
                            stringResource(R.string.diag_date_range, earliestText, latestText)
                        } else {
                            stringResource(R.string.diag_date_value, latestText)
                        }
                        if (summary.hasUnknownDate) "$formatted · $dateUnknown" else formatted
                    } else {
                        dateUnknown
                    }
                    Text(
                        text = dateLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (summary.latestTestedAt != null) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val total = summary.totalCount
                Text(
                    text = stringResource(R.string.diag_tested) + "  ${summary.testedCount} / $total",
                    style = MaterialTheme.typography.titleMedium
                )
                if (total > 0) LinearProgressIndicator(
                    progress = { summary.testedCount.toFloat() / total },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                )
                val labels = listOf(stringResource(R.string.diag_ok), failed, unknown, timeout)
                val counts = listOf(report.passed, report.failed, report.missing, report.timeout)
                labels.forEachIndexed { index, label ->
                    if (index != 3 || report.timeout > 0 || filter == 4) {
                        TextButton(
                            onClick = { filter = if (filter == index + 1) 0 else index + 1 },
                            modifier = Modifier.fillMaxWidth().semantics { selected = filter == index + 1 }
                        ) {
                            Text(
                                text = if (filter == index + 1) "✓ $label" else label,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = counts[index].toString(),
                                modifier = Modifier.padding(start = 8.dp),
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
        items(rows, key = { it.guid }) { row ->
            val test = row.test
            val result = when (row.result) {
                null -> unknown
                ProbeOutcome.OK -> stringResource(R.string.server_test_delay_value, test.testDelayMillis)
                ProbeOutcome.TIMEOUT -> timeout
                else -> failed
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
                    .semantics(mergeDescendants = true) {}
            ) {
                Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val details = if (row.result == null) {
                    emptyList()
                } else {
                    listOfNotNull(
                        test.method?.trim()?.takeIf { it.isNotEmpty() },
                        test.testedAt.takeIf { it > 0L }?.let { formatter.format(Date(it)) } ?: dateUnknown
                    )
                }
                val color = when (row.result) {
                    ProbeOutcome.OK -> MaterialTheme.colorScheme.tertiary
                    null -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.error
                }
                Text(
                    text = (listOf(result) + details).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = color
                )
            }
        }
    }
}

@Composable
private fun History(
    vm: MainViewModel,
    state: MainUiState,
    history: TierHistory,
    summary: TierSummary
) {
    var names by remember { mutableStateOf(emptyMap<String, String>()) }
    val entries = remember(history.events) { history.events.map { PresentedTierEvent(it, presentTierEvent(it)) } }
    val latestChange = remember(history.events) { findLatestTierChange(history.events) }
    LaunchedEffect(entries) {
        names = vm.eventNames(
            entries.flatMap { listOfNotNull(it.event.guid, it.entry.previous) }
                .filter { it.isNotBlank() }
                .toSet()
        )
    }
    val locale = currentLocale()
    val eventDateTime = remember(locale) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, locale)
    }
    val groupsById = remember(state.groups) {
        state.groups.filter { it.id.isNotEmpty() }.associate { it.id to it.remarks }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            TierSummaryCard(state, summary, groupsById)
        }
        if (!summary.hasReply) return@LazyColumn
        if (latestChange != null) {
            item {
                LatestChangeCard(
                    presented = latestChange,
                    names = names,
                    groupsById = groupsById,
                    dateTime = eventDateTime
                )
            }
        } else {
            item {
                val message = when {
                    entries.isEmpty() -> R.string.diag_empty_not_ok
                    !hasAutoTierActivity(history) -> R.string.diag_no_checks_yet
                    else -> R.string.diag_no_changes
                }
                Text(
                    stringResource(message),
                    modifier = Modifier.padding(4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (entries.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(summary.logTitle),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp).semantics { heading() }
                )
            }
            itemsIndexed(
                items = entries,
                key = { index, item -> "${item.event.time}-${item.event.kind.ordinal}-${item.event.guid}-$index" }
            ) { _, presented ->
                DiagnosticCard {
                    TierEventContent(
                        presented = presented,
                        names = names,
                        groupsById = groupsById,
                        dateTime = eventDateTime,
                        emphasize = false
                    )
                }
            }
        }
    }
}

@Composable
private fun TierSummaryCard(state: MainUiState, summary: TierSummary, groupsById: Map<String, String>) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val body = MaterialTheme.typography.bodyMedium
    DiagnosticCard {
        Text(
            stringResource(summary.title),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium
        )
        if (!state.isRunning) {
            Text(stringResource(R.string.diag_vpn_off_hint), style = body, color = secondary)
            return@DiagnosticCard
        }
        val active = state.activeProfile
        val name = active?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.diag_unknown_profile)
        val group = active?.groupId?.let(groupsById::get)
        val tier = summary.tier?.let { stringResource(R.string.diag_current_tier, it) }
        Text(listOfNotNull(tier, name, group).joinToString(" · "), style = body)
        if (!summary.showDetails) return@DiagnosticCard

        val locale = currentLocale()
        val units = remember(locale) { MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT) }
        val coverage = summary.discovery
        Column(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when {
                coverage == null -> Text(stringResource(R.string.diag_coverage_unknown), style = body, color = secondary)
                coverage.eligible == 0 -> Text(stringResource(R.string.diag_no_alternatives), style = body)
                else -> {
                    Text(
                        stringResource(R.string.diag_coverage, coverage.checked, coverage.eligible),
                        style = body
                    )
                    Text(
                        stringResource(R.string.diag_fresh_checks, coverage.freshOk, coverage.freshFailed),
                        style = body,
                        color = secondary
                    )
                }
            }
        }
        val lastProbe = summary.probeAgeSeconds?.let {
            stringResource(R.string.diag_probe_age, units.duration(it))
        } ?: stringResource(R.string.diag_no_probe)
        Text(lastProbe, style = body, color = secondary)

        summary.plan?.let { plan ->
            Column(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val kind = stringResource(plan.kind)
                val estimate = if (plan.delaySeconds == 0L) {
                    stringResource(R.string.diag_wake_due, kind)
                } else {
                    stringResource(R.string.diag_wake_estimate, kind, units.duration(plan.delaySeconds))
                }
                Text(estimate, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(plan.reason), style = body, color = secondary)
            }
        }
        summary.recoveryDelaySeconds?.let { delay ->
            val confirmations = if (summary.confirming) 1 else 0
            val threshold = if (delay == 0L) {
                stringResource(R.string.diag_recovery_due, confirmations)
            } else {
                stringResource(R.string.diag_recovery_threshold, units.duration(delay), confirmations)
            }
            Text(threshold, style = body, color = secondary)
        }
    }
}

private fun MeasureFormat.duration(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    val remainder = seconds % 60
    val measures = buildList {
        if (hours > 0) add(Measure(hours, MeasureUnit.HOUR))
        if (minutes > 0) add(Measure(minutes, MeasureUnit.MINUTE))
        if (remainder > 0 || isEmpty()) add(Measure(remainder, MeasureUnit.SECOND))
    }
    return formatMeasures(*measures.toTypedArray())
}

@Composable
private fun LatestChangeCard(
    presented: PresentedTierEvent,
    names: Map<String, String>,
    groupsById: Map<String, String>,
    dateTime: DateFormat
) {
    val isFailure = presented.entry.changeKind == TierChangeKind.SWITCH_FAILED
    val containerColor = if (isFailure) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (isFailure) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(presented.entry.title),
                style = MaterialTheme.typography.titleMedium
            )
            TierEventContent(
                presented = presented,
                names = names,
                groupsById = groupsById,
                dateTime = dateTime,
                emphasize = true,
                onErrorContainer = isFailure
            )
        }
    }
}

@Composable
private fun TierEventContent(
    presented: PresentedTierEvent,
    names: Map<String, String>,
    groupsById: Map<String, String>,
    dateTime: DateFormat,
    emphasize: Boolean,
    onErrorContainer: Boolean = false
) {
    val event = presented.event
    val entry = presented.entry
    val single = entry.lines.singleOrNull()?.takeIf { it.label == entry.title }
    val secondaryColor = if (onErrorContainer) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val errorColor = if (onErrorContainer) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.error
    }
    val timeText = if (event.time > 0L) {
        dateTime.format(Date(event.time))
    } else {
        stringResource(R.string.diag_date_unknown)
    }
    Column(
        modifier = if (emphasize) Modifier.fillMaxWidth()
        else Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val timestamp = if (emphasize && !onErrorContainer) {
            stringResource(R.string.diag_latest_change) + " · " + timeText
        } else timeText
        Text(timestamp, style = MaterialTheme.typography.labelMedium, color = secondaryColor)
        if (!emphasize) {
            val suffix = when {
                single != null -> "  " + stringResource(R.string.server_test_delay_value, single.millis)
                event.kind == TierEventKind.RECOVERY -> " · 1/2"
                else -> ""
            }
            Text(stringResource(entry.title) + suffix, style = MaterialTheme.typography.titleSmall)
            entry.changeKind?.let { kind ->
                Text(stringResource(kind.reasonRes), style = MaterialTheme.typography.bodyMedium, color = secondaryColor)
            }
        }
        val route = resolveEventRoute(event, entry, names)
        val groupName = groupsById[event.groupId]
        val rankAndGroup = listOfNotNull(
            event.rank.takeIf { it > 0 }?.let { "#$it" },
            groupName
        ).filter { it.isNotBlank() }

        if (entry.changeKind != null) {
            route.source?.let { source ->
                Text(
                    text = stringResource(R.string.diag_from_server, formatProfileLabel(source)),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            route.target?.let { target ->
                Text(
                    text = stringResource(R.string.diag_to_server, formatProfileLabel(target)),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (rankAndGroup.isNotEmpty()) {
                Text(rankAndGroup.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = secondaryColor)
            }
        } else {
            val details = buildList {
                addAll(rankAndGroup)
                route.target?.let { add(formatProfileLabel(it)) }
            }
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (single == null) {
            entry.lines.forEach { line ->
                val before = line.from?.let {
                    stringResource(R.string.server_test_delay_value, it) + " → "
                }.orEmpty()
                Text(
                    text = stringResource(line.label) + ": " + before +
                        stringResource(R.string.server_test_delay_value, line.millis),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        presented.networkToSwitchMs?.let { millis ->
            val seconds = NumberFormat.getNumberInstance(currentLocale()).format(millis / 1000.0)
            Text(
                text = stringResource(R.string.diag_network_to_switch, seconds),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        val outcome = when (event.outcome) {
            ProbeOutcome.OK -> null
            ProbeOutcome.TIMEOUT -> stringResource(R.string.diag_timeout)
            ProbeOutcome.TLS -> stringResource(R.string.diag_error) + " · TLS"
            ProbeOutcome.SLOW -> stringResource(R.string.diag_slow)
            ProbeOutcome.ERROR -> stringResource(R.string.diag_error)
        }
        if (outcome != null) Text(outcome, style = MaterialTheme.typography.bodyMedium, color = errorColor)
    }
}

@Composable
private fun formatProfileLabel(label: ProfileLabel): String = when (label) {
    is ProfileLabel.Named -> label.name
    ProfileLabel.Missing -> stringResource(R.string.diag_unknown_profile)
}

@Composable
private fun DiagnosticCard(content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

private const val INITIAL_TAB_WAIT_MS = 600L
