package com.berkbb.otaghome

import android.Manifest
import android.app.ActivityOptions
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.KeyEvent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** Simplified playback state of a background media session. */
enum class MediaState { PLAYING, BUFFERING, PAUSED, STOPPED }

/** Pure snapshot of a single background media session. */
data class MediaSnapshot(
    val id: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val artist: String,
    val state: MediaState,
    val canPlay: Boolean,
    val canPause: Boolean,
    val canSkipPrevious: Boolean,
    val canSkipNext: Boolean,
    val canStop: Boolean,
    /** True when the player lets a controller move in the track. */
    val canSeek: Boolean = false
)

/**
 * How far the shown session's track is. Kept apart from [MediaSnapshot]: players report it again
 * and again, and only the progress line needs to follow that.
 */
data class MediaPosition(
    /** Where the track was at [positionAtMs], or negative when the player does not tell. */
    val positionMs: Long,
    /** The track's length; 0 or less for live streams and players that do not tell. */
    val durationMs: Long,
    /** How fast the position moves while playing (1 is normal speed). */
    val speed: Float = 1f,
    /** `SystemClock.elapsedRealtime()` when [positionMs] was reported. */
    val positionAtMs: Long = 0L,
    val playing: Boolean = false
)

/** Formatted display lines for a [MediaSnapshot]. */
data class MediaText(val headline: String?, val subtitle: String?)

/** Pure media-session selection, formatting and scaling rules, unit-tested without Android. */
object NowPlayingLogic {

