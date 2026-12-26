package com.v2ray.ang.ui.mobile.settings

internal data class LogcatLine(val title: String, val message: String)

private val TIME_LINE = Regex("""^(\d\d-\d\d) (\d\d:\d\d:\d\d)\.\d+\s+([A-Z])/(.*?)\s*\(\s*\d+\):\s?(.*)$""")

/** Splits a line of `logcat -v time`. [today] is MM-dd: the date is shown only for older lines. */
internal fun parseLogcatLine(line: String, today: String): LogcatLine {
    val (date, time, level, tag, message) = TIME_LINE.matchEntire(line)?.destructured
        ?: return LogcatLine(line, "")
    val moment = if (date == today) time else "$date $time"
    return LogcatLine("$moment · $level/$tag", message)
}
