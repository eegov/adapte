package com.v2ray.ang.ui.mobile.main.component

import android.content.Intent
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.ui.mobile.LogcatActivity
import com.v2ray.ang.ui.mobile.compose.AdapteChoiceBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteInfoRow
import com.v2ray.ang.ui.mobile.compose.AdapteLazyPageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSubpageTransition
import com.v2ray.ang.ui.mobile.compose.SheetChoice
import com.v2ray.ang.ui.mobile.compose.adapteRows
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

private const val PAGE_MAIN = "main"
private const val PAGE_CHECKS = "checks"
private const val PAGE_SERVERS = "servers"
private const val PAGE_CHANGE = "change:"

/** What the pages need to turn journal entries into text. */
internal class JournalTexts(
    val names: Map<String, String>,
    val groups: Map<String, String>,
    val locale: Locale,
) {
    val time: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT, locale)
    val dayAndTime: DateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale)
    val exact: DateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, locale)
    val units: MeasureFormat = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
}

@Composable
internal fun DiagnosticsScreen(vm: MainViewModel, state: MainUiState, close: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(PAGE_MAIN) }
    val pageStates = rememberSaveableStateHolder()
    val currentClose by rememberUpdatedState(close)
    val back: () -> Unit = {
        if (page == PAGE_MAIN) {
            currentClose()
        } else {
            pageStates.removeState(page)
            page = PAGE_MAIN
        }
    }
    BackHandler(onBack = back)

    val tierState by vm.tierState.collectAsStateWithLifecycle()
    val history = tierState.history
    var settings by remember { mutableStateOf<AutoTierSettings?>(null) }
    val activeGroupId = state.activeProfile?.groupId
    val autoTierState = remember(state.isRunning, activeGroupId, settings, history) {
        resolveAutoTierState(state.isRunning, activeGroupId, settings?.groupIds, history, settings?.paused == true)
    }

    val lifecycle = LocalLifecycleOwner.current
    val showsJournal = page != PAGE_SERVERS
    var visitStartedAt by remember(lifecycle, state.isRunning, showsJournal) { mutableStateOf<Long?>(null) }
    LaunchedEffect(lifecycle, state.isRunning, showsJournal) {
        if (!state.isRunning) {
            settings = null
        } else if (showsJournal) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                visitStartedAt = SystemClock.elapsedRealtime()
                try {
                    while (true) {
                        vm.requestHistory()
                        settings = withContext(Dispatchers.IO) { readTierSettings() }
                        delay(HISTORY_POLL_MS)
                    }
                } finally {
                    visitStartedAt = null
                }
            }
        }
    }

    val firstSeenAt = remember(visitStartedAt, tierState.status?.cursor) { tierState.status?.respondedAtElapsedMs }
    val summary = presentTierSummary(state.isRunning, tierState, visitStartedAt, autoTierState, firstSeenAt)
    // The first poll of a visit confirms the state, but events that are already loaded stay on the screen.
    val events = if (state.isRunning) history.events else emptyList()
    val changes = remember(events) { presentTierChanges(events) }
    val journal = remember(events) { keyTierEvents(events) }

    var names by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(events) {
        val ids = events.flatMap { listOfNotNull(it.guid, it.decision?.previousGuid) }.filter { it.isNotBlank() }
        names = vm.eventNames(ids.toSet())
    }
    val locale = currentLocale()
    val texts = remember(names, state.groups, locale) {
        JournalTexts(names, state.groups.filter { it.id.isNotEmpty() }.associate { it.id to it.remarks }, locale)
    }

    val changeKey = page.takeIf { it.startsWith(PAGE_CHANGE) }?.removePrefix(PAGE_CHANGE)
    val openedChange = changeKey?.let { key -> changes.find { it.key == key } }
    // A restarted VPN begins a new journal, and the opened change is no longer in it.
    LaunchedEffect(changeKey, openedChange == null, state.isRunning, tierState.status) {
        val answered = !state.isRunning || tierState.status != null
        if (changeKey != null && openedChange == null && answered) back()
    }

    AdapteSubpageTransition(
        targetState = page,
        depth = { if (it == PAGE_MAIN) 1 else 2 },
        contentKey = { it },
        label = "DiagnosticsSubpageTransition",
    ) { targetPage ->
        val targetChangeKey = targetPage.takeIf { it.startsWith(PAGE_CHANGE) }?.removePrefix(PAGE_CHANGE)
        val targetOpenedChange = targetChangeKey?.let { key -> changes.find { it.key == key } }
        pageStates.SaveableStateProvider(targetPage) {
            when {
                targetPage == PAGE_CHECKS -> ChecksPage(state, summary, journal, texts, back)
                targetPage == PAGE_SERVERS -> ServerTestsPage(vm, state, back)
                targetOpenedChange != null -> ChangePage(targetOpenedChange, texts, back)
                // The service missed one reply. The change returns with the next one.
                targetChangeKey != null -> MissingChangePage(tierState.noResponse, back)
                else -> MainPage(state, tierState.noResponse, summary, changes, texts, currentClose) { page = it }
            }
        }
    }
}