    fun mapState(playbackState: Int?): MediaState = when (playbackState) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING -> MediaState.PLAYING
        // Changing track is a moment of loading, not the end of the session: counted as stopped,
        // the session left the bar for that moment and the bar jumped to another app
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> MediaState.BUFFERING
        PlaybackState.STATE_PAUSED -> MediaState.PAUSED
        else -> MediaState.STOPPED
    }

    /**
     * A number that tells one picture from another by a few of its pixels ([pixel] at x, y), the
     * same for two copies of the same picture. The system hands out a new copy of the album art on
     * every read, so the object itself cannot be the cache key.
     */
    fun artFingerprint(width: Int, height: Int, pixel: (Int, Int) -> Int): Int {
        if (width <= 0 || height <= 0) return 0
        var hash = 31 * width + height
        for (row in 0 until ART_SAMPLES) {
            for (column in 0 until ART_SAMPLES) {
                val x = (width - 1) * column / (ART_SAMPLES - 1)
                val y = (height - 1) * row / (ART_SAMPLES - 1)
                hash = 31 * hash + pixel(x, y)
            }
        }
        return hash
    }

    private const val ART_SAMPLES = 16

    /**
     * True when the Play/Pause button can do what its icon says: pause what is playing, or play
     * what is paused. A session that can only be stopped gets the Stop button alone.
     */
    fun canToggle(snapshot: MediaSnapshot): Boolean = when (snapshot.state) {
        MediaState.PLAYING, MediaState.BUFFERING -> snapshot.canPause
        MediaState.PAUSED -> snapshot.canPlay
        MediaState.STOPPED -> false
    }

    /**
     * Where the track is at [nowMs] (`SystemClock.elapsedRealtime()`): the reported position moved
     * on by the time since, while playing. Null when the player tells no position or no length.
     */
    fun currentPosition(position: MediaPosition, nowMs: Long): Long? {
        if (position.durationMs <= 0L || position.positionMs < 0L) return null
        val moving = position.playing && position.positionAtMs > 0L && nowMs > position.positionAtMs
        // Some players report speed 0 while playing
        val speed = if (position.speed == 0f) 1f else position.speed
        val moved = if (moving) ((nowMs - position.positionAtMs) * speed).toLong() else 0L
        return (position.positionMs + moved).coerceIn(0L, position.durationMs)
    }

    /**
     * [fresh] with the time its position was reported. A player that gives none ([fresh] has
     * `positionAtMs` 0) gets [nowMs], but only once per report: reading the same position of the
     * same session again, still playing or still paused as before, keeps [previous]'s time, or the
     * line would jump back to that position on every reading. Paused and resumed is a new report:
     * the time spent paused must not count as played.
     */
    fun stampPosition(fresh: MediaPosition?, previous: MediaPosition?, sameSession: Boolean, nowMs: Long): MediaPosition? {
        if (fresh == null || fresh.positionAtMs > 0L) return fresh
        val repeated = sameSession && previous != null &&
            previous.positionMs == fresh.positionMs && previous.durationMs == fresh.durationMs &&
            previous.playing == fresh.playing && previous.speed == fresh.speed
        return fresh.copy(positionAtMs = if (repeated) previous!!.positionAtMs else nowMs)
    }

    /** A time as `m:ss`, or `h:mm:ss` from an hour on. */
    fun formatTime(millis: Long): String {
        val total = (millis.coerceAtLeast(0L) / 1000L)
        val hours = total / 3600L
        val minutes = total % 3600L / 60L
        val seconds = total % 60L
        return if (hours > 0L) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(java.util.Locale.ROOT, "%d:%02d", minutes, seconds)
    }

    fun canPlay(actions: Long): Boolean =
        (actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L

    fun canPause(actions: Long): Boolean =
        (actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L

    fun canSkipPrevious(actions: Long): Boolean =
        (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L

    fun canSkipNext(actions: Long): Boolean =
        (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L

    fun canSeek(actions: Long): Boolean =
        (actions and PlaybackState.ACTION_SEEK_TO) != 0L

    /** One press of Rewind or Forward on the bar. */
    const val SEEK_STEP_MS = 10_000L

    /** Presses closer together than this continue from the place last asked for. */
    const val SEEK_CHAIN_MS = 1_500L

    /** Where a step of [deltaMs] from [fromMs] lands, kept inside the track. */
    fun seekTarget(fromMs: Long, deltaMs: Long, durationMs: Long): Long {
        val target = (fromMs + deltaMs).coerceAtLeast(0L)
        return if (durationMs > 0L) target.coerceAtMost(durationMs) else target
    }

    fun canStop(actions: Long): Boolean =
        (actions and PlaybackState.ACTION_STOP) != 0L

    /**
     * Eligible sessions ordered stably by priority: playing first, then buffering, then paused.
     * Excludes OtagHome itself, stopped sessions, and paused sessions the user dismissed.
     */
    fun orderedSessions(
        sessions: List<MediaSnapshot>,
        ownPackage: String,
        dismissedPausedIds: Set<String> = emptySet()
    ): List<MediaSnapshot> {
        val eligible = sessions.filter { session ->
            session.packageName != ownPackage &&
                session.state != MediaState.STOPPED &&
                !(session.state == MediaState.PAUSED && session.id in dismissedPausedIds)
        }
        return eligible.filter { it.state == MediaState.PLAYING } +
            eligible.filter { it.state == MediaState.BUFFERING } +
            eligible.filter { it.state == MediaState.PAUSED }
    }

    /** Picks the highest-priority eligible session. */
    fun pickSession(
        sessions: List<MediaSnapshot>,
        ownPackage: String,
        dismissedPausedIds: Set<String> = emptySet()
    ): MediaSnapshot? = orderedSessions(sessions, ownPackage, dismissedPausedIds).firstOrNull()

    /** Picks [preferredId] from [ordered] if still present, otherwise the first session, paired with its 0-based index. */
    fun pickSelectedSession(ordered: List<MediaSnapshot>, preferredId: String?): Pair<MediaSnapshot, Int>? {
        if (ordered.isEmpty()) return null
        val idx = if (preferredId != null) ordered.indexOfFirst { it.id == preferredId } else -1
        val chosen = if (idx >= 0) idx else 0
        return ordered[chosen] to chosen
    }

    /** Cycles to the next session ID after [currentId] in [ordered]. */
    fun nextSessionId(ordered: List<MediaSnapshot>, currentId: String?): String? {
        if (ordered.isEmpty()) return null
        val idx = if (currentId != null) ordered.indexOfFirst { it.id == currentId } else -1
        val next = if (idx >= 0) (idx + 1) % ordered.size else 0
        return ordered[next].id
    }

    /** Keeps dismissed IDs only while that session still exists in the PAUSED state. */
    fun pruneDismissed(dismissedPausedIds: Set<String>, sessions: List<MediaSnapshot>): Set<String> {
        if (dismissedPausedIds.isEmpty()) return emptySet()
        val pausedIds = sessions.filter { it.state == MediaState.PAUSED }.mapTo(mutableSetOf()) { it.id }
        return dismissedPausedIds.filterTo(mutableSetOf()) { it in pausedIds }
    }

    /** Formats the primary line and a deduplicated secondary line ("artist · app"). */
    fun formatDisplay(title: String, artist: String, appLabel: String): MediaText {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val cleanApp = appLabel.trim()
        val headline = cleanTitle.ifEmpty { cleanArtist }.ifEmpty { cleanApp }.ifEmpty { null }
        val subtitleParts = mutableListOf<String>()
        for (candidate in listOf(cleanArtist, cleanApp)) {
            if (candidate.isEmpty()) continue
            if (headline != null && candidate.equals(headline, ignoreCase = true)) continue
            if (subtitleParts.any { it.equals(candidate, ignoreCase = true) }) continue
            subtitleParts.add(candidate)
        }
        val subtitle = subtitleParts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        return MediaText(headline = headline, subtitle = subtitle)
    }

    /** Target dimensions that fit within [maxEdge] while preserving aspect ratio. */
    fun scaledSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxEdge <= 0) return 0 to 0
        if (width <= maxEdge && height <= maxEdge) return width to height
        val ratio = maxEdge.toDouble() / maxOf(width, height)
        val scaledWidth = if (width >= height) maxEdge else (width * ratio).roundToInt().coerceIn(1, maxEdge)
        val scaledHeight = if (height >= width) maxEdge else (height * ratio).roundToInt().coerceIn(1, maxEdge)
        return scaledWidth to scaledHeight
    }
}

/** Pure helpers for Notification Access settings and platform capability checks. */
object MediaAccess {
    const val ENABLED_LISTENERS_KEY = "enabled_notification_listeners"

    fun hasListener(enabled: String?, service: String): Boolean =
        enabled.orEmpty().split(':').any { it.isNotBlank() && sameComponent(it, service) }

    fun withoutListener(enabled: String?, service: String): String =
        enabled.orEmpty()
            .split(':')
            .filter { it.isNotBlank() && !sameComponent(it, service) }
            .joinToString(":")

    /**
     * Direct `Settings.Secure` writes only sync with NotificationManager on Android 8.0–8.1 (API 26–27).
     * API 28+ requires the Notification Access settings screen or `cmd notification allow_listener`.
     */
    fun canSwitchDirectly(sdkInt: Int, hasWriteSecureSettings: Boolean): Boolean =
        sdkInt < 28 && hasWriteSecureSettings

    fun adbCommand(sdkInt: Int, packageName: String, componentFlat: String): String =
        if (sdkInt >= 28) "adb shell cmd notification allow_listener $componentFlat"
        else "adb shell pm grant $packageName ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    private fun sameComponent(a: String, b: String): Boolean =
        fullName(a).equals(fullName(b), ignoreCase = true)

    private fun fullName(component: String): String {
        val pkg = component.substringBefore('/')
        val cls = component.substringAfter('/', "")
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else component
    }
}

internal fun Context.mediaListenerComponent(): ComponentName =
    ComponentName(this, MediaListenerService::class.java)

internal fun Context.hasNotificationAccess(): Boolean {
    val component = mediaListenerComponent()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        return runCatching {
            getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(component) == true
        }.getOrDefault(false)
    }
    val enabled = runCatching {
        Settings.Secure.getString(contentResolver, MediaAccess.ENABLED_LISTENERS_KEY)
    }.getOrNull()
    return MediaAccess.hasListener(enabled, component.flattenToString())
}

