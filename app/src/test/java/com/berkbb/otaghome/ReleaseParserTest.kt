package com.berkbb.otaghome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseParserTest {

    private val sha = "a".repeat(64)

    private fun release(tag: String, assets: String = "[]") = """{"tag_name":"$tag","assets":$assets}"""

    @Test
    fun versionsCompareSegmentBySegment() {
        assertEquals(listOf(0, 2, 0), ReleaseParser.parseVersion("v0.2.0"))
        assertTrue(ReleaseParser.compareVersions(listOf(0, 10), listOf(0, 9, 9)) > 0)
        assertEquals(0, ReleaseParser.compareVersions(listOf(1), listOf(1, 0, 0)))
        assertTrue(ReleaseParser.parseVersion("nightly").isEmpty())
    }

    @Test
    fun onlyRealSha256DigestsAreKept() {
        assertEquals(sha, ReleaseParser.parseSha256("sha256:$sha"))
        assertNull(ReleaseParser.parseSha256("sha1:$sha"))
        assertNull(ReleaseParser.parseSha256("sha256:abc"))
    }

    @Test
    fun aNewerReleaseOffersItsApk() {
        val json = release("v0.2.0", """[{"name":"otaghome-v0.2.0-release.apk","browser_download_url":"https://x/a.apk","size":1500000,"digest":"sha256:$sha"},
            {"name":"SHA256SUMS","browser_download_url":"https://x/s"}]""")
        assertEquals(
            UpdateStatus.Available("0.2.0", "0.1.0", ReleaseApk("v0.2.0", "https://x/a.apk", 1_500_000, sha)),
            ReleaseParser.status(json, "0.1.0")
        )
    }

    @Test
    fun theUniversalApkNameIsOffered() {
        // Releases from 1.0.2 on name the APK like the other TV apps (see package.sh)
        val json = release("v1.0.3", """[{"name":"otaghome-v1.0.3-universal-release.apk","browser_download_url":"https://x/u.apk","size":1500000,"digest":"sha256:$sha"},
            {"name":"SHA256SUMS","browser_download_url":"https://x/s"}]""")
        assertEquals(
            UpdateStatus.Available("1.0.3", "1.0.2", ReleaseApk("v1.0.3", "https://x/u.apk", 1_500_000, sha)),
            ReleaseParser.status(json, "1.0.2")
        )
    }

    @Test
    fun theApiAssetAddressIsKeptNextToTheDownloadAddress() {
        val api = "https://api.github.com/repos/berkbb/otaghome/releases/assets/4242"
        val json = release("v1.0.4", """[{"name":"otaghome-v1.0.4-universal-release.apk","url":"$api","browser_download_url":"https://x/u.apk","size":1500000,"digest":"sha256:$sha"}]""")
        assertEquals(
            UpdateStatus.Available("1.0.4", "1.0.3", ReleaseApk("v1.0.4", "https://x/u.apk", 1_500_000, sha, api)),
            ReleaseParser.status(json, "1.0.3")
        )
    }

    @Test
    fun onlyAnAssetAddressOfOtagHomeOnApiGithubIsKept() {
        assertEquals("https://api.github.com/repos/berkbb/otaghome/releases/assets/1", ReleaseParser.parseApiUrl("https://api.github.com/repos/berkbb/otaghome/releases/assets/1"))
        assertNull(ReleaseParser.parseApiUrl("https://api.github.com/repos/someone/otaghome/releases/assets/1"))
        assertNull(ReleaseParser.parseApiUrl("http://api.github.com/repos/berkbb/otaghome/releases/assets/1"))
        assertNull(ReleaseParser.parseApiUrl("https://api.example.com/repos/berkbb/otaghome/releases/assets/1"))
        assertNull(ReleaseParser.parseApiUrl("https://api.github.com/repos/berkbb/otaghome/releases/assets/"))
        assertNull(ReleaseParser.parseApiUrl(""))
        assertNull(ReleaseParser.parseApiUrl(null))
        val json = release("v1.0.4", """[{"name":"a-release.apk","url":"https://api.github.com/repos/someone/else/releases/assets/1","browser_download_url":"https://x/u.apk","size":1}]""")
        assertNull((ReleaseParser.status(json, "1.0.3") as UpdateStatus.Available).apk?.apiUrl)
    }

    @Test
    fun theSameOrAnOlderReleaseIsUpToDate() {
        assertEquals(UpdateStatus.UpToDate("0.1.0"), ReleaseParser.status(release("v0.1.0"), "0.1.0"))
        assertEquals(UpdateStatus.UpToDate("0.2.0"), ReleaseParser.status(release("v0.1.9"), "0.2.0"))
    }

    @Test
    fun aReleaseWithoutAnApkOrTagSaysSo() {
        assertEquals(UpdateStatus.Available("0.3.0", "0.1.0", null), ReleaseParser.status(release("v0.3.0"), "0.1.0"))
        assertEquals(UpdateStatus.Unavailable, ReleaseParser.status(release("latest"), "0.1.0"))
    }

    @Test
    fun updateScheduleChecksDueIntervalsAndSuppressesDuplicateNotices() {
        assertEquals(UpdateCheckInterval.DAILY, UpdateCheckInterval.OFF.next())
        assertEquals(UpdateCheckInterval.WEEKLY, UpdateCheckInterval.DAILY.next())
        assertEquals(UpdateCheckInterval.OFF, UpdateCheckInterval.WEEKLY.next())
        assertEquals(UpdateCheckInterval.OFF, UpdateCheckInterval.fromName("NOPE"))

        assertEquals(false, UpdateSchedule.shouldCheck(UpdateCheckInterval.OFF, 0L, 1_000_000_000L))
        assertTrue(UpdateSchedule.shouldCheck(UpdateCheckInterval.WEEKLY, 0L, 1_000_000_000L))
        assertEquals(false, UpdateSchedule.shouldCheck(UpdateCheckInterval.DAILY, 100_000L, 100_000L + 3_600_000L))
        assertTrue(UpdateSchedule.shouldCheck(UpdateCheckInterval.DAILY, 100_000L, 100_000L + 86_400_000L))

        assertTrue(UpdateSchedule.shouldNotify("1.1.0", null))
        assertEquals(false, UpdateSchedule.shouldNotify("1.1.0", "1.1.0"))
        assertTrue(UpdateSchedule.shouldNotify("1.2.0", "1.1.0"))
    }

    @Test
    fun aCheckWithoutAnAnswerIsTriedAgain() {
        assertTrue(UpdateSchedule.countsAsChecked(UpdateStatus.UpToDate("1.1.0")))
        assertTrue(UpdateSchedule.countsAsChecked(UpdateStatus.Available("1.2.0", "1.1.0", null)))
        assertTrue(UpdateSchedule.countsAsChecked(UpdateStatus.Unavailable))
        assertEquals(false, UpdateSchedule.countsAsChecked(UpdateStatus.Failed))
        assertEquals(false, UpdateSchedule.countsAsChecked(UpdateStatus.Checking))
        assertEquals(false, UpdateSchedule.countsAsChecked(UpdateStatus.Idle))
    }

    @Test
    fun aFailedCheckWaitsBeforeTheNextTry() {
        assertTrue(UpdateSchedule.mayRetry(0L, 5_000L))
        assertEquals(false, UpdateSchedule.mayRetry(5_000L, 5_000L + UpdateSchedule.RETRY_MILLIS - 1L))
        assertTrue(UpdateSchedule.mayRetry(5_000L, 5_000L + UpdateSchedule.RETRY_MILLIS))
        // A clock that reads earlier than the failure (it restarted) does not block the check
        assertTrue(UpdateSchedule.mayRetry(5_000L, 1_000L))
    }

    @Test
    fun onlyAnInstallStillUnderWayKeepsTheRestartAfterUpdate() {
        assertTrue(SelfUpdateRestartReceiver.keepsRestart(android.content.pm.PackageInstaller.STATUS_SUCCESS))
        assertTrue(SelfUpdateRestartReceiver.keepsRestart(android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION))
        // Failed, cancelled on the TV's confirmation, blocked, no room…
        listOf(
            android.content.pm.PackageInstaller.STATUS_FAILURE,
            android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED,
            android.content.pm.PackageInstaller.STATUS_FAILURE_BLOCKED,
            android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT,
            android.content.pm.PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            android.content.pm.PackageInstaller.STATUS_FAILURE_INVALID,
            android.content.pm.PackageInstaller.STATUS_FAILURE_STORAGE
        ).forEach { assertEquals(false, SelfUpdateRestartReceiver.keepsRestart(it)) }
    }
}
