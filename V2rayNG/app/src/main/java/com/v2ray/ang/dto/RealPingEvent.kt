package com.v2ray.ang.dto

sealed class RealPingEvent {

    /** Periodic progress update while the batch is still running. */
    data class Progress(val text: String) : RealPingEvent()

    /** A single server result is available. */
    data class Result(
        val guid: String,
        val delayMillis: Long,
        val outcome: ProbeOutcome = if (delayMillis < 0) ProbeOutcome.ERROR else ProbeOutcome.OK
    ) : RealPingEvent()

    /** The entire batch has finished or been cancelled. */
    data class Finish(val status: String) : RealPingEvent()
}

