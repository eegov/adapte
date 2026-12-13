package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.*
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.vm.MainViewModel
import com.v2ray.ang.vm.ServerReport
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
internal fun DiagnosticsScreen(vm: MainViewModel, state: MainUiState, close: () -> Unit) {
    BackHandler(onBack = close)
    var tiers by rememberSaveable { mutableStateOf(false) }
    Scaffold(topBar = { AppTopBar(title = stringResource(R.string.diag_title), onBackClick = close) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row {
                Tab(!tiers, { tiers = false }, Modifier.weight(1f), text = { Text(stringResource(R.string.diag_servers)) })
                Tab(tiers, { tiers = true }, Modifier.weight(1f), text = { Text(stringResource(R.string.auto_tiers)) })
            }
            if (tiers) History(vm, state) else Report(vm, state)
        }
    }
}

@Composable
private fun Report(vm: MainViewModel, state: MainUiState) {
    val groups = state.groups.filter { it.id.isNotEmpty() }
    var selectedGroup by rememberSaveable { mutableStateOf(state.selectedGroupId) }
    val group = groups.find { it.id == selectedGroup } ?: groups.firstOrNull()
    if (group == null) {
        Text(stringResource(R.string.diag_servers) + " · 0", Modifier.padding(16.dp))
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
    val failed = stringResource(R.string.diag_error)
    val timeout = stringResource(R.string.diag_timeout)
    val unknown = stringResource(R.string.diag_unknown)
    val formatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            DiagnosticCard {
                Box {
                    TextButton(onClick = { menu = true }) { Text(group.remarks + " ▾") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        groups.forEach { option ->
                            DropdownMenuItem(text = { Text(option.remarks) }, onClick = { selectedGroup = option.id; menu = false })
                        }
                    }
                }
                if (request == null) Text(stringResource(R.string.diag_saved))
                if (request?.filtered == true) Text(stringResource(R.string.diag_filtered))
                val total = report.rows.size
                Text(stringResource(R.string.diag_tested) + "  ${total - report.missing} / $total",
                    style = MaterialTheme.typography.titleMedium)
                if (total > 0) LinearProgressIndicator(
                    progress = { (total - report.missing).toFloat() / total },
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
                            Text(if (filter == index + 1) "✓ $label" else label, Modifier.weight(1f))
                            Text(counts[index].toString())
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
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
                .semantics(mergeDescendants = true) {}) {
                Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val details = listOfNotNull(test.method, test.testedAt.takeIf { it > 0 }?.let { formatter.format(Date(it)) })
                Text((listOf(result) + details).joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    color = if (row.result == null || row.result == ProbeOutcome.OK)
                        MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun History(vm: MainViewModel, state: MainUiState) {
    val history by vm.tierHistory.collectAsStateWithLifecycle()
    var names by remember { mutableStateOf(emptyMap<String, String>()) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle, state.isRunning) {
        if (state.isRunning) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                vm.requestHistory()
                delay(2000)
            }
        }
    }
    val entries = remember(history.events) { history.events.map { it to presentTierEvent(it) } }
    LaunchedEffect(entries) {
        names = vm.eventNames(entries.flatMap { (event, entry) -> listOfNotNull(event.guid, entry.previous) }
            .filter { it.isNotBlank() }.toSet())
    }
    val time = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    // Group by wall-clock minute only. Each event owns its reason and measurements.
    val minutes = remember(entries) { entries.groupBy { it.first.time / 60_000 }.values.toList() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            DiagnosticCard {
                val active = state.activeProfile
                val group = state.groups.find { it.id.isNotEmpty() && it.id == active?.groupId }
                Text(if (active == null) stringResource(R.string.connection_not_connected)
                    else listOfNotNull(active.name, group?.remarks).joinToString(" · "),
                    style = MaterialTheme.typography.titleMedium)
                if (history.nextRecovery > 0) {
                    val at = System.currentTimeMillis() + history.nextRecovery - SystemClock.elapsedRealtime()
                    Text(stringResource(R.string.diag_recovery) + " ≥ " + time.format(Date(at)) +
                        if (history.confirming) " · 1/2" else " · 0/2")
                }
                if (history.events.isEmpty()) Text(stringResource(R.string.diag_empty))
            }
        }
        items(minutes) { events ->
            DiagnosticCard {
                events.forEach { (event, entry) ->
                    val single = entry.lines.singleOrNull()?.takeIf {
                        it.label == entry.title || (entry.title == R.string.diag_switch && it.label == R.string.diag_switch_time)
                    }
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(time.format(Date(event.time)), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val suffix = when {
                            single != null -> "  " + stringResource(R.string.server_test_delay_value, single.millis)
                            event.kind == TierEventKind.RECOVERY -> " · 1/2"
                            else -> ""
                        }
                        Text(stringResource(entry.title) + suffix, style = MaterialTheme.typography.titleSmall)
                        val details = listOfNotNull(
                            event.rank.takeIf { it > 0 }?.let { "#$it" },
                            state.groups.find { it.id == event.groupId && it.id.isNotEmpty() }?.remarks,
                            names[event.guid]?.let { name ->
                                entry.previous?.let(names::get)?.let { "$it → $name" } ?: name
                            }
                        ).filter { it.isNotBlank() }
                        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                        if (single == null) entry.lines.forEach { line ->
                            val before = line.from?.let { "$it → " }.orEmpty()
                            Text(stringResource(line.label) + "  " + before +
                                stringResource(R.string.server_test_delay_value, line.millis),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        val outcome = when (event.outcome) {
                            ProbeOutcome.OK -> null
                            ProbeOutcome.TIMEOUT -> stringResource(R.string.diag_timeout)
                            ProbeOutcome.TLS -> stringResource(R.string.diag_error) + " · TLS"
                            ProbeOutcome.SLOW -> stringResource(R.string.diag_slow)
                            ProbeOutcome.ERROR -> stringResource(R.string.diag_error)
                        }
                        if (outcome != null) Text(outcome, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticCard(content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content)
    }
}