private fun readTierSettings(): AutoTierSettings? = try {
    AutoTierSettings.load()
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
private fun MainPage(
    state: MainUiState,
    noResponse: Boolean,
    summary: TierSummary,
    changes: List<TierChange>,
    texts: JournalTexts,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val context = LocalContext.current
    val why = stringResource(R.string.event_why)
    AdapteLazyPageScaffold(title = stringResource(R.string.diag_title), onBackClick = onBack) {
        if (changes.isEmpty()) {
            item(key = "empty") {
                AdapteSettingGroup(title = why) {
                    row { shape ->
                        val message = when {
                            !state.isRunning -> R.string.diag_vpn_off_hint
                            noResponse -> R.string.diag_no_reply
                            !summary.hasReply -> R.string.diag_awaiting_reply
                            else -> R.string.diag_no_changes
                        }
                        AdapteInfoRow(title = stringResource(message), shape = shape)
                    }
                }
            }
        } else {
            adapteRows(changes, key = { it.key }, title = why) { change, shape ->
                AdapteNavRow(
                    title = changeTitle(change, texts),
                    subtitle = changeReason(change, texts),
                    shape = shape,
                    onClick = { onOpen(PAGE_CHANGE + change.key) },
                )
            }
        }
        item(key = "more") {
            AdapteSettingGroup {
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.event_checks_now),
                        subtitle = stringResource(summary.title),
                        shape = shape,
                        onClick = { onOpen(PAGE_CHECKS) },
                    )
                }
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.diag_servers),
                        shape = shape,
                        onClick = { onOpen(PAGE_SERVERS) },
                    )
                }
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.settings_root_logs),
                        shape = shape,
                        onClick = { context.startActivity(Intent(context, LogcatActivity::class.java)) },
                    )
                }
            }
        }
    }
}

/** A failed attempt starts with the failure: its server never came into use. */
@Composable
internal fun changeTitle(change: TierChange, texts: JournalTexts): String =
    if (change.presented.entry.changeKind == TierChangeKind.SWITCH_FAILED) {
        stringResource(change.presented.entry.title)
    } else {
        timeAndServer(change, texts)
    }

/** Time and the server of the change, for example "21:47, Helsinki". */
@Composable
private fun timeAndServer(change: TierChange, texts: JournalTexts): String {
    val event = change.presented.event
    val time = when {
        event.time <= 0L -> stringResource(R.string.diag_date_unknown)
        DateUtils.isToday(event.time) -> texts.time.format(Date(event.time))
        else -> texts.dayAndTime.format(Date(event.time))
    }
    val target = resolveEventRoute(event, change.presented.entry, texts.names).target ?: return time
    return stringResource(R.string.event_when, time, formatProfileLabel(target))
}

@Composable
internal fun changeReason(change: TierChange, texts: JournalTexts): String {
    val event = change.presented.event
    val entry = change.presented.entry
    val group = texts.groups[event.groupId]?.takeIf { it.isNotBlank() }
    return when (entry.changeKind) {
        TierChangeKind.FAILOVER -> {
            val source = resolveEventRoute(event, entry, texts.names).source
            val parts = listOfNotNull(
                if (source is ProfileLabel.Named) stringResource(R.string.event_stopped, source.name)
                else stringResource(entry.title),
                group?.takeIf { change.changedGroup }?.let { stringResource(R.string.event_moved_to, it) },
                change.outageMs?.let {
                    stringResource(R.string.event_replaced_in, texts.units.duration((it + 999) / 1000))
                },
            )
            var text = parts.first()
            for (part in parts.drop(1)) text = stringResource(R.string.event_two_sentences, text, part)
            text
        }
        TierChangeKind.RECOVERY -> when {
            event.rank == 1 -> stringResource(R.string.event_main_back)
            group != null -> stringResource(R.string.event_group_back, group)
            else -> stringResource(entry.title)
        }
        TierChangeKind.SWITCH_FAILED -> timeAndServer(change, texts)
        else -> stringResource(entry.title)
    }
}

