package com.v2ray.ang.service

import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.ActiveProbe
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCheckKind
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierNextCheck
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierWaitReason
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.RefreshBinding
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job

internal data class TierSignal(val network: Any?, val ready: Boolean, val handover: Long = 0, val pause: Long = 0)

internal enum class TierDownload(val url: String) {
    CLOUDFLARE("https://speed.cloudflare.com/__down?bytes=${AutoTierPolicy.SAMPLE_BYTES}"),
    GOOGLE("https://ajax.googleapis.com/ajax/libs/jqueryui/1.13.2/jquery-ui.min.js");

    fun other() = if (this == CLOUDFLARE) GOOGLE else CLOUDFLARE
}

internal data class TierSample(val elapsed: Long, val outcome: ProbeOutcome, val download: TierDownload? = null)

internal data class TierSnapshot(
    val run: Any,
    val active: String,
    val config: ProfileItem,
    val network: Any,
    val settings: AutoTierSettings,
    val groups: List<TierGroup>,
    val checkUrl: String,
    val manualSelection: Any? = null,
    val refresh: RefreshBinding? = null,
) {
    fun tierOf(guid: String, item: ProfileItem): Int? {
        val group = item.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        val index = groups.indexOfFirst { it.id == group && guid in it.profiles }
        return if (index >= 0) index + 1 else null
    }

    fun contains(guid: String, item: ProfileItem): Boolean {
        return tierOf(guid, item) != null
    }

    val activeProbe: ActiveProbe?
        get() = (run as? CoreServiceManager.RunningVpn)?.activeProbe

    fun probeMethod(guid: String, download: Boolean): ProbeMethod = when {
        !download -> ProbeMethod.CHECK
        guid == active && activeProbe != null -> ProbeMethod.DOWNLOAD_LOCAL_PROXY
        else -> ProbeMethod.DOWNLOAD_NATIVE
    }

    fun event(
        guid: String,
        kind: TierEventKind,
        ms: Long,
        outcome: ProbeOutcome,
        time: Long,
        decision: TierDecision? = null
    ): TierEvent {
        val rank = groups.indexOfFirst { guid in it.profiles }
        return TierEvent(
            kind = kind,
            time = time,
            guid = guid,
            groupId = groups.getOrNull(rank)?.id.orEmpty(),
            rank = rank + 1,
            elapsed = ms,
            outcome = outcome,
            decision = decision,
            method = when (kind) {
                TierEventKind.CHECK, TierEventKind.DOWNLOAD -> probeMethod(guid, kind == TierEventKind.DOWNLOAD).name
                else -> null
            }
        )
    }
}

/** Android side of the auto tier loop; the engine itself is pure so the loop runs on virtual time in tests. */
internal interface AutoTierEnv {
    fun snapshot(): TierSnapshot?
    fun eligible(guid: String): ProfileItem?
    suspend fun measure(
        workers: CoroutineScope, snapshot: TierSnapshot, guid: String, download: TierDownload?,
        onData: () -> Unit = {}
    ): TierSample
    fun rejectRefresh(refresh: RefreshBinding): Boolean
    fun switch(snapshot: TierSnapshot, target: String, candidate: ProfileItem, onRestored: () -> Unit, valid: () -> Boolean): Boolean
    fun canCommit(snapshot: TierSnapshot, target: String, candidate: ProfileItem): Boolean
    fun searching(active: Boolean)
    fun isTransientlyUnavailable(): Boolean = false
    fun delayTestUrl(): String = "https://www.gstatic.com/generate_204"
    fun inFlightNativeProbes(): Int = 0
    fun failed(guid: String?, e: Exception) {}
}