/** Notification Access screen in TV settings, or null when absent or backed by Google's stub. */
internal fun Context.notificationAccessScreen(): Intent? =
    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).takeIf(::hasRealScreenFor)

/** Turns on Notification Access directly on API 26–27 when allowed via `WRITE_SECURE_SETTINGS`. */
internal fun Context.turnOnNotificationAccessDirect(): Boolean {
    if (!MediaAccess.canSwitchDirectly(Build.VERSION.SDK_INT, canSwitchHomeOverride())) return false
    return runCatching {
        val service = mediaListenerComponent().flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, MediaAccess.ENABLED_LISTENERS_KEY)
        Settings.Secure.putString(
            contentResolver,
            MediaAccess.ENABLED_LISTENERS_KEY,
            HomeOverride.withService(enabled, service)
        )
    }.isSuccess
}

internal fun Context.mediaAccessAdbCommand(): String =
    MediaAccess.adbCommand(Build.VERSION.SDK_INT, packageName, mediaListenerComponent().flattenToString())

/**
 * Minimal NotificationListenerService required by Android so OtagHome can query
 * `MediaSessionManager.getActiveSessions`. Reads no notifications and stores nothing.
 */
class MediaListenerService : NotificationListenerService() {

    companion object {
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
    }

    override fun onListenerConnected() {
        _connected.value = true
    }

