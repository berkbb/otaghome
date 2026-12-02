package com.berkbb.otaghome

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.annotation.StringRes
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

const val SELF_REPO = "berkbb/otaghome"
const val SELF_RELEASES_PAGE = "github.com/$SELF_REPO/releases"
private const val SELF_RELEASE_API_URL = "https://api.github.com/repos/$SELF_REPO/releases/latest"
/** Only an asset address under this prefix is used as the fallback download (the release's `url` field). */
private const val SELF_ASSET_API_PREFIX = "https://api.github.com/repos/$SELF_REPO/releases/assets/"

/**
 * The release APK to install: its tag, address, size and GitHub's SHA-256 digest when given.
 * [apiUrl] is the same asset on api.github.com, tried when the github.com download fails (a regional
 * GitHub outage on 2026-11-08 answered 504 for every release download while the API kept working).
 */
data class ReleaseApk(val tag: String, val url: String, val size: Long, val sha256: String?, val apiUrl: String? = null)

/** Result of checking OtagHome's GitHub releases. */
sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data class UpToDate(val current: String) : UpdateStatus
    /** [apk] is null when the release has no APK to install. */
    data class Available(val latest: String, val current: String, val apk: ReleaseApk?) : UpdateStatus
    /** No published release, or the repository is not public (GitHub answers 404). */
    data object Unavailable : UpdateStatus
    data object Failed : UpdateStatus
}

/** Downloading and installing a newer OtagHome over itself. */
sealed interface UpdateInstall {
    data object Idle : UpdateInstall
    data class Downloading(val progress: Int) : UpdateInstall
    /** The system installer was started; the TV asks for confirmation. */
    data object WaitingForConfirmation : UpdateInstall
    data class Failed(@param:StringRes val messageRes: Int) : UpdateInstall
}

/** How often OtagHome automatically checks GitHub for a newer release while on the home screen. */
enum class UpdateCheckInterval(@param:StringRes val labelRes: Int, val millis: Long) {
    OFF(R.string.rotation_off, 0L),
    DAILY(R.string.rotation_daily, 86_400_000L),
    WEEKLY(R.string.update_weekly, 7 * 86_400_000L);

    fun next(): UpdateCheckInterval = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): UpdateCheckInterval = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/** Scheduling helpers for optional background update checks and one-time footer notices. */
object UpdateSchedule {
    fun shouldCheck(interval: UpdateCheckInterval, lastCheckedMillis: Long, nowMillis: Long): Boolean {
        if (interval == UpdateCheckInterval.OFF) return false
        if (lastCheckedMillis <= 0L || nowMillis < lastCheckedMillis) return true
        return nowMillis - lastCheckedMillis >= interval.millis
    }

    /**
     * True when the check got an answer. One that failed (no network yet when the TV starts) is not
     * remembered as done, or the next try would wait a whole day or week.
     */
    fun countsAsChecked(status: UpdateStatus): Boolean =
        status is UpdateStatus.UpToDate || status is UpdateStatus.Available || status is UpdateStatus.Unavailable

    /** How long a check that got no answer waits before the next try. */
    const val RETRY_MILLIS = 15 * 60_000L

    /** The wait before the one immediate second try of an automatic check that got no answer. */
    const val QUICK_RETRY_MILLIS = 60_000L

    /**
     * False for [RETRY_MILLIS] after a check that failed at [lastFailedMillis] (0 when none did),
     * so that a TV without network, or a service that answers with an error, is not asked again
     * every time the home screen comes up. Both times are on the same clock.
     */
    fun mayRetry(lastFailedMillis: Long, nowMillis: Long): Boolean =
        lastFailedMillis <= 0L || nowMillis < lastFailedMillis || nowMillis - lastFailedMillis >= RETRY_MILLIS

    fun shouldNotify(latestVersion: String, lastNotifiedVersion: String?): Boolean =
        latestVersion.isNotBlank() && latestVersion != lastNotifiedVersion
}

/** The pure parts of the update check, apart from the network so they can be tested. */
object ReleaseParser {
    private val VERSION = Regex("""^v?(\d+(?:\.\d+)*)""")

    fun parseVersion(raw: String?): List<Int> =
        VERSION.find(raw?.trim().orEmpty())?.groupValues?.get(1)?.split('.')?.map { it.toIntOrNull() ?: 0 } ?: emptyList()

    /** Segment by segment; missing segments count as 0. */
    fun compareVersions(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val diff = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    /** GitHub's asset digest ("sha256:abc…") as lowercase hex, or null. */
    fun parseSha256(digest: String?): String? {
        val value = digest?.trim()?.lowercase() ?: return null
        val hex = value.removePrefix("sha256:")
        return if (value.startsWith("sha256:") && hex.length == 64 && hex.all { it in "0123456789abcdef" }) hex else null
    }

    /** The asset's API address, kept only when it belongs to OtagHome's own repository on api.github.com. */
    fun parseApiUrl(url: String?): String? =
        url?.trim()?.takeIf { it.startsWith(SELF_ASSET_API_PREFIX) && it.length > SELF_ASSET_API_PREFIX.length }

    /** The latest-release reply compared with the installed [current] version. */
    fun status(json: String, current: String): UpdateStatus {
        val release = JSONObject(json)
        val tag = release.optString("tag_name")
        val latest = parseVersion(tag)
        if (latest.isEmpty()) return UpdateStatus.Unavailable
        if (compareVersions(latest, parseVersion(current)) <= 0) return UpdateStatus.UpToDate(current)
        val assets = release.optJSONArray("assets")
        val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith("-release.apk") && it.optString("browser_download_url").isNotBlank() }
            ?.let { ReleaseApk(tag, it.getString("browser_download_url"), it.optLong("size"), parseSha256(it.optString("digest")), parseApiUrl(it.optString("url"))) }
        return UpdateStatus.Available(latest.joinToString("."), current, apk)
    }
}