@Composable
private fun MissingChangePage(noResponse: Boolean, onBack: () -> Unit) {
    AdapteLazyPageScaffold(title = stringResource(R.string.event_page), onBackClick = onBack) {
        item(key = "waiting") {
            AdapteSettingGroup {
                row { shape ->
                    val message = if (noResponse) R.string.diag_no_reply else R.string.diag_awaiting_reply
                    AdapteInfoRow(title = stringResource(message), shape = shape)
                }
            }
        }
    }
}

/** Everything the journal knows about one change, then the checks that led to it. */
@Composable
private fun ChangePage(change: TierChange, texts: JournalTexts, onBack: () -> Unit) {
    val presented = change.presented
    val before = stringResource(R.string.event_before)
    AdapteLazyPageScaffold(title = stringResource(R.string.event_page), onBackClick = onBack) {
        item(key = "change") {
            val event = presented.event
            val entry = presented.entry
            val route = resolveEventRoute(event, entry, texts.names)
            val measurements = measurementLines(presented, texts)
            AdapteSettingGroup {
                row { shape ->
                    AdapteInfoRow(
                        title = stringResource(entry.title),
                        subtitle = eventTime(presented, texts),
                        shape = shape,
                    )
                }
                route.source?.let { source ->
                    row { shape ->
                        AdapteInfoRow(
                            title = stringResource(R.string.diag_from_server, formatProfileLabel(source)),
                            shape = shape,
                        )
                    }
                }
                route.target?.let { target ->
                    row { shape ->
                        AdapteInfoRow(
                            title = stringResource(R.string.diag_to_server, formatProfileLabel(target)),
                            subtitle = rankAndGroup(presented, texts),
                            shape = shape,
                        )
                    }
                }
                if (measurements.isNotEmpty()) {
                    row { shape ->
                        AdapteInfoRow(
                            title = measurements.first(),
                            subtitle = measurements.drop(1).joinToString("\n"),
                            shape = shape,
                        )
                    }
                }
            }
        }
        adapteRows(change.before, key = { it.key }, title = before) { item, shape ->
            JournalRow(item.presented, texts, shape)
        }
    }
}

/** What Auto is doing now and the whole journal of the session. */
@Composable
private fun ChecksPage(
    state: MainUiState,
    summary: TierSummary,
    journal: List<KeyedTierEvent>,
    texts: JournalTexts,
    onBack: () -> Unit,
) {
    val logTitle = stringResource(summary.logTitle)
    AdapteLazyPageScaffold(title = stringResource(R.string.event_checks_now), onBackClick = onBack) {
        item(key = "summary") {
            val lines = summaryLines(state, summary, texts)
            AdapteSettingGroup {
                row { shape ->
                    AdapteInfoRow(title = stringResource(summary.title), subtitle = lines.now, shape = shape)
                }
                lines.checks?.let { text ->
                    row { shape -> AdapteInfoRow(title = text.first, subtitle = text.second, shape = shape) }
                }
                lines.plan?.let { text ->
                    row { shape -> AdapteInfoRow(title = text.first, subtitle = text.second, shape = shape) }
                }
                if (summary.hasReply && journal.none { it.presented.event.kind.isAutoTierActivity() }) {
                    row { shape ->
                        val message = if (journal.isEmpty()) R.string.diag_empty_not_ok else R.string.diag_no_checks_yet
                        AdapteInfoRow(title = stringResource(message), shape = shape)
                    }
                }
            }
        }
        adapteRows(journal, key = { it.key }, title = logTitle) { item, shape ->
            JournalRow(item.presented, texts, shape)
        }
    }
}

private class SummaryLines(val now: String, val checks: Pair<String, String>?, val plan: Pair<String, String>?)

