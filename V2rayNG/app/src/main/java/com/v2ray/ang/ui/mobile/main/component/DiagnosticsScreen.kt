package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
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
import kotlinx.coroutines.launch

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
    var selected by rememberSaveable { mutableStateOf(state.selectedGroupId) }
    val group = groups.find { it.id == selected } ?: groups.firstOrNull()
    if (group == null) {
        Text(stringResource(R.string.diag_servers) + " · 0", Modifier.padding(16.dp))
        return
    }
    var menu by remember { mutableStateOf(false) }
    var tcp by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable(group.id) { mutableIntStateOf(0) }
    val run by vm.reportRun.collectAsStateWithLifecycle()
    val request = run?.takeIf { it.groupId == group.id }?.id
    var report by remember(group.id, request) { mutableStateOf(ServerReport(emptyList())) }
    var revision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(group.id, request, state.isTesting, revision, lifecycle) {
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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        item {
            Box {
                TextButton(onClick = { menu = true }) { Text(group.remarks + " ▾") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    groups.forEach { option ->
                        DropdownMenuItem(text = { Text(option.remarks) }, onClick = { selected = option.id; menu = false })
                    }
                }
            }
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
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (filter == index + 1) "✓ $label" else label, Modifier.weight(1f))
                        Text(counts[index].toString())
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(tcp, enabled = !state.isTesting, role = Role.Switch) { tcp = it },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.title_ping_all_server), Modifier.weight(1f))
                Switch(checked = tcp, onCheckedChange = null, enabled = !state.isTesting)
            }
            Button(
                onClick = {
                    filter = 0
                    vm.testReport(group.id, tcp, report.rows.map { it.guid })
                },
                enabled = !state.isTesting && total > 0,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(if (state.isTesting) R.string.connection_test_testing
                    else if (tcp) R.string.title_ping_all_server else R.string.title_real_ping_all_server))
            }
            TextButton(
                onClick = { scope.launch { vm.sortReport(group.id, report); revision++ } },
                enabled = !state.isTesting && report.passed > 0,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.title_sort_by_test_results)) }
        }
        items(rows, key = { it.guid }) { row ->
            val test = row.test
            val result = when (row.result) {
                null -> unknown
                ProbeOutcome.OK -> stringResource(R.string.server_test_delay_value, test.testDelayMillis)
                ProbeOutcome.TIMEOUT -> timeout
                else -> failed
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (test.testedAt > 0) Text(test.method.orEmpty() + " · " + formatter.format(Date(test.testedAt)),
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(result, color = if (row.result == null || row.result == ProbeOutcome.OK)
                    MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            }
            HorizontalDivider()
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
    LaunchedEffect(history.version) {
        names = vm.eventNames(history.events.map { it.guid }.filter { it.isNotBlank() }.toSet())
    }
    val time = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item {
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
        items(history.events) { event ->
            val label = when (event.kind) {
                TierEventKind.NETWORK -> R.string.diag_network
                TierEventKind.OFFLINE -> R.string.diag_offline
                TierEventKind.SEARCH -> R.string.auto_tier_searching
                TierEventKind.CHECK -> R.string.connection_test_pending
                TierEventKind.DOWNLOAD -> R.string.diag_download
                TierEventKind.FASTER -> R.string.tier_faster
                TierEventKind.SWITCH -> R.string.diag_switch
                TierEventKind.SWITCH_FAILED -> R.string.diag_failed
                TierEventKind.ROLLBACK -> R.string.diag_restored
                TierEventKind.RECOVERY -> R.string.diag_recovery
            }
            val outcome = when (event.outcome) {
                ProbeOutcome.OK -> ""
                ProbeOutcome.TIMEOUT -> stringResource(R.string.diag_timeout)
                ProbeOutcome.TLS -> "TLS"
                ProbeOutcome.SLOW -> stringResource(R.string.diag_slow)
                ProbeOutcome.ERROR -> stringResource(R.string.diag_error)
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text(time.format(Date(event.time)) + "   " + stringResource(label),
                    style = MaterialTheme.typography.titleSmall)
                val details = listOfNotNull(
                    event.rank.takeIf { it > 0 }?.let { "#$it" },
                    state.groups.find { it.id == event.groupId && it.id.isNotEmpty() }?.remarks,
                    names[event.guid], outcome,
                    if (event.elapsed >= 0) stringResource(R.string.server_test_delay_value, event.elapsed) else null
                ).filter { it.isNotBlank() }
                if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            }
            HorizontalDivider()
        }
    }
}
