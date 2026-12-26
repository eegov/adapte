package com.v2ray.ang.ui.logcat

import com.v2ray.ang.ui.mobile.settings.LogcatLine
import com.v2ray.ang.ui.mobile.settings.parseLogcatLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LogcatLineTest {
    @Test
    fun todayShowsOnlyTheTimeAndOlderLinesKeepTheDate() {
        val line = "12-26 21:47:12.345 I/GoLog   ( 1234): connected: (tcp) ok"
        assertEquals(LogcatLine("21:47:12 · I/GoLog", "connected: (tcp) ok"), parseLogcatLine(line, "12-26"))
        assertEquals(LogcatLine("12-26 21:47:12 · I/GoLog", "connected: (tcp) ok"), parseLogcatLine(line, "12-27"))
    }

    @Test
    fun linesWithoutTheUsualFormStayWhole() {
        for (line in listOf("--------- beginning of main", "", "\tat Frame.kt:42")) {
            assertEquals(LogcatLine(line, ""), parseLogcatLine(line, "12-26"))
        }
    }
}