@Composable
private fun summaryLines(state: MainUiState, summary: TierSummary, texts: JournalTexts): SummaryLines {
    if (!state.isRunning) return SummaryLines(stringResource(R.string.diag_vpn_off_hint), null, null)
    val active = state.activeProfile
    val name = active?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.diag_unknown_profile)
    val tier = summary.tier?.let { stringResource(R.string.diag_current_tier, it) }
    val now = listOfNotNull(tier, name, active?.groupId?.let(texts.groups::get)).joinToString(" · ")
    if (!summary.showDetails) return SummaryLines(now, null, null)

    val coverage = summary.discovery
    val covered = when {
        coverage == null -> stringResource(R.string.diag_coverage_unknown)
        coverage.eligible == 0 -> stringResource(R.string.diag_no_alternatives)
        else -> stringResource(R.string.diag_coverage, coverage.checked, coverage.eligible)
    }
    val fresh = coverage?.takeIf { it.eligible > 0 }?.let {
        stringResource(R.string.diag_fresh_checks, it.freshOk, it.freshFailed)
    }
    val lastProbe = summary.probeAgeSeconds?.let {
        stringResource(R.string.diag_probe_age, texts.units.duration(it))
    } ?: stringResource(R.string.diag_no_probe)

    val plan = summary.plan?.let { plan ->
        val kind = stringResource(plan.kind)
        val estimate = if (plan.delaySeconds == 0L) {
            stringResource(R.string.diag_wake_due, kind)
        } else {
            stringResource(R.string.diag_wake_estimate, kind, texts.units.duration(plan.delaySeconds))
        }
        estimate to stringResource(plan.reason)
    }
    val recovery = summary.recoveryDelaySeconds?.let { delay ->
        val confirmations = if (summary.confirming) 1 else 0
        if (delay == 0L) stringResource(R.string.diag_recovery_due, confirmations)
        else stringResource(R.string.diag_recovery_threshold, texts.units.duration(delay), confirmations)
    }
    return SummaryLines(
        now = now,
        checks = covered to listOfNotNull(fresh, lastProbe).joinToString("\n"),
        plan = when {
            plan == null -> recovery?.let { it to "" }
            recovery == null -> plan
            else -> plan.first to plan.second + "\n" + recovery
        },
    )
}

/** One journal entry with everything it holds. */
@Composable
private fun JournalRow(presented: PresentedTierEvent, texts: JournalTexts, shape: Shape) {
    val event = presented.event
    val entry = presented.entry
    val route = resolveEventRoute(event, entry, texts.names)
    val title = stringResource(entry.title) + if (event.kind == TierEventKind.RECOVERY) " · 1/2" else ""
    val details = buildList {
        add(eventTime(presented, texts))
        entry.changeKind?.let { add(stringResource(it.reasonRes)) }
        if (entry.changeKind != null) {
            route.source?.let { add(stringResource(R.string.diag_from_server, formatProfileLabel(it))) }
            route.target?.let { add(stringResource(R.string.diag_to_server, formatProfileLabel(it))) }
            rankAndGroup(presented, texts)?.let(::add)
        } else {
            val place = listOfNotNull(rankAndGroup(presented, texts), route.target?.let { formatProfileLabel(it) })
            if (place.isNotEmpty()) add(place.joinToString(" · "))
        }
        addAll(measurementLines(presented, texts))
    }
    AdapteInfoRow(
        title = title,
        subtitle = details.joinToString("\n"),
        shape = shape,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    )
}

@Composable
internal fun eventTime(presented: PresentedTierEvent, texts: JournalTexts): String =
    if (presented.event.time > 0L) texts.exact.format(Date(presented.event.time))
    else stringResource(R.string.diag_date_unknown)

internal fun rankAndGroup(presented: PresentedTierEvent, texts: JournalTexts): String? = listOfNotNull(
    presented.event.rank.takeIf { it > 0 }?.let { "#$it" },
    texts.groups[presented.event.groupId]?.takeIf { it.isNotBlank() },
).joinToString(" · ").ifEmpty { null }

