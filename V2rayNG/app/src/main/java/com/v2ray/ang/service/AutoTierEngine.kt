package com.v2ray.ang.service

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.AutoTierSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive

internal data class TierSignal(val network: Any?, val ready: Boolean, val handover: Long = 0)

internal data class TierSample(val elapsed: Long, val outcome: ProbeOutcome)

internal data class TierSnapshot(
    val run: Any,
    val active: String,
    val config: ProfileItem,
    val network: Any,
    val settings: AutoTierSettings,
    val groups: List<TierGroup>,
    val checkUrl: String
) {
    fun contains(guid: String, item: ProfileItem): Boolean {
        val group = item.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        return groups.any { it.id == group && guid in it.profiles }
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
            decision = decision
        )
    }
}

/** Android side of the auto tier loop; the engine itself is pure so the loop runs on virtual time in tests. */
internal interface AutoTierEnv {
    fun snapshot(): TierSnapshot?
    fun eligible(guid: String): ProfileItem?
    suspend fun measure(workers: CoroutineScope, snapshot: TierSnapshot, guid: String, download: Boolean): TierSample
    fun switch(snapshot: TierSnapshot, target: String, candidate: ProfileItem, onRestored: () -> Unit, valid: () -> Boolean): Boolean
    fun canCommit(snapshot: TierSnapshot, target: String, candidate: ProfileItem): Boolean
    fun searching(active: Boolean)
    fun isTransientlyUnavailable(): Boolean = false
    fun delayTestUrl(): String = "https://www.gstatic.com/generate_204"
    fun localProxyAvailable(): Boolean = false
    fun inFlightNativeProbes(): Int = 0
    fun failed(snapshot: TierSnapshot?, e: Exception) {}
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

    private var lastReadyNetwork: Any? = null
    private var lastSignalReady: Boolean? = null
    private var lastSignalNetwork: Any? = null
    private var lastHandoverVersion: Long = Long.MIN_VALUE
    private var pendingFastRecoveryNetwork: Any? = null

