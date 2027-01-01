package com.v2ray.ang.handler

import androidx.annotation.Keep
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.v2ray.ang.core.CoreOutboundBuilder
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.service.AutoTierPolicy
import com.v2ray.ang.service.AutoTierScope
import com.v2ray.ang.util.JsonUtil
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Cross-process ownership of a displaced selection. No credentials or display names. */
@Keep
internal data class RefreshBinding(
    val source: String,
    val fingerprint: String,
    val group: String,
    val selection: String,
    val target: String?,
    val targetFingerprint: String?,
    val revision: String = UUID.randomUUID().toString(),
    val rejected: String? = null,
    val intermediate: RefreshBinding? = null,
) {
    fun ownsRow(guid: String, groupIds: List<String>) = target == guid || rejected == guid || guid !in groupIds

    fun matches(guid: String, config: ProfileItem) =
        guid == source && config.subscriptionId == group && AutoTierScope.fingerprint(config) == fingerprint

    fun accepts(guid: String, item: ProfileItem) = guid != rejected && (target == null ||
        (guid == target && group == item.subscriptionId && AutoTierScope.fingerprint(item) == targetFingerprint))

    fun afterFailure() = copy(target = null, rejected = checkNotNull(target), intermediate = null)
}

/** Only ordinary, standalone outbounds can use the second pass. Exact matches always get first pick. */
internal class SubscriptionRefresh(
    private val previous: Map<String, ProfileItem?>,
    private val incoming: Map<String, ProfileItem>,
    private val selection: String?,
    raw: Map<String, String>,
    readRaw: (String) -> String?,
) {
    private val exact = ProfileReplacement.retainedIds(previous, incoming, selection, raw, readRaw)
    private val taken = exact.values.toHashSet()
    private val unmatched = previous.filterKeys { it !in taken }.mapNotNull { (id, item) ->
        if (item == null || readRaw(id) != null) null else plan(item)?.let { id to it }
    }.toMap()
    private val plans = if (unmatched.isEmpty()) emptyMap() else incoming.mapNotNull { (id, item) ->
        if (id in exact || id in raw) null else plan(item)?.let { id to it }
    }.toMap()

    private data class Plan(val group: String, val type: EConfigType, val content: String)

    private fun key(item: ProfileItem?, plan: Plan) = Triple(item?.remarks, item?.description, plan)

    val retained = buildMap {
        putAll(exact)
        val available = unmatched.keys.groupBy { key(previous[it], unmatched.getValue(it)) }
        val wanted = plans.keys.groupBy { key(incoming[it], plans.getValue(it)) }
        for ((key, ids) in wanted) {
            val old = available[key] ?: continue
            // All members have the same plan and metadata. Preserve the selected copy first.
            val preferred = if (selection != null && selection in old) listOf(selection) + (old - selection) else old
            ids.zip(preferred).forEach { (next, prior) -> put(next, prior) }
        }
    }

    // Keep the GUID without discarding settings hidden by today's runtime options.
    val updates = retained.filterKeys { it !in exact }.entries.associate { (next, old) ->
        old to incoming.getValue(next)
    }

    private val renames = buildMap {
        val remaining = unmatched.filterKeys { it !in updates }.keys.groupBy { unmatched.getValue(it) }
        val candidates = plans.keys.filterNot { it in retained }.groupBy { plans.getValue(it) }
        for ((plan, ids) in remaining) {
            val old = ids.singleOrNull() ?: continue
            val next = candidates[plan]?.singleOrNull() ?: continue
            put(old, next)
        }
    }

    private fun related(old: ProfileItem, next: ProfileItem): Boolean {
        if (old.remarks.isBlank() || next.remarks != old.remarks || next.configType != old.configType ||
            next.subscriptionId != old.subscriptionId || next.network != old.network
        ) return false
        return sameEndpoint(old, next) || sameUniquePassword(old, next)
    }

    private fun sameEndpoint(old: ProfileItem, next: ProfileItem) =
        !old.server.isNullOrBlank() && !old.serverPort.isNullOrBlank() &&
            next.server == old.server && next.serverPort == old.serverPort

    private fun sameUniquePassword(old: ProfileItem, next: ProfileItem): Boolean {
        val password = old.password?.takeIf { it.isNotBlank() && it == next.password } ?: return false
        return previous.values.count { it?.password == password } == 1 &&
            incoming.values.count { it.password == password } == 1
    }

    private fun successor(id: String): String? {
        if (id in retained.values) return id
        renames[id]?.let { return it }
        val old = previous[id] ?: return null
        if (id !in unmatched) return null
        val next = incoming.entries.singleOrNull { related(old, it.value) } ?: return null
        if (next.key in retained || next.key !in plans) return null
        // The inverse search must use each old row's own endpoint and credentials.
        val source = previous.entries.singleOrNull { entry -> entry.value?.let { related(it, next.value) } == true }
        return next.key.takeIf { source?.key == id }
    }

    private fun followPending(origin: RefreshBinding, rejected: String?): String? {
        // A repeated answer or a rename is still the failed configuration.
        if (rejected != null) return null
        val id = origin.target ?: origin.rejected ?: return null
        val prior = previous[id] ?: return null
        if (AutoTierScope.fingerprint(prior) != origin.targetFingerprint) return null
        return successor(id)
    }

    fun binding(saved: String, pending: RefreshBinding?): RefreshBinding? {
        val id = selection ?: return null
        val old = previous[id] ?: return null
        val origin = pending?.takeIf { it.selection == id && it.group == old.subscriptionId }
        // The daemon may have read the saved row while the earlier source still owns the session.
        // Resolve that row independently: upstream selection can differ from the verified successor.
        val displaced = id !in taken && AutoTierPolicy.isEligibleProfile(old)
        if (origin == null) return if (displaced) resolve(saved, id, old, null) else null
        val intermediate = when {
            !displaced -> origin.intermediate?.let { resolve(saved, id, old, it) }
            origin.matches(id, old) -> null
            else -> resolve(saved, id, old, null)
        }
        return resolve(saved, id, old, origin).copy(intermediate = intermediate)
    }

    private fun resolve(saved: String, id: String, old: ProfileItem, origin: RefreshBinding?): RefreshBinding {
        val rejected = origin?.rejected?.let { prior -> prior.takeIf { it in retained.values } ?: renames[prior] }
        val target = if (origin == null) successor(id) else followPending(origin, rejected)
        val candidate = (target ?: rejected)?.let { updates[it] ?: incoming[it] ?: previous[it] }
        return RefreshBinding(
            origin?.source ?: id, origin?.fingerprint ?: AutoTierScope.fingerprint(old), old.subscriptionId,
            saved, target, candidate?.let(AutoTierScope::fingerprint),
            rejected = rejected,
        )
    }

    companion object {
        fun equivalent(left: ProfileItem, right: ProfileItem): Boolean {
            val expected = plan(left) ?: return false
            return expected == plan(right)
        }

        private fun plan(item: ProfileItem): Plan? {
            if (!AutoTierPolicy.isEligibleProfile(item) || item.server.isNullOrBlank()) return null
            return try {
                val outbound = CoreOutboundBuilder.plan(item) ?: return null
                val content = canonical(JsonParser.parseString(JsonUtil.toJson(outbound)))
                Plan(item.subscriptionId, item.configType, content)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                null
            }
        }

        // Preserve number tokens, primitive types and array order. Only object member order is immaterial.
        private fun canonical(value: JsonElement): String = when {
            value.isJsonObject -> value.asJsonObject.entrySet().sortedBy { it.key }.joinToString(",", "{", "}") {
                JsonUtil.toJson(it.key) + ":" + canonical(it.value)
            }
            value.isJsonArray -> value.asJsonArray.joinToString(",", "[", "]") { canonical(it) }
            else -> value.toString()
        }
    }
}