object SelfUpdate {

    /** Blocking; call off the main thread. */
    fun check(current: String): UpdateStatus = runCatching {
        val connection = (URL(SELF_RELEASE_API_URL).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "OtagHome/$current")
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        try {
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK -> ReleaseParser.status(connection.inputStream.bufferedReader().use { it.readText() }, current)
                HttpURLConnection.HTTP_NOT_FOUND -> UpdateStatus.Unavailable
                else -> UpdateStatus.Failed
            }
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(UpdateStatus.Failed)

    /**
     * Downloads into a .part file and keeps it only when it matches the digest (or the size).
     * When the github.com address fails with an I/O error or a 5xx answer and the release gave the
     * asset's api.github.com address, the same file is fetched once more from there; the digest or
     * size check runs on whichever download succeeded. [open] exists so tests can stand in for the network.
     */
    fun download(
        apk: ReleaseApk,
        target: File,
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
        onProgress: (Int) -> Unit,
    ): Boolean {
        val part = File(target.parentFile, target.name + ".part")
        return runCatching {
            val first = runCatching { fetch(apk.url, null, apk.size, part, onProgress, open) }
            val fetched = first.getOrNull() == HttpURLConnection.HTTP_OK ||
                (apk.apiUrl != null && first.isRetryable() &&
                    fetch(apk.apiUrl, "application/octet-stream", apk.size, part, onProgress, open) == HttpURLConnection.HTTP_OK)
            if (!fetched) return@runCatching part.delete().let { false }
            val valid = apk.sha256?.let { sha256Of(part) == it } ?: (apk.size > 0 && part.length() == apk.size)
            if (valid) part.renameTo(target) else part.delete().let { false }
        }.getOrElse { part.delete(); false }
    }

    /** A broken connection or a server-side error (500 and above) is worth a second address; 404 is not. */
    private fun Result<Int>.isRetryable(): Boolean =
        exceptionOrNull() is IOException || (getOrNull() ?: 0) >= HttpURLConnection.HTTP_INTERNAL_ERROR

    /** Fetches [url] into [part] (truncated first) and returns the HTTP status; the body is read only on 200. */
    private fun fetch(
        url: String,
        accept: String?,
        expectedSize: Long,
        part: File,
        onProgress: (Int) -> Unit,
        open: (URL) -> HttpURLConnection,
    ): Int {
        val connection = open(URL(url)).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            if (accept != null) {
                // The API wants the same identification the update check sends
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "OtagHome/${BuildConfig.VERSION_NAME}")
            }
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) return code
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: expectedSize
            var done = 0L
            connection.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) onProgress(((done * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            return code
        } finally {
            connection.disconnect()
        }
    }

    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Deletes downloaded update APKs and unfinished partial files from [cacheDir]. */
    fun cleanCachedApks(cacheDir: File) {
        runCatching {
            cacheDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith("otaghome-") &&
                    (file.name.endsWith(".apk") || file.name.endsWith(".apk.part"))) {
                    file.delete()
                }
            }
        }
    }

    /** Hands the APK to the system installer; the TV shows its confirmation. */
    fun install(context: Context, apk: File): Boolean {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        var session: PackageInstaller.Session? = null
        return runCatching {
            val id = installer.createSession(params)
            session = installer.openSession(id).also { s ->
                apk.inputStream().use { input ->
                    s.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        s.fsync(output)
                    }
                }
                val pending = PendingIntent.getBroadcast(
                    context, id, Intent(context, InstallResultReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                s.commit(pending.intentSender)
            }
            true
        }.getOrElse {
            runCatching { session?.abandon() }
            false
        }.also { runCatching { session?.close() } }
    }
}

/** A failed install reported by the system installer, for the About window. */
object InstallFailures {
    private val _events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val events = _events.asSharedFlow()
    fun emit() { _events.tryEmit(Unit) }
}

/**
 * Receives the installer's callbacks. Not exported: only the app's own PendingIntent, handed to
 * the system installer, delivers here.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (!SelfUpdateRestartReceiver.keepsRestart(status)) SelfUpdateRestartReceiver.clearPending(context)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let {
                    context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> InstallFailures.emit()
        }
    }
}

/** Reopens OtagHome after it updated itself, only when the update was started from the app. */
class SelfUpdateRestartReceiver : BroadcastReceiver() {
    companion object {
        const val PREFS = "self_update"
        const val KEY_PENDING = "restart_after_update"

        /**
         * False once the installer reports anything but success or the confirmation it still waits
         * for: a failed or cancelled install must not reopen OtagHome after some later update.
         */
        fun keepsRestart(installStatus: Int): Boolean =
            installStatus == PackageInstaller.STATUS_SUCCESS || installStatus == PackageInstaller.STATUS_PENDING_USER_ACTION

        fun clearPending(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PENDING).apply()
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        SelfUpdate.cleanCachedApks(context.cacheDir)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_PENDING, false)) return
        prefs.edit().remove(KEY_PENDING).apply()
        runCatching { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