    override fun onListenerDisconnected() {
        _connected.value = false
    }

    override fun onDestroy() {
        _connected.value = false
        super.onDestroy()
    }
}

/** What the home screen's media bar currently displays. */
sealed interface NowPlaying {
    val isMuted: Boolean

    data class Session(
        val snapshot: MediaSnapshot,
        val headline: String?,
        val subtitle: String?,
        val artwork: ImageBitmap?,
        val sessionIndex: Int = 0,
        val sessionCount: Int = 1,
        override val isMuted: Boolean = false
    ) : NowPlaying

    data class Fallback(
        val isPlaying: Boolean,
        override val isMuted: Boolean = false
    ) : NowPlaying
}

/**
 * Watches background media playback on the main thread. Uses `MediaSessionManager` when Notification
 * Access is granted, or falls back to `AudioManager.AudioPlaybackCallback` + media key events so
 * basic Play/Pause/Stop controls work out of the box without special permissions.
 */
internal class NowPlayingMonitor(context: Context) {

    private data class ArtworkKey(
        val id: String,
        val packageName: String,
        val title: String,
        val artist: String,
        val fingerprint: Int,
        val width: Int,
        val height: Int
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaSessionManager = appContext.getSystemService(MediaSessionManager::class.java)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val listenerComponent = appContext.mediaListenerComponent()

    private val _state = MutableStateFlow<NowPlaying?>(null)
    val state: StateFlow<NowPlaying?> = _state.asStateFlow()

    private val _hasAccess = MutableStateFlow(appContext.hasNotificationAccess())
    val hasAccess: StateFlow<Boolean> = _hasAccess.asStateFlow()

    /** Progress of the session on the bar; null when there is none or the player tells none. */
    private val _position = MutableStateFlow<MediaPosition?>(null)
    private var positionSessionId: String? = null
    val position: StateFlow<MediaPosition?> = _position.asStateFlow()

    private var enabled = false
    private var foreground = false
    private var sessionListenerRegistered = false
    private var audioCallbackRegistered = false
    private var volumeReceiverRegistered = false
    private var activeController: MediaController? = null
    private var trackedControllers: List<Pair<MediaController, MediaController.Callback>> = emptyList()
    private var dismissedPausedIds: Set<String> = emptySet()
    private var preferredSessionId: String? = null
    private val appLabelCache = mutableMapOf<String, String>()
    private var cachedArtworkKey: ArtworkKey? = null
    private var cachedArtwork: ImageBitmap? = null

    private var fallbackPausedByUser = false
    private var lastFallbackUserActionAt = 0L

    private val fallbackRecheck = Runnable {
        if (enabled && foreground && !sessionListenerRegistered) {
            evaluateFallback(fromRefresh = false)
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        if (enabled && foreground && sessionListenerRegistered) {
            applyControllers(controllers)
        }
    }

    private val audioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            if (!enabled || !foreground || sessionListenerRegistered) return
            evaluateFallback(fromRefresh = false)
            mainHandler.removeCallbacks(fallbackRecheck)
            mainHandler.postDelayed(fallbackRecheck, FALLBACK_RECHECK_MS)
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (enabled && foreground) refreshMuteState()
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        if (!enabled) {
            stopMonitoring()
            _state.value = null
            _hasAccess.value = appContext.hasNotificationAccess()
        } else {
            refresh()
        }
    }

    fun setForeground(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        if (foreground) {
            refresh()
        } else {
            pauseMonitoring()
        }
    }

    fun refresh() {
        val access = appContext.hasNotificationAccess()
        _hasAccess.value = access
        if (!enabled) {
            stopMonitoring()
            _state.value = null
            return
        }
        if (!foreground) {
            pauseMonitoring()
            return
        }
        registerVolumeReceiver()
        if (access) {
            unregisterAudioCallback()
            if (!sessionListenerRegistered) {
                if (!registerSessionListener()) {
                    _hasAccess.value = false
                    registerAudioCallback()
                    evaluateFallback(fromRefresh = true)
                }
            } else {
                val current = runCatching { mediaSessionManager?.getActiveSessions(listenerComponent) }.getOrNull()
                if (current != null) {
                    applyControllers(current)
                } else {
                    unregisterSessionListener()
                    _hasAccess.value = false
                    registerAudioCallback()
                    evaluateFallback(fromRefresh = true)
                }
            }
        } else {
            unregisterSessionListener()
            registerAudioCallback()
            evaluateFallback(fromRefresh = true)
        }
    }

    fun togglePlayPause() {
        val current = _state.value ?: return
        when (current) {
            is NowPlaying.Session -> {
                val controls = activeController?.transportControls ?: return
                when (current.snapshot.state) {
                    // Without pause the bar shows no Play/Pause button (NowPlayingLogic.canToggle); the
                    // remote's own Play/Pause key still ends up here and stops such a stream
                    MediaState.PLAYING, MediaState.BUFFERING -> {
                        if (current.snapshot.canPause) controls.pause()
                        else if (current.snapshot.canStop) controls.stop()
                    }
                    MediaState.PAUSED -> if (current.snapshot.canPlay) controls.play()
                    MediaState.STOPPED -> Unit
                }
            }
            is NowPlaying.Fallback -> {
                val nextPlaying = !current.isPlaying
                fallbackPausedByUser = !nextPlaying
                lastFallbackUserActionAt = SystemClock.uptimeMillis()
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                _state.value = NowPlaying.Fallback(isPlaying = nextPlaying, isMuted = isStreamMuted())
                mainHandler.removeCallbacks(fallbackRecheck)
                mainHandler.postDelayed(fallbackRecheck, FALLBACK_ACTION_RECHECK_MS)
            }
        }
    }

    fun skipPrevious() {
        if (_state.value is NowPlaying.Session) {
            activeController?.transportControls?.skipToPrevious()
        }
    }

    fun skipNext() {
        if (_state.value is NowPlaying.Session) {
            activeController?.transportControls?.skipToNext()
        }
    }

    private var lastSeekTargetMs = 0L
    private var lastSeekAtMs = 0L
    private var lastSeekSessionId: String? = null

    /**
     * Moves [deltaMs] in the track of the session on the bar; false when that cannot be done (the
     * player does not allow it, or tells no position). Quick presses add up: the position a player
     * reports lags behind a place just asked for.
     */
    fun seekBy(deltaMs: Long): Boolean {
        val session = _state.value as? NowPlaying.Session ?: return false
        val position = _position.value ?: return false
        val controls = activeController?.transportControls ?: return false
        if (!session.snapshot.canSeek) return false
        val now = SystemClock.elapsedRealtime()
        val chained = lastSeekSessionId == session.snapshot.id && now - lastSeekAtMs < NowPlayingLogic.SEEK_CHAIN_MS
        val from = if (chained) lastSeekTargetMs else NowPlayingLogic.currentPosition(position, now) ?: return false
        val target = NowPlayingLogic.seekTarget(from, deltaMs, position.durationMs)
        lastSeekTargetMs = target
        lastSeekAtMs = now
        lastSeekSessionId = session.snapshot.id
        return runCatching { controls.seekTo(target) }.isSuccess
    }

    fun switchSession() {
        if (!enabled || !foreground || !sessionListenerRegistered) return
        val sessions = readSessions()
        val ordered = NowPlayingLogic.orderedSessions(sessions.map { it.snapshot }, appContext.packageName, dismissedPausedIds)
        if (ordered.size <= 1) return
        val currentId = (_state.value as? NowPlaying.Session)?.snapshot?.id ?: preferredSessionId
        preferredSessionId = NowPlayingLogic.nextSessionId(ordered, currentId)
        evaluateTrackedControllers(sessions)
    }

    fun toggleMute() {
        runCatching {
            audioManager?.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_TOGGLE_MUTE,
                AudioManager.FLAG_SHOW_UI
            )
        }
        refreshMuteState()
    }