internal class AutoTierEngine(
    private val env: AutoTierEnv,
    private val journal: TierJournal,
    private val clock: () -> Long,
    private val wallClock: () -> Long,
    private val sleep: suspend (Long) -> Unit,
    internal val cache: TierProbeCache = TierProbeCache(),
    private val discovery: TierDiscoveryScheduler = TierDiscoveryScheduler(cache)
) {
    companion object {
        private const val DISCOVERY_MARGIN_MS = 500L
        private const val FIRST_BYTE_MS = 900L
        private const val BODY_IDLE_MS = 1_550L
        private const val RESERVE_HINT_TTL_MS = 10 * 60_000L
        private const val MAX_RESERVE_HINTS = 8
    }

    private var policy = AutoTierPolicy()
    private var policyCheckUrl: String? = null
    private var policySettings: AutoTierSettings? = null
    private var policyActive: String? = null
    private var policyConfig: ProfileItem? = null
    private var policyNetwork: Any? = null
    private var recoveringConfig: ProfileItem? = null

    private var previous: TierSnapshot? = null
    private var ranking = TierRanking()
    private var pendingRankingConfig: ProfileItem? = null
    private var cooldownUntil = 0L
    private var cooldownSelection: Any? = null

    private var lastReadyNetwork: Any? = null
    private var lastSignalReady: Boolean? = null
    private var lastSignalNetwork: Any? = null
    private var lastHandoverVersion: Long = Long.MIN_VALUE
    private var lastPauseVersion: Long? = null
    private var pendingFastRecoveryNetwork: Any? = null
    private var networkReadyAt: Long? = null
    private var nextFastReturnAt = 0L
    private var retryingHandoverSearch = false
    private var alternating = false
    private var candidateEndpoint = TierDownload.CLOUDFLARE
    private var retryDue: Long? = null
    // A core reload can temporarily hide the snapshot without changing the route or the candidate pool.
    private data class Rotation(
        val network: Any, val groups: List<TierGroup>, val active: String, val config: ProfileItem,
        val settings: AutoTierSettings, val checkUrl: String
    )
    private var rotation: Rotation? = null
    private val attempts = TierDownload.entries.associateWith { ConcurrentHashMap.newKeySet<String>() }
    private var googleCursor = AutoTierPolicy.Cursor()
    private var cloudflareCursor = policy.cursor
    private val retryAfter = ConcurrentHashMap<String, Long>()

    // Unlike probe measurements, these hints survive handovers within one VPN session.
    // Android Network identifies a live connection. A reconnect gets a new key, even on the same transport.
    private class ReserveHint(val guid: String, val config: ProfileItem, val appliedAt: Long)
    private val reserveHints = LinkedHashMap<Pair<Any, String>, ReserveHint>()

    suspend fun run(workers: CoroutineScope, signals: Flow<TierSignal>?) {
        try {
            if (signals == null) loop(workers) else monitor(workers, signals)
        } finally {
            journal.phase(TierPhase.UNKNOWN)
            reserveHints.clear()
        }
    }

    private suspend fun monitor(workers: CoroutineScope, signals: Flow<TierSignal>) {
        signals.distinctUntilChanged().collectLatest { signal ->
            journal.phase(if (signal.ready) TierPhase.UNKNOWN else TierPhase.OFFLINE)
            val cameOnline = signal.ready && signal.network != null
            val netChanged = cameOnline && lastReadyNetwork != null && signal.network != lastReadyNetwork
            val handoverChanged = cameOnline && signal.network == lastReadyNetwork &&
                lastHandoverVersion != Long.MIN_VALUE && signal.handover != lastHandoverVersion

            val shouldLogNetwork = lastSignalReady == null ||
                signal.ready != lastSignalReady ||
                (signal.ready && signal.network != lastSignalNetwork)
            if (shouldLogNetwork) {
                journal.add(TierEvent(if (signal.ready) TierEventKind.NETWORK else TierEventKind.OFFLINE, time = wallClock()))
            }

            if (lastPauseVersion != null && signal.pause != lastPauseVersion) {
                // A network change seen while pinned is old news on resume. Start with an ordinary check.
                pendingFastRecoveryNetwork = null
                networkReadyAt = null
            }
            lastPauseVersion = signal.pause

            if (!signal.ready) {
                if (networkReadyAt != null && policy.confirming) {
                    // Reacquiring the same physical network still needs two new successes.
                    pendingFastRecoveryNetwork = lastReadyNetwork
                }
                policy.invalidateRecovering(keepTimer = networkReadyAt == null)
                networkReadyAt = null
                recoveringConfig = null
                ranking = TierRanking()
                pendingRankingConfig = null
                journal.recovery(policy.nextRecovery, policy.confirming)
            } else if (netChanged) {
                val nextNet = checkNotNull(signal.network)
                lastReadyNetwork = nextNet
                pendingFastRecoveryNetwork = nextNet
                networkReadyAt = clock()
                cache.onNetworkChanged(nextNet)
                discovery.onNetworkChanged(nextNet)
                policy.armImmediateRecovery()
                recoveringConfig = null
                ranking = TierRanking()
                pendingRankingConfig = null
                cooldownUntil = 0L
                journal.recovery()
            } else if (cameOnline && lastReadyNetwork == null) {
                val initNet = checkNotNull(signal.network)
                lastReadyNetwork = initNet
                discovery.onNetworkChanged(initNet)
            } else if (handoverChanged) {
                ranking = TierRanking()
                pendingRankingConfig = null
                if (policy.confirming) {
                    // Pre-handover 1/2 confirmation cannot carry across a core reload; re-verify immediately.
                    recoveringConfig = null
                    pendingFastRecoveryNetwork = signal.network
                    policy.armImmediateRecovery()
                    journal.recovery()
                }
            }

            if (cameOnline && lastSignalReady == false && pendingFastRecoveryNetwork == signal.network) {
                networkReadyAt = clock()
            }
            lastSignalReady = signal.ready
            lastSignalNetwork = signal.network
            lastHandoverVersion = signal.handover

            if (signal.ready) {
                loop(workers)
            }
        }
    }

    private fun newPolicy(settings: AutoTierSettings?) = AutoTierPolicy(settings ?: AutoTierSettings()) {
        journal.phase(if (it) TierPhase.SEARCHING else TierPhase.EVALUATING)
        if (it) journal.add(TierEvent(TierEventKind.SEARCH, time = wallClock()))
        env.searching(it)
    }

    private fun resetPolicyState(settings: AutoTierSettings?, active: String?, config: ProfileItem?, network: Any?) {
        policy = newPolicy(settings)
        policySettings = settings
        policyActive = active
        policyConfig = config
        policyNetwork = network
        recoveringConfig = null
        ranking = TierRanking()
        pendingRankingConfig = null
    }

    private suspend fun loop(workers: CoroutineScope) {
        retryingHandoverSearch = false
        while (currentCoroutineContext().isActive) {
            var snapshot: TierSnapshot? = null
            var switched = false
            try {
                snapshot = env.snapshot()
                retryingHandoverSearch = retryingHandoverSearch && snapshot != null && snapshot == previous
                if (snapshot == null) {
                    journal.phase(TierPhase.UNKNOWN)
                    if (env.isTransientlyUnavailable()) {
                        sleep(minOf(policy.interval, 1_000L))
                        continue
                    }
                    reserveHints.clear()
                    if (previous != null || policyActive != null) {
                        resetPolicyState(null, null, null, null)
                        journal.recovery()
                        previous = null
                    }
                } else if (snapshot.refresh?.target != null) {
                    reloadUpdatedNode(snapshot, snapshot.refresh)
                    continue
                } else {
                    syncSnapshotState(snapshot)
                    journal.phase(TierPhase.EVALUATING, snapshot.tierOf(snapshot.active, snapshot.config))
                    switched = cycle(workers, snapshot)
                    if (!switched) journal.phase(TierPhase.WAITING)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: StaleProbe) {
                journal.phase(TierPhase.UNKNOWN)
                // Keep policy timers and pendingFastRecoveryNetwork; only drop unconfirmed in-flight state.
                previous = null
                continue
            } catch (e: Exception) {
                journal.phase(TierPhase.UNKNOWN)
                policy.invalidateRecovering(keepTimer = true)
                recoveringConfig = null
                journal.recovery(policy.nextRecovery, policy.confirming)
                env.failed(snapshot?.active, e)
                previous = null
                sleep(policy.errorDelay)
                continue
            }
            val now = clock()
            val policyWait = if (networkReadyAt != null && policy.confirming) {
                (policy.nextRecovery - now).coerceAtLeast(1L)
            } else policy.sleepInterval(now)
            val waitMs = when {
                snapshot != null && policy.inFailure && retryDue != null -> (checkNotNull(retryDue) - now).coerceAtLeast(0)
                ranking.needsConfirmation -> minOf(policyWait, TierRanking.CONFIRM_DELAY_MS)
                else -> policyWait
            }
            val pause = when {
                switched -> TierWaitReason.SWITCHED
                policy.confirming && networkReadyAt != null -> TierWaitReason.RECOVERY_CONFIRMATION
                policy.inFailure -> TierWaitReason.RETRY
                policy.confirming -> TierWaitReason.RECOVERY_CONFIRMATION
                policy.immediateRecoveryArmed -> TierWaitReason.RECOVERY_PENDING
                ranking.needsConfirmation -> TierWaitReason.RANKING_CONFIRMATION
                else -> null
            }
            if (snapshot != null && pause == null) {
                try {
                    idleWithDiscovery(workers, snapshot, waitMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: StaleProbe) {
                    journal.phase(TierPhase.UNKNOWN)
                    previous = null
                    continue
                } catch (e: Exception) {
                    env.failed(snapshot.active, e)
                    previous = null
                    sleep(policy.errorDelay)
                }
            } else {
                if (snapshot != null && pause != null) {
                    journal.waiting(TierNextCheck(TierCheckKind.ACTIVE_CYCLE, now + waitMs, pause))
                }
                sleep(waitMs)
            }
        }
    }

    /** Same-node updates also apply when pinned. Never repeatedly interrupt a restored tunnel. */
    private suspend fun reloadUpdatedNode(snapshot: TierSnapshot, refresh: RefreshBinding) {
        val target = checkNotNull(refresh.target)
        val item = env.eligible(target)
        if (item != null && applyUpdate(snapshot, refresh, target, item)) return
        journal.phase(TierPhase.WAITING)
        sleep(snapshot.settings.retrySeconds * 1_000L)
    }

    private suspend fun applyUpdate(snapshot: TierSnapshot, refresh: RefreshBinding, target: String, item: ProfileItem): Boolean {
        val context = currentCoroutineContext()
        var restored = false
        val switched = env.switch(snapshot, target, item, { restored = true }) {
            context.isActive && env.canCommit(snapshot, target, item)
        }
        if (switched) return true
        context.ensureActive()
        if (!restored && !stillCurrent(snapshot)) return false
        journal.add(snapshot.event(target, TierEventKind.SWITCH_FAILED, -1, ProbeOutcome.ERROR, wallClock()))
        if (restored) {
            journal.add(snapshot.event(snapshot.active, TierEventKind.ROLLBACK, -1, ProbeOutcome.OK, wallClock()))
        }
        return env.rejectRefresh(refresh)
    }

    private fun resetRotation() {
        candidateEndpoint = TierDownload.CLOUDFLARE
        alternating = false
        attempts.values.forEach { it.clear() }
        googleCursor = AutoTierPolicy.Cursor()
    }

    private fun syncSnapshotState(snapshot: TierSnapshot) {
        if (cooldownSelection !== snapshot.manualSelection) {
            cooldownSelection = snapshot.manualSelection
            cooldownUntil = 0L
        }
        val current = Rotation(snapshot.network, snapshot.groups, snapshot.active, snapshot.config, snapshot.settings, snapshot.checkUrl)
        if (rotation != current) {
            resetRotation()
            retryAfter.clear()
        }
        val networkSwitched = policyNetwork != null && policyNetwork != snapshot.network
        val checkChanged = policyCheckUrl != snapshot.checkUrl
        if (checkChanged || policySettings != snapshot.settings) {
            cache.clear()
            reserveHints.clear()
        } else {
            val now = clock()
            reserveHints.values.removeAll { hint ->
                now - hint.appliedAt >= RESERVE_HINT_TTL_MS ||
                    !snapshot.contains(hint.guid, hint.config) || env.eligible(hint.guid) != hint.config
            }
        }
        policyCheckUrl = snapshot.checkUrl
        val identityChanged = checkChanged || policySettings != snapshot.settings ||
            policyActive != snapshot.active ||
            policyConfig != snapshot.config ||
            policyNetwork != snapshot.network

        if (networkSwitched) {
            if (pendingFastRecoveryNetwork != snapshot.network) networkReadyAt = clock()
            lastReadyNetwork = snapshot.network
            pendingFastRecoveryNetwork = snapshot.network
            cache.onNetworkChanged(snapshot.network)
            discovery.onNetworkChanged(snapshot.network)
            resetPolicyState(snapshot.settings, snapshot.active, snapshot.config, snapshot.network)
            policy.armImmediateRecovery()
            cooldownUntil = 0L
            journal.recovery()
        } else if (identityChanged) {
            if (lastReadyNetwork == null) lastReadyNetwork = snapshot.network
            discovery.onNetworkChanged(snapshot.network)
            resetPolicyState(snapshot.settings, snapshot.active, snapshot.config, snapshot.network)
            if (pendingFastRecoveryNetwork == snapshot.network) {
                policy.armImmediateRecovery()
            }
            journal.recovery()
        } else {
            // Same network, active profile, config, and settings (e.g. reloadCore recreated RunningVpn or groups updated).
            val recGuid = policy.recoveringGuid
            if (recGuid != null) {
                val rank = snapshot.groups.indexOfFirst { snapshot.active in it.profiles }
                val inPreferred = rank > 0 && snapshot.groups.take(rank).any { recGuid in it.profiles }
                val staleHandover = networkReadyAt != null && previous != snapshot
                if (!inPreferred || staleHandover || env.eligible(recGuid) != recoveringConfig) {
                    // A changed session/profile must not inherit the short confirmation timer.
                    policy.invalidateRecovering(keepTimer = networkReadyAt == null)
                    recoveringConfig = null
                }
            }
            val pendingOpt = ranking.pending
            if (pendingOpt != null && env.eligible(pendingOpt) != pendingRankingConfig) {
                ranking = TierRanking()
                pendingRankingConfig = null
            }
            if (pendingFastRecoveryNetwork == snapshot.network && !policy.confirming && !policy.immediateRecoveryArmed) {
                policy.armImmediateRecovery()
            }
        }
        if (rotation == current) policy.cursor = cloudflareCursor
        cloudflareCursor = policy.cursor
        rotation = current
        previous = snapshot
    }

    private data class Candidate(val guid: String, val item: ProfileItem, val event: TierEvent)

    private fun rememberReserve(snapshot: TierSnapshot, rank: Int, guid: String, item: ProfileItem) {
        val key = snapshot.network to snapshot.groups[rank].id
        reserveHints.remove(key)
        reserveHints[key] = ReserveHint(guid, item.copy(), clock())
        if (reserveHints.size > MAX_RESERVE_HINTS) reserveHints.remove(reserveHints.keys.first())
    }

    // Only lookups and failures can overlap in sibling probes. Pruning and insertion run between batches.
    @Synchronized
    private fun forgetReserve(network: Any, guid: String) {
        reserveHints.entries.removeAll { it.key.first == network && it.value.guid == guid }
    }

    @Synchronized
    private fun reserveHint(snapshot: TierSnapshot, group: TierGroup): ReserveHint? {
        val key = snapshot.network to group.id
        val hint = reserveHints[key] ?: return null
        if (clock() - hint.appliedAt >= RESERVE_HINT_TTL_MS ||
            hint.guid !in group.profiles || env.eligible(hint.guid) != hint.config
        ) {
            reserveHints.remove(key)
            return null
        }
        return hint
    }

    private suspend fun handoverCandidate(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        groups: List<TierGroup>
    ): Candidate? {
        // Skip the extra downloads for a fast active profile and short network flaps.
        sleep(1_000L)
        if (!stillCurrent(snapshot)) throw StaleProbe()
        for (group in groups) {
            val hint = if (group.id != snapshot.groups.first().id) reserveHint(snapshot, group) else null
            val candidates = if (hint == null) group.profiles else listOf(hint.guid)
            for (guid in candidates) {
                if (guid == snapshot.active) continue
                val item = hint?.config ?: env.eligible(guid) ?: continue
                if (!snapshot.contains(guid, item)) continue
                val sample = probe(workers, snapshot, guid, TierDownload.CLOUDFLARE)
                val completedAt = clock()
                if (!stillCurrent(snapshot)) throw StaleProbe()
                if (env.eligible(guid) != item) {
                    forgetReserve(snapshot.network, guid)
                    return null
                }
                journal.probeCompleted(completedAt, sample.outcome)
                val event = snapshot.event(guid, TierEventKind.DOWNLOAD, sample.elapsed, sample.outcome, wallClock())
                return Candidate(guid, item, event)
            }
        }
        return null
    }

    private suspend fun checkHandover(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        events: ConcurrentLinkedQueue<TierEvent>,
        tested: MutableMap<String, ProfileItem>,
        testedDownloadMs: MutableMap<String, Long>
    ): HandoverResult = coroutineScope {
        val slots = AutoTierPolicy.MAX_CANDIDATES - env.inFlightNativeProbes() - 1
        val progress = DownloadProgress()
        val active = async {
            measure(workers, snapshot, snapshot.active, snapshot.config, true, onData = progress::received)
                .also {
                    events.add(it)
                    if (it.outcome != ProbeOutcome.OK) progress.finished.complete(Unit)
                }
        }
        val alternative = if (slots >= 2) async {
            handoverCandidate(workers, snapshot, snapshot.groups.take(1))
        } else null
        val reserve = if (slots >= 1) async {
            handoverCandidate(workers, snapshot, snapshot.groups.drop(1))
        } else null
        val confirmation = async {
            sleep(AutoTierPolicy.HANDOVER_CONFIRM_MS)
            if (!stillCurrent(snapshot)) throw StaleProbe()
            // A pending first download keeps its entire timeout. After an early error
            // give the retry the full budget too, so a recovering slow server can win.
            val request = if (active.isCompleted) snapshot else {
                snapshot.copy(settings = snapshot.settings.copy(timeoutSeconds = 1))
            }
            val result = env.measure(workers, request, snapshot.active, TierDownload.CLOUDFLARE, progress::received)
            val completedAt = clock()
            if (stillCurrent(snapshot) && env.eligible(snapshot.active) == snapshot.config) {
                journal.probeCompleted(completedAt, result.outcome)
            }
            events.add(snapshot.event(snapshot.active, TierEventKind.DOWNLOAD, result.elapsed, result.outcome, wallClock()))
            result.outcome == ProbeOutcome.OK
        }
        val google = if (snapshot.activeProbe == null) null else async {
            progress.tryGoogle(workers, snapshot)
        }
        try {
            if (active.await().outcome == ProbeOutcome.OK || confirmation.await()) {
                return@coroutineScope HandoverResult(healthy = true)
            }
            val ready = listOfNotNull(alternative, reserve).filter { it.isCompleted }
            val saved = when {
                google == null -> null
                google.isCompleted -> google.await()
                progress.googleReceiving -> withinOrNull(1_000L, sleep) { google.await() }
                else -> null
            }
            if (saved != null) {
                events.add(recordSample(snapshot, snapshot.active, snapshot.config, true, saved))
                return@coroutineScope HandoverResult(healthy = true)
            }
            if (!stillCurrent(snapshot)) throw StaleProbe()
            // Prefer a ready primary peer, but never block a usable reserve on a slower peer.
            for (task in ready) {
                val checked = task.await() ?: continue
                if (env.eligible(checked.guid) != checked.item) {
                    forgetReserve(snapshot.network, checked.guid)
                    continue
                }
                events.add(checked.event)
                if (checked.event.outcome != ProbeOutcome.OK) continue
                tested[checked.guid] = checked.item
                testedDownloadMs[checked.guid] = checked.event.elapsed
                return@coroutineScope HandoverResult(healthy = false, target = checked.guid)
            }
            HandoverResult(healthy = false)
        } finally {
            google?.cancel()
            confirmation.cancel()
            alternative?.cancel()
            reserve?.cancel()
        }
    }

    private suspend fun cycle(workers: CoroutineScope, snapshot: TierSnapshot): Boolean {
        retryDue = null
        val tested = ConcurrentHashMap<String, ProfileItem>()
        val testedDownloadMs = ConcurrentHashMap<String, Long>()
        val recoveryCheckMs = ConcurrentHashMap<String, Long>()
        val candidateVersions = ConcurrentHashMap<String, ProfileItem>()
        val events = ConcurrentLinkedQueue<TierEvent>()
        val confirming = policy.confirming
        var rescuedByGoogle = false
        var publishedFailure: TierEvent? = null
        // The backup and preferred checks can now finish in either order.
        fun activeCheckMs(): Long? {
            val check = events.firstOrNull { it.guid == snapshot.active && it.kind == TierEventKind.CHECK } ?: return null
            return if (check.outcome == ProbeOutcome.OK) check.elapsed else if (rescuedByGoogle) null else -1L
        }

        val recBefore = policy.recoveringGuid
        if (recBefore != null && env.eligible(recBefore) != recoveringConfig) {
            policy.invalidateRecovering(keepTimer = networkReadyAt == null)
            recoveringConfig = null
        }

        val checkCond = checkCondition(snapshot)
        val fastHandover = networkReadyAt != null && pendingFastRecoveryNetwork == snapshot.network
        val fastRecoveryAt = networkReadyAt?.takeIf { (fastHandover || policy.confirming) && clock() >= nextFastReturnAt }
        fun finishFastRecovery() {
            if (pendingFastRecoveryNetwork == snapshot.network) pendingFastRecoveryNetwork = null
            if (!policy.confirming || fastRecoveryAt == null) networkReadyAt = null
        }

        val handover = if (snapshot.refresh == null && fastHandover && snapshot.groups.size > 1 &&
            snapshot.active in snapshot.groups.first().profiles
        ) {
            checkHandover(workers, snapshot, events, tested, testedDownloadMs).also {
                if (!stillCurrent(snapshot)) throw StaleProbe()
            }
        } else null
        val batchEndpoint = candidateEndpoint
        val attempted = attempts.getValue(batchEndpoint)
        val policyOutcome = policy.evaluateDecision(
            active = snapshot.active,
            groups = snapshot.groups,
            now = clock(),
            clock = clock,
            preferredFirst = { _, candidates, purpose ->
                val activeMs = activeCheckMs()
                val maxMs = if (purpose == ProbePurpose.RECOVERY_SEARCH && (activeMs == null || activeMs in 0L..1_499L)) {
                    AutoTierPolicy.RECOVERY_MAX_CHECK_MS - 1L
                } else {
                    Long.MAX_VALUE
                }
                cache.preferredCandidates(candidates, snapshot.network, env::eligible, checkCond, clock(), maxCheckMs = maxMs)
            },
            handover = handover,
            displaced = snapshot.refresh != null,
            fastRecoveryAt = fastRecoveryAt,
            attempted = if (batchEndpoint == TierDownload.GOOGLE) attempted else emptySet(),
            failoverCursor = if (batchEndpoint == TierDownload.GOOGLE) googleCursor else policy.cursor,
            rescue = {
                if (snapshot.activeProbe == null) return@evaluateDecision false
                val due = clock() + policy.errorDelay
                if (!stillCurrent(snapshot)) throw StaleProbe()
                // A core reload can cancel the wait. Keep the failed check and consume this handover first.
                finishFastRecovery()
                publishedFailure = events.firstOrNull { it.guid == snapshot.active }?.also(journal::add)
                retryDue = due
                val saved = withinOrNull((due - clock()).coerceAtLeast(0), sleep) { googleSample(workers, snapshot) }
                if (!stillCurrent(snapshot)) {
                    sleep((due - clock()).coerceAtLeast(0))
                    throw StaleProbe()
                }
                if (saved != null) {
                    events.add(recordSample(snapshot, snapshot.active, snapshot.config, true, saved))
                    rescuedByGoogle = true
                }
                rescuedByGoogle
            }
        ) { guid, download, purpose ->
            if (!stillCurrent(snapshot)) throw StaleProbe()
            val item = env.eligible(guid)
            if (item == null || !snapshot.contains(guid, item)) {
                if (purpose == ProbePurpose.FAILOVER) attempted.add(guid)
                return@evaluateDecision false
            }
            when (purpose) {
                ProbePurpose.ACTIVE -> {
                    val result = measure(workers, snapshot, guid, item, download)
                    events.add(result)
                    result.outcome == ProbeOutcome.OK
                }

                ProbePurpose.RECOVERY_SEARCH, ProbePurpose.RECOVERY_CONFIRM -> {
                    if (purpose == ProbePurpose.RECOVERY_CONFIRM && item != recoveringConfig) {
                        return@evaluateDecision false
                    }
                    val check = measure(workers, snapshot, guid, item, false)
                    events.add(check)
                    if (!stillCurrent(snapshot)) throw StaleProbe()
                    if (check.outcome != ProbeOutcome.OK ||
                        !AutoTierPolicy.recoveryLatencyAcceptable(check.elapsed, activeCheckMs()) ||
                        env.eligible(guid) != item
                    ) {
                        return@evaluateDecision false
                    }
                    recoveryCheckMs[guid] = check.elapsed
                    val result = measure(workers, snapshot, guid, item, true)
                    events.add(result)
                    if (!stillCurrent(snapshot)) throw StaleProbe()
                    val passed = result.outcome == ProbeOutcome.OK && env.eligible(guid) == item
                    if (passed) {
                        tested[guid] = item
                        testedDownloadMs[guid] = result.elapsed
                        candidateVersions[guid] = item
                    }
                    passed
                }

                ProbePurpose.FAILOVER -> {
                    val result = measure(workers, snapshot, guid, item, true, batchEndpoint)
                    events.add(result)
                    if (!stillCurrent(snapshot)) throw StaleProbe()
                    attempted.add(guid)
                    val passed = result.outcome == ProbeOutcome.OK && env.eligible(guid) == item
                    if (passed) {
                        tested[guid] = item
                        testedDownloadMs[guid] = result.elapsed
                    }
                    passed
                }
            }
        }
        if (!stillCurrent(snapshot)) throw StaleProbe()

        if (policyOutcome != null || !policy.inFailure) {
            resetRotation()
        } else if (policy.searchingReserve) {
            if (snapshot.groups.all { group ->
                    group.profiles.all { id ->
                        id == snapshot.active || id in attempted || env.eligible(id)?.let { snapshot.contains(id, it) } != true
                    }
                }) {
                alternating = true
                attempted.clear()
            }
            if (alternating) candidateEndpoint = batchEndpoint.other()
        }

        // Carry only the cause of an uninterrupted outage across missed batches.
        // The parallel handover probes still run just once.
        val handoverFailure = policy.inFailure && (handover != null || retryingHandoverSearch)
        retryingHandoverSearch = handoverFailure && policyOutcome == null
        finishFastRecovery()
        val recAfter = policy.recoveringGuid
        recoveringConfig = if (recAfter != null) {
            candidateVersions[recAfter] ?: recoveringConfig
        } else {
            null
        }

        var chosen: String? = policyOutcome?.target
        var optimizing = false
        var decision: TierDecision? = policyOutcome?.let { outcome ->
            TierDecision(
                previousGuid = snapshot.active,
                previousCheckMs = activeCheckMs()?.takeIf { it >= 0L },
                candidateCheckMs = if (outcome.recovery) recoveryCheckMs[outcome.target] else null,
                candidateDownloadMs = testedDownloadMs[outcome.target],
                recovery = outcome.recovery,
                afterRefresh = snapshot.refresh != null,
            )
        }

        val current = events.firstOrNull { it.guid == snapshot.active }
        val now = clock()
        if (current == null ||
            policy.inFailure ||
            current.outcome != ProbeOutcome.OK ||
            confirming ||
            policy.confirming ||
            policy.immediateRecoveryArmed ||
            chosen != null
        ) {
            ranking = TierRanking()
            pendingRankingConfig = null
        } else if (now >= cooldownUntil) {
            val active = snapshot.active
            val group = snapshot.groups.first { active in it.profiles }
            val backups = snapshot.groups.dropWhile { it != group }.drop(1)
            val pending = ranking.pending
            if (pending != null && pendingRankingConfig != env.eligible(pending)) {
                ranking = TierRanking()
                pendingRankingConfig = null
            }
            val checked = ConcurrentHashMap<String, ProfileItem>()
            val delay = current.elapsed.takeIf { current.kind == TierEventKind.CHECK }
            val limit = snapshot.settings.timeoutSeconds * 1000L
            val rankingOutcome = withinOrNull(3 * limit + 1000L, sleep) {
                ranking.chooseDecision(
                    active = active,
                    profiles = group.profiles,
                    now = now,
                    activeDelay = delay,
                    backups = backups,
                    preferredLocal = { candidates ->
                        cache.preferredCandidates(
                            candidates, snapshot.network, env::eligible, checkCond, clock(),
                            maxCheckMs = TierRanking.FAST_CANDIDATE_MAX_MS
                        )
                    },
                    preferredBackup = { candidates ->
                        cache.preferredCandidates(
                            candidates, snapshot.network, env::eligible, checkCond, clock(),
                            maxCheckMs = TierRanking.FAST_CANDIDATE_MAX_MS
                        )
                    }
                ) { id, download ->
                    if (!stillCurrent(snapshot)) throw StaleProbe()
                    val item = env.eligible(id) ?: return@chooseDecision -1L
                    if (!snapshot.contains(id, item)) return@chooseDecision -1L
                    if (id == pending && item != pendingRankingConfig) return@chooseDecision -1L
                    if (download && checked[id] != item) return@chooseDecision -1L
                    val result = measure(workers, snapshot, id, item, download)
                    events.add(result)
                    if (!stillCurrent(snapshot)) throw StaleProbe()
                    if (result.outcome != ProbeOutcome.OK || env.eligible(id) != item) return@chooseDecision -1L
                    if (download) {
                        tested[id] = item
                        testedDownloadMs[id] = result.elapsed
                    } else {
                        checked[id] = item
                    }
                    result.elapsed
                }
            }
            pendingRankingConfig = ranking.pending?.let { checked[it] }
            if (!stillCurrent(snapshot)) throw StaleProbe()
            if (rankingOutcome != null) {
                optimizing = true
                chosen = rankingOutcome.target
                decision = TierDecision(
                    previousGuid = snapshot.active,
                    previousCheckMs = rankingOutcome.activeCheckMs,
                    candidateCheckMs = rankingOutcome.candidateCheckMs,
                    candidateDownloadMs = rankingOutcome.candidateDownloadMs,
                    recovery = false
                )
            }
        }

        events.forEach { if (it !== publishedFailure) journal.add(it) }
        journal.recovery(policy.nextRecovery, policy.confirming)
        if (policy.confirming && !confirming) {
            journal.add(TierEvent(TierEventKind.RECOVERY, time = wallClock()))
        }

        val target = chosen ?: return false
        val job = currentCoroutineContext()
        val candidate = checkNotNull(tested[target])
        val started = clock()
        var restored = false
        // A failed or interrupted application must not keep an older hint for this target.
        forgetReserve(snapshot.network, target)
        journal.phase(TierPhase.SWITCHING)
        val switched = env.switch(snapshot, target, candidate, { restored = true }) {
            job.isActive && env.canCommit(snapshot, target, candidate)
        }
        if (switched || restored || stillCurrent(snapshot)) {
            val kind = when {
                !switched -> TierEventKind.SWITCH_FAILED
                optimizing -> TierEventKind.FASTER
                else -> TierEventKind.SWITCH
            }
            journal.add(
                snapshot.event(
                    guid = target,
                    kind = kind,
                    ms = clock() - started,
                    outcome = if (switched) ProbeOutcome.OK else ProbeOutcome.ERROR,
                    time = wallClock(),
                    decision = decision
                )
            )
            if (restored) {
                journal.add(snapshot.event(snapshot.active, TierEventKind.ROLLBACK, -1, ProbeOutcome.OK, wallClock()))
            }
            if (!switched) journal.phase(TierPhase.WAITING, snapshot.tierOf(snapshot.active, snapshot.config))
        }
        job.ensureActive()
        if (switched) {
            val oldRank = snapshot.groups.indexOfFirst { snapshot.active in it.profiles }
            val newRank = snapshot.groups.indexOfFirst { target in it.profiles }
            if (newRank > 0) rememberReserve(snapshot, newRank, target, candidate)
            val nextPolicy = newPolicy(snapshot.settings)
            if (optimizing && oldRank > 0 && newRank == oldRank) {
                nextPolicy.preserveRecoveryFrom(policy)
            }
            if (decision?.recovery == true) {
                nextFastReturnAt = clock() + snapshot.settings.recoverySeconds * 1000L
            } else if (handoverFailure && newRank > oldRank) {
                // A failed probe on a new upstream says nothing about the previous one.
                // Guard an immediate reversal, keeping the full holdoff for same-network failures.
                nextFastReturnAt = minOf(nextFastReturnAt, clock() + AutoTierPolicy.HANDOVER_CONFIRM_MS)
            }
            cooldownUntil = clock() + 120_000L
            policy = nextPolicy
            policySettings = snapshot.settings
            policyActive = target
            policyConfig = candidate
            policyNetwork = snapshot.network
            recoveringConfig = null
            ranking = TierRanking()
            pendingRankingConfig = null
            journal.recovery(policy.nextRecovery, policy.confirming)
            journal.phase(TierPhase.WAITING, snapshot.tierOf(target, candidate))
            previous = null
        }
        return switched
    }

    private suspend fun idleWithDiscovery(workers: CoroutineScope, snapshot: TierSnapshot, waitMs: Long) {
        val wakeAt = clock() + waitMs
        val tier = snapshot.tierOf(snapshot.active, snapshot.config)
        val group = tier?.let { snapshot.groups[it - 1] }
        val members = group?.profiles.orEmpty().toHashSet()
        val retained = cache.discoveredProfiles()
        val candidates = mutableMapOf<String, ProfileItem?>()
        val checkCond = checkCondition(snapshot)
        fun publishCoverage() {
            if (tier != null) journal.coverage(cache.discoveryWindow(candidates, snapshot.network, checkCond))
        }

        fun observe(guid: String, publish: Boolean = true): ProfileItem? {
            val item = env.eligible(guid)
            if (guid !in members) return item
            synchronized(candidates) {
                val count = candidates.size
                val previous = candidates[guid]
                if (item == null || item.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID } != group?.id) {
                    candidates.remove(guid)
                } else {
                    val known = previous ?: retained[guid]
                    candidates[guid] = known?.takeIf { it == item }
                }
                if (publish && (count != candidates.size || previous !== candidates[guid])) publishCoverage()
            }
            return item
        }

        val pool = snapshot.groups
            .asSequence()
            .flatMap { it.profiles.asSequence() }
            .filter { it != snapshot.active }
            .distinct()
            .filter { observe(it, publish = false) != null }
            .toList()
        publishCoverage()
        if (pool.isEmpty()) {
            journal.waiting(TierNextCheck(TierCheckKind.ACTIVE_CYCLE, clock() + waitMs, TierWaitReason.NO_CANDIDATES))
            sleep(waitMs)
            return
        }
        while (currentCoroutineContext().isActive) {
            val now = clock()
            val remaining = wakeAt - now
            if (remaining <= 0L) break
            if (!stillCurrent(snapshot)) throw StaleProbe()

            val freeSlots = (AutoTierPolicy.MAX_CANDIDATES - 1 - env.inFlightNativeProbes()).coerceAtLeast(0)
            if (freeSlots == 0) {
                journal.waiting(TierNextCheck(TierCheckKind.ACTIVE_CYCLE, wakeAt, TierWaitReason.SLOTS_BUSY))
                sleep(minOf(1_000L, remaining))
                continue
            }

            val batch = if (remaining > DISCOVERY_MARGIN_MS) {
                discovery.nextBatch(pool, snapshot.network, { observe(it) }, checkCond, now, freeSlots)
            } else {
                null
            }

            if (batch != null) {
                val budgetMs = minOf(snapshot.settings.timeoutSeconds * 1000L + 500L, remaining)
                journal.phase(TierPhase.DISCOVERING)
                withinOrNull(budgetMs, sleep) {
                    coroutineScope {
                        batch.guids.map { guid ->
                            async {
                                val item = observe(guid) ?: return@async
                                if (!snapshot.contains(guid, item) || !stillCurrent(snapshot)) return@async
                                val sample = probe(workers, snapshot, guid, null)
                                val completedAt = clock()
                                currentCoroutineContext().ensureActive()
                                if (stillCurrent(snapshot) && observe(guid) == item) {
                                    journal.probeCompleted(completedAt, sample.outcome)
                                    cache.record(
                                        guid = guid,
                                        network = snapshot.network,
                                        profile = item,
                                        method = ProbeMethod.CHECK,
                                        condition = checkCond,
                                        elapsedMs = sample.elapsed,
                                        outcome = sample.outcome,
                                        now = clock(),
                                        background = true
                                    )
                                    synchronized(candidates) {
                                        if (guid in candidates) candidates[guid] = item
                                        publishCoverage()
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
                discovery.recordBatchCompleted(batch, clock())
                journal.phase(TierPhase.WAITING)
            } else {
                val next = discovery.nextWake(pool, snapshot.network, { observe(it) }, checkCond, now)
                val background = next != null && next.at < wakeAt - DISCOVERY_MARGIN_MS
                val target = if (background) next.at else wakeAt
                val step = minOf((target - now).coerceAtLeast(1L), remaining)
                val reason = when {
                    next == null -> TierWaitReason.NO_CANDIDATES
                    !background && next.at < wakeAt -> TierWaitReason.CYCLE_MARGIN
                    else -> next.reason
                }
                val kind = if (background) TierCheckKind.DISCOVERY else TierCheckKind.ACTIVE_CYCLE
                journal.waiting(TierNextCheck(kind, now + step, reason))
                sleep(step)
            }
        }
    }

    private class StaleProbe : Exception()

    private fun checkCondition(snapshot: TierSnapshot): ProbeCondition =
        ProbeCondition(url = snapshot.checkUrl, timeoutSeconds = snapshot.settings.timeoutSeconds, minKibPerSecond = 0)

    private fun downloadCondition(snapshot: TierSnapshot, download: TierDownload): ProbeCondition =
        ProbeCondition(
            url = download.url,
            timeoutSeconds = snapshot.settings.timeoutSeconds,
            minKibPerSecond = snapshot.settings.minKibPerSecond
        )

    private suspend fun stillCurrent(expected: TierSnapshot): Boolean {
        currentCoroutineContext().ensureActive()
        return env.snapshot() == expected
    }

    private suspend fun probe(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        download: TierDownload?,
        onData: () -> Unit = {}
    ): TierSample {
        val retryAt = retryAfter[guid]
        if (retryAt != null) {
            if (clock() < retryAt) return TierSample(-1L, ProbeOutcome.ERROR, download)
            retryAfter.remove(guid, retryAt)
        }
        val sample = try {
            env.measure(workers, snapshot, guid, download, onData)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StaleProbe) {
            throw e
        } catch (e: Exception) {
            forgetReserve(snapshot.network, guid)
            if (guid == snapshot.active) throw e
            env.failed(guid, e)
            retryAfter[guid] = clock() + policy.errorDelay
            return TierSample(-1L, ProbeOutcome.ERROR, download)
        }
        if (sample.outcome != ProbeOutcome.OK) forgetReserve(snapshot.network, guid)
        return sample
    }

    private suspend fun googleSample(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        onData: () -> Unit = {}
    ): TierSample? = try {
        env.measure(workers, snapshot, snapshot.active, TierDownload.GOOGLE, onData)
            .takeIf { it.outcome == ProbeOutcome.OK }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        env.failed(snapshot.active, e)
        null
    }

    private inner class DownloadProgress {
        val finished = CompletableDeferred<Unit>()
        private val lastData = AtomicLong(-1L)
        private val other = AtomicReference<Job?>()
        @Volatile var googleReceiving = false
            private set

        fun received() {
            lastData.set(clock())
            other.getAndSet(null)?.cancel()
            googleReceiving = false
        }

        suspend fun tryGoogle(workers: CoroutineScope, snapshot: TierSnapshot): TierSample? {
            withinOrNull(FIRST_BYTE_MS, sleep) { finished.await() }
            while (true) {
                val last = lastData.get()
                val remaining = last + BODY_IDLE_MS - clock()
                if (last >= 0 && remaining > 0) {
                    sleep(remaining)
                    continue
                }
                if (!stillCurrent(snapshot)) return null
                val result = try {
                    coroutineScope {
                        val job = coroutineContext.job
                        other.set(job)
                        try {
                            if (lastData.get() != last) null
                            else googleSample(workers, snapshot) { googleReceiving = true }
                        } finally {
                            other.compareAndSet(job, null)
                        }
                    }
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
                if (result != null || lastData.get() == last) return result
            }
        }
    }

    private suspend fun measure(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        item: ProfileItem,
        download: Boolean,
        address: TierDownload = TierDownload.CLOUDFLARE,
        onData: () -> Unit = {}
    ): TierEvent {
        currentCoroutineContext().ensureActive()
        val sample = probe(workers, snapshot, guid, address.takeIf { download }, onData)
        return recordSample(snapshot, guid, item, download, sample)
    }

    private suspend fun recordSample(
        snapshot: TierSnapshot, guid: String, item: ProfileItem, download: Boolean, sample: TierSample
    ): TierEvent {
        val completedAt = clock()
        currentCoroutineContext().ensureActive()
        if (stillCurrent(snapshot) && env.eligible(guid) == item) {
            journal.probeCompleted(completedAt, sample.outcome)
            cache.record(
                guid = guid,
                network = snapshot.network,
                profile = item,
                method = snapshot.probeMethod(guid, download),
                condition = sample.download?.let { downloadCondition(snapshot, it) } ?: checkCondition(snapshot),
                elapsedMs = sample.elapsed,
                outcome = sample.outcome,
                now = clock()
            )
        }
        val kind = if (download) TierEventKind.DOWNLOAD else TierEventKind.CHECK
        return snapshot.event(guid, kind, sample.elapsed, sample.outcome, wallClock())
    }
}
