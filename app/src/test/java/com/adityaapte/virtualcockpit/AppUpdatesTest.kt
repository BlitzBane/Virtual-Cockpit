package com.adityaapte.virtualcockpit

import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatesTest {
    @Test fun mapsPlayStatus() {
        val avail = UpdateAvailability.UPDATE_AVAILABLE
        val running = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
        assertEquals(UpdateState.UpToDate, updateStateOf(UpdateAvailability.UPDATE_NOT_AVAILABLE, InstallStatus.UNKNOWN, 0))
        assertEquals(UpdateState.Unknown, updateStateOf(UpdateAvailability.UNKNOWN, InstallStatus.UNKNOWN, 0))
        assertEquals(UpdateState.Available(73), updateStateOf(avail, InstallStatus.UNKNOWN, 73))
        assertEquals(UpdateState.Available(73, failed = true), updateStateOf(avail, InstallStatus.FAILED, 73))
        assertEquals(UpdateState.Downloading(null), updateStateOf(running, InstallStatus.DOWNLOADING, 73))
        // A finished download wins over "available", so it is never offered as a new download.
        assertEquals(UpdateState.Ready, updateStateOf(avail, InstallStatus.DOWNLOADED, 73))
    }

    @Test fun sideloadedCopyIsNotCalledUpToDate() {
        assertEquals(UpdateState.NotFromPlay, UpdateState.UpToDate.orNotFromPlay(installedByPlay = false))
        assertEquals(UpdateState.UpToDate, UpdateState.UpToDate.orNotFromPlay(installedByPlay = true))
        assertEquals(UpdateState.Available(73), UpdateState.Available(73).orNotFromPlay(installedByPlay = false))
    }

    @Test fun bannerStaysAwayInFlight() {
        assertTrue(updateBannerAllowed(recording = false, demo = false, airborne = false, groundSpeedKt = null))
        assertTrue(updateBannerAllowed(recording = false, demo = false, airborne = false, groundSpeedKt = 5.0))
        assertFalse(updateBannerAllowed(recording = true, demo = false, airborne = false, groundSpeedKt = null))
        assertFalse(updateBannerAllowed(recording = false, demo = true, airborne = false, groundSpeedKt = 0.0))
        // GPS lost in the cruise: the phase still says airborne.
        assertFalse(updateBannerAllowed(recording = false, demo = false, airborne = true, groundSpeedKt = null))
        assertFalse(updateBannerAllowed(recording = false, demo = false, airborne = false, groundSpeedKt = 120.0))
    }

    @Test fun laterHoldsForThreeDaysPerVersion() {
        val t0 = 1_800_000_000_000L
        assertTrue(isSnoozed(73, 73, t0, t0 + SNOOZE_MS - 1))
        assertFalse(isSnoozed(73, 73, t0, t0 + SNOOZE_MS))
        assertFalse(isSnoozed(74, 73, t0, t0 + 1))
        assertFalse(isSnoozed(73, 73, t0, t0 - 1)) // clock moved back: ask again
    }

    @Test fun percent() {
        assertNull(percentOf(0, 0))
        assertEquals(50, percentOf(60_000_000, 120_000_000))
    }
}