    suspend fun run(workers: CoroutineScope, signals: Flow<TierSignal>?) {
        if (signals == null) return loop(workers)
        signals.distinctUntilChanged().collectLatest { signal ->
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

            if (!signal.ready) {
                policy.invalidateRecovering(keepTimer = true)
                recoveringConfig = null
                ranking = TierRanking()
                pendingRankingConfig = null
                journal.recovery(policy.nextRecovery, policy.confirming)
            } else if (netChanged) {
                val nextNet = checkNotNull(signal.network)
                lastReadyNetwork = nextNet
                pendingFastRecoveryNetwork = nextNet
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

            lastSignalReady = signal.ready
            lastSignalNetwork = signal.network
            lastHandoverVersion = signal.handover

            if (signal.ready) {
                loop(workers)
            }
        }
    }

    private fun newPolicy(settings: AutoTierSettings?) = AutoTierPolicy(settings ?: AutoTierSettings()) {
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
        while (currentCoroutineContext().isActive) {
            var snapshot: TierSnapshot? = null
            var switched = false
            try {
                snapshot = env.snapshot()
                if (snapshot == null) {
                    if (env.isTransientlyUnavailable()) {
                        sleep(minOf(policy.interval, 1_000L))
                        continue
                    }
                    if (previous != null || policyActive != null) {
                        resetPolicyState(null, null, null, null)
                        journal.recovery()
                        previous = null
                    }
                } else {
                    syncSnapshotState(snapshot)
                    switched = cycle(workers, snapshot)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: StaleProbe) {
                // Keep policy timers and pendingFastRecoveryNetwork; only drop unconfirmed in-flight state.
                previous = null
                continue
            } catch (e: Exception) {
                policy.invalidateRecovering(keepTimer = true)
                recoveringConfig = null
                journal.recovery(policy.nextRecovery, policy.confirming)
                env.failed(snapshot, e)
                previous = null
            }
            val policyWait = policy.sleepInterval(clock())
            val waitMs = if (ranking.needsConfirmation) minOf(policyWait, TierRanking.CONFIRM_DELAY_MS) else policyWait
            val canDiscover = snapshot != null &&
                !switched &&
                !policy.inFailure &&
                !policy.confirming &&
                !policy.immediateRecoveryArmed &&
                !ranking.needsConfirmation
            if (canDiscover) {
                try {
                    idleWithDiscovery(workers, snapshot, waitMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: StaleProbe) {
                    previous = null
                    continue
                }
            } else {
                sleep(waitMs)
            }
        }
    }

    private fun syncSnapshotState(snapshot: TierSnapshot) {
        val networkSwitched = policyNetwork != null && policyNetwork != snapshot.network
        val checkChanged = policyCheckUrl != snapshot.checkUrl
        if (checkChanged || policySettings != snapshot.settings) cache.clear()
        policyCheckUrl = snapshot.checkUrl
        val identityChanged = checkChanged || policySettings != snapshot.settings ||
            policyActive != snapshot.active ||
            policyConfig != snapshot.config ||
            policyNetwork != snapshot.network

        if (networkSwitched) {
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
                if (!inPreferred || env.eligible(recGuid) != recoveringConfig) {
                    policy.invalidateRecovering(keepTimer = true)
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
        previous = snapshot
    }

    private suspend fun cycle(workers: CoroutineScope, snapshot: TierSnapshot): Boolean {
        val tested = ConcurrentHashMap<String, ProfileItem>()
        val testedDownloadMs = ConcurrentHashMap<String, Long>()
        val recoveryCheckMs = ConcurrentHashMap<String, Long>()
        val candidateVersions = ConcurrentHashMap<String, ProfileItem>()
        val events = ConcurrentLinkedQueue<TierEvent>()
        val confirming = policy.confirming
        var activeCheckMs: Long? = null

        val recBefore = policy.recoveringGuid
        if (recBefore != null && env.eligible(recBefore) != recoveringConfig) {
            policy.invalidateRecovering(keepTimer = true)
            recoveringConfig = null
        }

        val checkCond = checkCondition(snapshot)
        val policyOutcome = policy.evaluateDecision(
            active = snapshot.active,
            groups = snapshot.groups,
            now = clock(),
            clock = clock,
            preferredFirst = { _, candidates, purpose ->
                val maxMs = if (purpose == ProbePurpose.RECOVERY_SEARCH && (activeCheckMs == null || activeCheckMs!! in 0L..1_499L)) {
                    AutoTierPolicy.RECOVERY_MAX_CHECK_MS - 1L
                } else {
                    Long.MAX_VALUE
                }
                cache.preferredCandidates(candidates, snapshot.network, env::eligible, checkCond, clock(), maxCheckMs = maxMs)
            }
        ) { guid, download, purpose ->
            if (!stillCurrent(snapshot)) throw StaleProbe()
            val item = env.eligible(guid) ?: return@evaluateDecision false
            if (!snapshot.contains(guid, item)) return@evaluateDecision false
            when (purpose) {
                ProbePurpose.ACTIVE -> {
                    val result = measure(workers, snapshot, guid, item, download)
                    events.add(result)
                    if (!download) {
                        activeCheckMs = if (result.outcome == ProbeOutcome.OK) result.elapsed else -1L
                    }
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
                        !AutoTierPolicy.recoveryLatencyAcceptable(check.elapsed, activeCheckMs) ||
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
                    val result = measure(workers, snapshot, guid, item, true)
                    events.add(result)
                    if (!stillCurrent(snapshot)) throw StaleProbe()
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

        if (pendingFastRecoveryNetwork == snapshot.network) {
            pendingFastRecoveryNetwork = null
        }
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
                previousCheckMs = activeCheckMs?.takeIf { it >= 0L },
                candidateCheckMs = if (outcome.recovery) recoveryCheckMs[outcome.target] else null,
                candidateDownloadMs = testedDownloadMs[outcome.target],
                recovery = outcome.recovery
            )
        }

        val current = events.firstOrNull { it.guid == snapshot.active }
        val now = clock()
        if (current == null ||
            policy.inFailure ||
            (current.kind == TierEventKind.DOWNLOAD && current.outcome != ProbeOutcome.OK) ||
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

        events.forEach(journal::add)
        journal.recovery(policy.nextRecovery, policy.confirming)
        if (policy.confirming && !confirming) {
            journal.add(TierEvent(TierEventKind.RECOVERY, time = wallClock()))
        }

        val target = chosen ?: return false
        val job = currentCoroutineContext()
        val candidate = checkNotNull(tested[target])
        val started = clock()
        var restored = false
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
        }
        job.ensureActive()
        if (switched) {
            val oldRank = snapshot.groups.indexOfFirst { snapshot.active in it.profiles }
            val newRank = snapshot.groups.indexOfFirst { target in it.profiles }
            val nextPolicy = newPolicy(snapshot.settings)
            if (optimizing && oldRank > 0 && newRank == oldRank) {
                nextPolicy.preserveRecoveryFrom(policy)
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
            previous = null
        }
        return switched
    }

    private suspend fun idleWithDiscovery(workers: CoroutineScope, snapshot: TierSnapshot, waitMs: Long) {
        val wakeAt = clock() + waitMs
        val pool = snapshot.groups
            .asSequence()
            .flatMap { it.profiles.asSequence() }
            .filter { it != snapshot.active }
            .distinct()
            .filter { env.eligible(it) != null }
            .toList()
        if (pool.isEmpty()) {
            sleep(waitMs)
            return
        }
        val checkCond = checkCondition(snapshot)
        while (currentCoroutineContext().isActive) {
            val now = clock()
            val remaining = wakeAt - now
            if (remaining <= 0L) break
            if (!stillCurrent(snapshot)) throw StaleProbe()

            val freeSlots = (AutoTierPolicy.MAX_CANDIDATES - 1 - env.inFlightNativeProbes()).coerceAtLeast(0)
            if (freeSlots == 0) {
                sleep(minOf(1_000L, remaining))
                continue
            }

            val batch = if (remaining > DISCOVERY_MARGIN_MS) {
                discovery.nextBatch(pool, snapshot.network, env::eligible, checkCond, now, freeSlots)
            } else {
                null
            }

            if (batch != null) {
                val budgetMs = minOf(snapshot.settings.timeoutSeconds * 1000L + 500L, remaining)
                withinOrNull(budgetMs, sleep) {
                    coroutineScope {
                        batch.guids.map { guid ->
                            async {
                                val item = env.eligible(guid) ?: return@async
                                if (!snapshot.contains(guid, item) || !stillCurrent(snapshot)) return@async
                                val sample = env.measure(workers, snapshot, guid, false)
                                currentCoroutineContext().ensureActive()
                                if (stillCurrent(snapshot) && env.eligible(guid) == item) {
                                    cache.record(
                                        guid = guid,
                                        network = snapshot.network,
                                        profile = item,
                                        method = ProbeMethod.CHECK,
                                        condition = checkCond,
                                        elapsedMs = sample.elapsed,
                                        outcome = sample.outcome,
                                        now = clock()
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                }
                discovery.recordBatchCompleted(batch, clock())
            } else {
                val nextAt = discovery.nextWakeAt(pool, snapshot.network, env::eligible, checkCond, now)
                val target = if (nextAt != null && nextAt < wakeAt - DISCOVERY_MARGIN_MS) nextAt else wakeAt
                val step = (target - now).coerceAtLeast(1L)
                sleep(minOf(step, remaining))
            }
        }
    }

    private class StaleProbe : Exception()

    private fun checkCondition(snapshot: TierSnapshot): ProbeCondition =
        ProbeCondition(url = snapshot.checkUrl, timeoutSeconds = snapshot.settings.timeoutSeconds, minKibPerSecond = 0)

    private fun downloadCondition(snapshot: TierSnapshot): ProbeCondition =
        ProbeCondition(
            url = "https://speed.cloudflare.com/__down?bytes=${AutoTierPolicy.SAMPLE_BYTES}",
            timeoutSeconds = snapshot.settings.timeoutSeconds,
            minKibPerSecond = snapshot.settings.minKibPerSecond
        )

    private fun probeMethod(snapshot: TierSnapshot, guid: String, download: Boolean): ProbeMethod = when {
        !download -> ProbeMethod.CHECK
        guid == snapshot.active && env.localProxyAvailable() -> ProbeMethod.DOWNLOAD_LOCAL_PROXY
        else -> ProbeMethod.DOWNLOAD_NATIVE
    }

    private suspend fun stillCurrent(expected: TierSnapshot): Boolean {
        currentCoroutineContext().ensureActive()
        return env.snapshot() == expected
    }

    private suspend fun measure(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        item: ProfileItem,
        download: Boolean
    ): TierEvent {
        currentCoroutineContext().ensureActive()
        val sample = env.measure(workers, snapshot, guid, download)
        currentCoroutineContext().ensureActive()
        if (stillCurrent(snapshot) && env.eligible(guid) == item) {
            cache.record(
                guid = guid,
                network = snapshot.network,
                profile = item,
                method = probeMethod(snapshot, guid, download),
                condition = if (download) downloadCondition(snapshot) else checkCondition(snapshot),
                elapsedMs = sample.elapsed,
                outcome = sample.outcome,
                now = clock()
            )
        }
        val kind = if (download) TierEventKind.DOWNLOAD else TierEventKind.CHECK
        return snapshot.event(guid, kind, sample.elapsed, sample.outcome, wallClock())
    }
}
