package com.v2ray.ang.vm

import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierHistory
import com.v2ray.ang.dto.TierHistoryReply
import com.v2ray.ang.dto.TierStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class TierHistoryState(
    val history: TierHistory = TierHistory(),
    val status: TierStatus? = null,
    val noResponse: Boolean = false
)

internal class TierHistoryModel {
    private val current = MutableStateFlow(TierHistoryState())
    val state = current.asStateFlow()
    private var issued = 0L
    private var handled = 0L

    fun reset() {
        handled = issued
        current.value = TierHistoryState()
    }

    fun request(send: (TierCursor, (TierHistoryReply?) -> Unit) -> Unit) {
        val request = ++issued
        val known = current.value.status?.cursor ?: TierCursor()
        send(known) { reply ->
            // A slow daemon may still be answering the previous poll when the next one starts.
            if (request <= handled) return@send
            handled = request
            if (reply == null) {
                current.value = TierHistoryState(noResponse = true)
                return@send
            }
            val previous = current.value
            val status = reply.status
            if (previous.status != null && status.respondedAtElapsedMs < previous.status.respondedAtElapsedMs) return@send
            val events = reply.events ?: if (known == status.cursor && known == previous.status?.cursor) {
                previous.history.events
            } else return@send
            val history = TierHistory(events, status.nextRecovery, status.confirming, status.cursor.version)
            current.value = TierHistoryState(history, status)
        }
    }
}