/** Durations of the event and its error, one line each. */
@Composable
internal fun measurementLines(presented: PresentedTierEvent, texts: JournalTexts): List<String> = buildList {
    presented.entry.lines.forEach { line ->
        val value = stringResource(R.string.server_test_delay_value, line.millis)
        val before = line.from?.let { stringResource(R.string.server_test_delay_value, it) + " → " }.orEmpty()
        // A probe has a single duration, and its label repeats the title of the row.
        add(if (line.label == presented.entry.title) before + value else stringResource(line.label) + ": " + before + value)
    }
    presented.networkToSwitchMs?.let { millis ->
        val seconds = NumberFormat.getNumberInstance(texts.locale).format(millis / 1000.0)
        add(stringResource(R.string.diag_network_to_switch, seconds))
    }
    when (presented.event.outcome) {
        ProbeOutcome.OK -> null
        ProbeOutcome.TIMEOUT -> stringResource(R.string.diag_timeout)
        ProbeOutcome.TLS -> stringResource(R.string.diag_error) + " · TLS"
        ProbeOutcome.SLOW -> stringResource(R.string.diag_slow)
        ProbeOutcome.ERROR -> stringResource(R.string.diag_error)
    }?.let(::add)
}

@Composable
internal fun formatProfileLabel(label: ProfileLabel): String = when (label) {
    is ProfileLabel.Named -> label.name
    ProfileLabel.Missing -> stringResource(R.string.diag_unknown_profile)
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
    // A number never stays on another line than its unit.
    return formatMeasures(*measures.toTypedArray()).replace(' ', '\u00A0')
}

private enum class ReportFilter(@param:StringRes val label: Int) {
    OK(R.string.diag_ok),
    FAILED(R.string.diag_error),
    UNTESTED(R.string.diag_unknown),
    TIMEOUT(R.string.diag_timeout);

    fun accepts(result: ProbeOutcome?): Boolean = when (this) {
        OK -> result == ProbeOutcome.OK
        FAILED -> result != null && result != ProbeOutcome.OK
        UNTESTED -> result == null
        TIMEOUT -> result == ProbeOutcome.TIMEOUT
    }

    fun count(report: ServerReport): Int = when (this) {
        OK -> report.passed
        FAILED -> report.failed
        UNTESTED -> report.missing
        TIMEOUT -> report.timeout
    }
}

