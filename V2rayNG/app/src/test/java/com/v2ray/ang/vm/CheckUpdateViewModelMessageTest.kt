package com.v2ray.ang.vm

import com.v2ray.ang.R
import com.v2ray.ang.dto.CheckUpdateStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CheckUpdateViewModelMessageTest {

    @Test
    fun mapsAllStatusesToExpectedStringResources() {
        assertEquals(R.string.update_no_releases_yet, noUpdateMessageRes(CheckUpdateStatus.NO_RELEASES))
        assertEquals(R.string.update_no_stable_releases, noUpdateMessageRes(CheckUpdateStatus.NO_STABLE_RELEASES))
        assertEquals(R.string.update_no_compatible_apk, noUpdateMessageRes(CheckUpdateStatus.NO_COMPATIBLE_APK))
        assertEquals(R.string.update_already_latest_version, noUpdateMessageRes(CheckUpdateStatus.UP_TO_DATE))
        assertEquals(R.string.update_already_latest_version, noUpdateMessageRes(CheckUpdateStatus.UPDATE_AVAILABLE))
        assertEquals(5, CheckUpdateStatus.entries.size)
    }
}