    fun stopOrDismiss() {
        val current = _state.value ?: return
        when (current) {
            is NowPlaying.Session -> {
                val snapshot = current.snapshot
                if (snapshot.canStop) {
                    activeController?.transportControls?.stop()
                }
                if (snapshot.state == MediaState.PAUSED || !snapshot.canStop) {
                    dismissedPausedIds = dismissedPausedIds + snapshot.id
                    evaluateTrackedControllers()
                }
            }
            is NowPlaying.Fallback -> {
                if (current.isPlaying) {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP)
                }
                fallbackPausedByUser = false
                lastFallbackUserActionAt = 0L
                mainHandler.removeCallbacks(fallbackRecheck)
                _state.value = null
            }
        }
    }

    /**
     * Opens the app of the session on the bar. With [expectedPackage], only when that is still the
     * app on the bar: a PIN entered for one app must not open another that took its place meanwhile.
     */
    fun openApp(expectedPackage: String? = null): Boolean {
        val session = _state.value as? NowPlaying.Session ?: return false
        if (expectedPackage != null && session.snapshot.packageName != expectedPackage) return false
        val pending = activeController?.sessionActivity
        if (pending != null && sendSessionActivity(pending)) return true
        val pm = appContext.packageManager
        val launch = pm.getLeanbackLaunchIntentForPackage(session.snapshot.packageName)
            ?: pm.getLaunchIntentForPackage(session.snapshot.packageName)
            ?: return false
        return runCatching {
            appContext.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    fun clear() {
        enabled = false
        foreground = false
        stopMonitoring()
        _state.value = null
    }

    private fun pauseMonitoring() {
        unregisterSessionListener()
        unregisterAudioCallback()
        unregisterVolumeReceiver()
        mainHandler.removeCallbacks(fallbackRecheck)
    }

    private fun stopMonitoring() {
        pauseMonitoring()
        fallbackPausedByUser = false
        lastFallbackUserActionAt = 0L
        dismissedPausedIds = emptySet()
        preferredSessionId = null
        cachedArtworkKey = null
        cachedArtwork = null
    }

    private fun registerSessionListener(): Boolean {
        val mgr = mediaSessionManager ?: return false
        return runCatching {
            mgr.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, mainHandler)
            sessionListenerRegistered = true
            val current = mgr.getActiveSessions(listenerComponent)
            applyControllers(current)
            true
        }.getOrElse {
            unregisterSessionListener()
            false
        }
    }

    private fun unregisterSessionListener() {
        clearTrackedControllers()
        if (sessionListenerRegistered) {
            runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
            sessionListenerRegistered = false
        }
        activeController = null
        _position.value = null
    }

    private fun registerAudioCallback() {
        if (audioCallbackRegistered) return
        val mgr = audioManager ?: return
        runCatching {
            mgr.registerAudioPlaybackCallback(audioPlaybackCallback, mainHandler)
            audioCallbackRegistered = true
        }
    }

    private fun unregisterAudioCallback() {
        mainHandler.removeCallbacks(fallbackRecheck)
        if (audioCallbackRegistered) {
            runCatching { audioManager?.unregisterAudioPlaybackCallback(audioPlaybackCallback) }
            audioCallbackRegistered = false
        }
    }

    private fun registerVolumeReceiver() {
        if (volumeReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_STREAM_MUTE_CHANGED)
            addAction(ACTION_VOLUME_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(appContext, volumeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            volumeReceiverRegistered = true
        }
    }

    private fun unregisterVolumeReceiver() {
        if (volumeReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(volumeReceiver) }
            volumeReceiverRegistered = false
        }
    }

    private fun isStreamMuted(): Boolean =
        runCatching { audioManager?.isStreamMute(AudioManager.STREAM_MUSIC) == true }.getOrDefault(false)

    private fun refreshMuteState() {
        val muted = isStreamMuted()
        _state.value = when (val current = _state.value) {
            is NowPlaying.Session -> if (current.isMuted == muted) current else current.copy(isMuted = muted)
            is NowPlaying.Fallback -> if (current.isMuted == muted) current else current.copy(isMuted = muted)
            null -> null
        }
    }

    private fun clearTrackedControllers() {
        trackedControllers.forEach { (controller, callback) ->
            runCatching { controller.unregisterCallback(callback) }
        }
        trackedControllers = emptyList()
    }

    private fun applyControllers(controllers: List<MediaController>?) {
        clearTrackedControllers()
        val list = controllers.orEmpty()
        trackedControllers = list.map { controller ->
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    if (enabled && sessionListenerRegistered) evaluateTrackedControllers()
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    if (enabled && sessionListenerRegistered) evaluateTrackedControllers()
                }

                override fun onSessionDestroyed() {
                    if (!enabled || !sessionListenerRegistered) return
                    runCatching { controller.unregisterCallback(this) }
                    trackedControllers = trackedControllers.filterNot { it.first === controller }
                    evaluateTrackedControllers()
                }
            }
            runCatching { controller.registerCallback(callback, mainHandler) }
            controller to callback
        }
        evaluateTrackedControllers()
    }

    /** [sessions] as just read by the caller, or read here. */
    private fun evaluateTrackedControllers(sessions: List<TrackedSession> = readSessions()) {
        val snapshots = sessions.map { it.snapshot }
        dismissedPausedIds = NowPlayingLogic.pruneDismissed(dismissedPausedIds, snapshots)
        val ordered = NowPlayingLogic.orderedSessions(snapshots, appContext.packageName, dismissedPausedIds)
        val selection = NowPlayingLogic.pickSelectedSession(ordered, preferredSessionId)
        if (selection == null) {
            preferredSessionId = null
            activeController = null
            _position.value = null
            _state.value = null
            return
        }
        val (picked, index) = selection
        preferredSessionId = picked.id
        val session = sessions.firstOrNull { it.snapshot.id == picked.id }
        activeController = session?.controller
        _position.value = NowPlayingLogic.stampPosition(
            fresh = session?.position,
            previous = _position.value,
            sameSession = positionSessionId == picked.id,
            nowMs = SystemClock.elapsedRealtime()
        )
        positionSessionId = picked.id
        val metadata = session?.metadata
        val display = NowPlayingLogic.formatDisplay(picked.title, picked.artist, picked.appLabel)
        val artwork = extractArtwork(picked, metadata)
        _state.value = NowPlaying.Session(
            snapshot = picked,
            headline = display.headline,
            subtitle = display.subtitle,
            artwork = artwork,
            sessionIndex = index,
            sessionCount = ordered.size,
            isMuted = isStreamMuted()
        )
    }

    /** One tracked session as read now; its metadata is read once and shared with the artwork. */
    private class TrackedSession(
        val controller: MediaController,
        val snapshot: MediaSnapshot,
        val metadata: MediaMetadata?,
        val position: MediaPosition?
    )

    private fun readSessions(): List<TrackedSession> = trackedControllers.map { (controller, _) ->
        val metadata = runCatching { controller.metadata }.getOrNull()
        val playback = runCatching { controller.playbackState }.getOrNull()
        TrackedSession(controller, toSnapshot(controller, metadata, playback), metadata, toPosition(metadata, playback))
    }

    private fun toPosition(metadata: MediaMetadata?, playback: PlaybackState?): MediaPosition? {
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val position = playback?.position ?: -1L
        if (duration <= 0L || position < 0L) return null
        return MediaPosition(
            positionMs = position,
            durationMs = duration,
            speed = playback?.playbackSpeed ?: 1f,
            // 0 when the player gives no time for its position; NowPlayingLogic.stampPosition fills it
            positionAtMs = playback?.lastPositionUpdateTime?.coerceAtLeast(0L) ?: 0L,
            // Plain playing only: winding forward or back, the position is the player's to tell
            playing = playback?.state == PlaybackState.STATE_PLAYING
        )
    }

    private fun toSnapshot(controller: MediaController, metadata: MediaMetadata?, playback: PlaybackState?): MediaSnapshot {
        val pkg = controller.packageName
        val actions = playback?.actions ?: 0L
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: ""
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: ""
        return MediaSnapshot(
            id = "$pkg#${controller.sessionToken.hashCode()}",
            packageName = pkg,
            appLabel = appLabel(pkg),
            title = title,
            artist = artist,
            state = NowPlayingLogic.mapState(playback?.state),
            canPlay = NowPlayingLogic.canPlay(actions),
            canPause = NowPlayingLogic.canPause(actions),
            canSkipPrevious = NowPlayingLogic.canSkipPrevious(actions),
            canSkipNext = NowPlayingLogic.canSkipNext(actions),
            canStop = NowPlayingLogic.canStop(actions),
            canSeek = NowPlayingLogic.canSeek(actions)
        )
    }

    private fun appLabel(packageName: String): String = appLabelCache.getOrPut(packageName) {
        val pm = appContext.packageManager
        runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: packageName
    }

    private fun extractArtwork(snapshot: MediaSnapshot, metadata: MediaMetadata?): ImageBitmap? {
        val raw = runCatching {
            metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        }.getOrNull()?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        val key = ArtworkKey(
            id = snapshot.id,
            packageName = snapshot.packageName,
            title = snapshot.title,
            artist = snapshot.artist,
            // Every read hands out a new copy of the same picture, so the pixels identify it, not the
            // object. A hardware bitmap gives no pixels: there the object is the key again, which
            // renders more often than needed but never keeps an old picture.
            fingerprint = raw?.let { bitmap ->
                runCatching { NowPlayingLogic.artFingerprint(bitmap.width, bitmap.height, bitmap::getPixel) }
                    .getOrElse { System.identityHashCode(bitmap) }
            } ?: 0,
            width = raw?.width ?: 0,
            height = raw?.height ?: 0
        )
        if (key == cachedArtworkKey) return cachedArtwork
        val rendered = if (raw != null) {
            renderMetadataBitmap(raw)
        } else {
            runCatching {
                appContext.packageManager.getApplicationIcon(snapshot.packageName)
                    .toBitmap(FALLBACK_ICON_PX, FALLBACK_ICON_PX)
                    .asImageBitmap()
            }.getOrNull()
        }
        cachedArtworkKey = key
        cachedArtwork = rendered
        return rendered
    }

    private fun renderMetadataBitmap(raw: Bitmap): ImageBitmap? = runCatching {
        val (targetW, targetH) = NowPlayingLogic.scaledSize(raw.width, raw.height, MAX_ARTWORK_PX)
        if (targetW <= 0 || targetH <= 0) return null
        val bitmap = when {
            targetW != raw.width || targetH != raw.height -> Bitmap.createScaledBitmap(raw, targetW, targetH, true)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && raw.config == Bitmap.Config.HARDWARE ->
                raw.copy(Bitmap.Config.ARGB_8888, false)
            else -> raw
        }
        bitmap?.asImageBitmap()
    }.getOrNull()

    private fun evaluateFallback(fromRefresh: Boolean) {
        val active = runCatching { audioManager?.isMusicActive == true }.getOrDefault(false)
        val elapsed = SystemClock.uptimeMillis() - lastFallbackUserActionAt
        if (active) {
            if (fallbackPausedByUser && elapsed < FALLBACK_GRACE_MS) {
                return
            }
            fallbackPausedByUser = false
            _state.value = NowPlaying.Fallback(isPlaying = true, isMuted = isStreamMuted())
            return
        }
        if (fromRefresh) {
            fallbackPausedByUser = false
            _state.value = null
            return
        }
        if (fallbackPausedByUser) {
            _state.value = NowPlaying.Fallback(isPlaying = false, isMuted = isStreamMuted())
        } else if (elapsed >= FALLBACK_GRACE_MS) {
            _state.value = null
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val mgr = audioManager ?: return
        runCatching {
            mgr.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            mgr.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    private fun sendSessionActivity(pendingIntent: PendingIntent): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val options = ActivityOptions.makeBasic().apply {
                val mode = if (Build.VERSION.SDK_INT >= 36) {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                } else {
                    @Suppress("DEPRECATION")
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                setPendingIntentBackgroundActivityStartMode(mode)
            }.toBundle()
            pendingIntent.send(appContext, 0, null, null, null, null, options)
        } else {
            pendingIntent.send()
        }
    }.isSuccess

    private companion object {
        const val MAX_ARTWORK_PX = 192
        const val FALLBACK_ICON_PX = 96
        const val FALLBACK_RECHECK_MS = 350L
        const val FALLBACK_ACTION_RECHECK_MS = 500L
        const val FALLBACK_GRACE_MS = 1_000L
        const val ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    }
}