/** The report about the latest server tests of one group. */
@Composable
private fun ServerTestsPage(vm: MainViewModel, state: MainUiState, onBack: () -> Unit) {
    val title = stringResource(R.string.diag_servers)
    val note = stringResource(R.string.diag_tests_note)
    val groups = state.groups.filter { it.id.isNotEmpty() }
    var selectedGroup by rememberSaveable { mutableStateOf(state.selectedGroupId) }
    val group = groups.find { it.id == selectedGroup } ?: groups.firstOrNull()
    if (group == null) {
        AdapteLazyPageScaffold(title = title, note = note, onBackClick = onBack) {
            item(key = "empty") {
                AdapteSettingGroup {
                    row { shape -> AdapteInfoRow(title = stringResource(R.string.diag_no_test_data), shape = shape) }
                }
            }
        }
        return
    }
    var choosingGroup by rememberSaveable { mutableStateOf(false) }
    var filterIndex by rememberSaveable(group.id) { mutableIntStateOf(-1) }
    val filter = ReportFilter.entries.getOrNull(filterIndex)
    val run by vm.reportRun.collectAsStateWithLifecycle()
    val request = remember(group.id, run, state.serversVersion) { vm.reportForGroup(group.id, run) }
    val testingGroup = state.isTesting && request != null
    var report by remember(group.id, request, state.serversVersion) { mutableStateOf(ServerReport(emptyList())) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(group.id, request, testingGroup, state.serversVersion, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                report = vm.readReport(group.id, request)
                if (testingGroup) delay(REPORT_POLL_MS)
            } while (testingGroup)
        }
    }
    val locale = currentLocale()
    val formatter = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    val summary = remember(report, request) { summarizeServerReport(report, request) }
    val rows = remember(report, filter, testingGroup) {
        val ordered = if (testingGroup) report.rows else report.byLatency()
        if (filter == null) ordered else ordered.filter { filter.accepts(it.result) }
    }

    AdapteLazyPageScaffold(title = title, note = note, onBackClick = onBack) {
        item(key = "report") {
            val source = reportSource(summary.source)
            AdapteSettingGroup {
                row { shape ->
                    if (groups.size > 1) {
                        AdapteNavRow(
                            title = group.remarks,
                            subtitle = source,
                            shape = shape,
                            onClick = { choosingGroup = true },
                        )
                    } else {
                        AdapteInfoRow(title = group.remarks, subtitle = source, shape = shape)
                    }
                }
                row { shape ->
                    AdapteInfoRow(
                        title = stringResource(R.string.diag_tested) + "  ${summary.testedCount} / ${summary.totalCount}",
                        subtitle = reportOrigin(summary, formatter),
                        shape = shape,
                    )
                }
            }
            if (testingGroup && summary.totalCount > 0) {
                LinearProgressIndicator(
                    progress = { summary.testedCount.toFloat() / summary.totalCount },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp),
                )
            }
        }
        item(key = "filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReportFilter.entries.forEach { option ->
                    if (option != ReportFilter.TIMEOUT || report.timeout > 0 || filter == option) {
                        FilterChip(
                            selected = filter == option,
                            onClick = { filterIndex = if (filter == option) -1 else option.ordinal },
                            label = { Text(stringResource(option.label) + "  " + option.count(report)) },
                        )
                    }
                }
            }
        }
        adapteRows(rows, key = { it.guid }) { row, shape ->
            val test = row.test
            val result = when (row.result) {
                null -> stringResource(R.string.diag_unknown)
                ProbeOutcome.OK -> stringResource(R.string.server_test_delay_value, test.testDelayMillis)
                ProbeOutcome.TIMEOUT -> stringResource(R.string.diag_timeout)
                else -> stringResource(R.string.diag_error)
            }
            val details = if (row.result == null) emptyList() else listOfNotNull(
                test.method?.trim()?.takeIf { it.isNotEmpty() },
                test.testedAt.takeIf { it > 0L }?.let { formatter.format(Date(it)) }
                    ?: stringResource(R.string.diag_date_unknown),
            )
            AdapteInfoRow(
                title = row.name,
                subtitle = (listOf(result) + details).joinToString(" · "),
                shape = shape,
                modifier = Modifier.semantics(mergeDescendants = true) {},
            )
        }
    }

    if (choosingGroup) {
        AdapteChoiceBottomSheet(
            title = stringResource(R.string.settings_root_subs),
            options = groups.map { SheetChoice(it.id, it.remarks) },
            selectedValue = group.id,
            onSelect = { selectedGroup = it; choosingGroup = false },
            onDismiss = { choosingGroup = false },
        )
    }
}

@Composable
private fun reportSource(source: ReportSourceKind): String = when (source) {
    ReportSourceKind.SAVED -> stringResource(R.string.diag_source_saved)
    ReportSourceKind.TEMPORARY -> stringResource(R.string.diag_source_temporary)
    ReportSourceKind.PARTIAL_SAVED ->
        stringResource(R.string.diag_source_saved) + " · " + stringResource(R.string.diag_source_partial)
    ReportSourceKind.PARTIAL_TEMPORARY ->
        stringResource(R.string.diag_source_temporary) + " · " + stringResource(R.string.diag_source_partial)
}

/** Methods and dates of the tests in the report. */
@Composable
private fun reportOrigin(summary: ReportSummary, formatter: DateFormat): String {
    if (summary.testedCount == 0) return stringResource(R.string.diag_no_test_data)
    val unknownMethod = stringResource(R.string.diag_method_unknown)
    val methods = if (summary.methods.isEmpty()) unknownMethod else {
        val known = stringResource(R.string.diag_method_value, summary.methods.joinToString(", "))
        if (summary.hasUnknownMethod) "$known · $unknownMethod" else known
    }
    val unknownDate = stringResource(R.string.diag_date_unknown)
    val latest = summary.latestTestedAt?.let { formatter.format(Date(it)) } ?: return "$methods\n$unknownDate"
    val earliest = summary.earliestTestedAt?.let { formatter.format(Date(it)) }
    val dates = if (earliest != null && earliest != latest) {
        stringResource(R.string.diag_date_range, earliest, latest)
    } else {
        stringResource(R.string.diag_date_value, latest)
    }
    return methods + "\n" + if (summary.hasUnknownDate) "$dates · $unknownDate" else dates
}

private const val HISTORY_POLL_MS = 2_000L
private const val REPORT_POLL_MS = 1_000L
