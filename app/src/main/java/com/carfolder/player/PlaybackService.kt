package com.carfolder.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

class PlaybackService : MediaSessionService() {

    inner class LocalBinder : Binder() {
        val service: PlaybackService get() = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val scope = MainScope()
    private lateinit var prefs: PlayerPreferences
    private lateinit var scanner: FolderScanner
    private lateinit var exo: ExoPlayer
    private lateinit var session: MediaSession

    /** The player the UI drives. Same object the media session exposes. */
    lateinit var player: Player
        private set

    var folder: FolderPath? = null
        private set
    var tracks: List<AudioFile> = emptyList()
        private set

    /** Music root the loaded playlist came from. */
    var contentRoot: Uri? = null
        private set

    /** Set by the visible activity to redraw the playlist. */
    var onFolderChanged: (() -> Unit)? = null

    private var loadJob: Job? = null
    private var startJob: Job? = null
    private var tagJob: Job? = null
    private var enrichedId: String? = null
    private var errorCount = 0

    /** Track and position before the latest short Next/Previous, for long-press bookkeeping. */
    private var beforeSkip: ResumePoint? = null
    private var longPressHandled = false
    private var resumeOnMount = false

    override fun onCreate() {
        super.onCreate()
        prefs = PlayerPreferences(this)
        scanner = FolderScanner.get(this)

        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        exo = ExoPlayer.Builder(this)
            // true = ExoPlayer requests AUDIOFOCUS_GAIN, ducks for navigation prompts,
            // pauses for calls and resumes afterwards.
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        exo.shuffleModeEnabled = prefs.shuffle
        exo.repeatMode = prefs.repeatMode
        exo.addListener(playerListener)
        player = FolderAwarePlayer(exo)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(sessionCallback)
            .build()

        createChannel()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build())
        // The UI binds locally rather than through a MediaController, so register explicitly.
        addSession(session)
        registerStorageReceiver()

        scope.launch {
            while (isActive) {
                delay(SAVE_INTERVAL_MS)
                if (exo.isPlaying) saveState()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_BIND_LOCAL) binder else super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_AUTOPLAY -> {
                showStartingNotification()
                if (exo.mediaItemCount == 0) {
                    startup(play = true, delaySec = prefs.startupDelaySec)
                } else {
                    // Already loaded: a mount or boot event must not override a manual pause.
                    if (resumeOnMount) exo.play()
                    restoreNotification()
                }
                return START_STICKY
            }
            // startForegroundService() from the media button receiver needs an immediate notification.
            Intent.ACTION_MEDIA_BUTTON -> if (!exo.playWhenReady) showStartingNotification()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        // With an empty player Media3 would remove the "Starting…" notification and drop the
        // foreground state in the middle of the startup delay.
        if (startJob?.isActive == true && exo.mediaItemCount == 0) return
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveState()
        if (!exo.playWhenReady || exo.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        saveState()
        unregisterReceiver(storageReceiver)
        scope.cancel()
        session.release()
        exo.release()
        super.onDestroy()
    }

    // ---- Loading folders -------------------------------------------------------------------

    /** Restores the last folder (or the root), retrying while USB storage is still mounting. */
    fun startup(play: Boolean, delaySec: Int) {
        if (startJob?.isActive == true || exo.mediaItemCount > 0) return
        startJob = scope.launch {
            delay(delaySec * 1000L)
            repeat(MOUNT_ATTEMPTS) {
                val tree = prefs.rootUri ?: return@launch giveUp()
                try {
                    val last = prefs.lastSession
                    val root = listOf(scanner.rootNode(tree))
                    var start = last?.folder ?: root
                    val found = try {
                        scanner.firstWithAudio(tree, start)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // If the root can be read, the drive is mounted and the folder is gone.
                        scanner.list(tree, root.last().docId)
                        start = root
                        scanner.firstWithAudio(tree, start)
                    } ?: return@launch giveUp()
                    val point = last?.point?.takeIf { found.first.last().docId == start.last().docId }
                    show(found.first, found.second, point, play)
                    if (!play) restoreNotification()
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Storage not ready", e)
                    delay(MOUNT_RETRY_MS)
                }
            }
            giveUp()
        }
    }

    /** Opens a folder chosen in the picker. Without [trackId] the saved position is used. */
    fun openFolder(path: FolderPath, trackId: String? = null) = load(announce = false) {
        val tree = prefs.rootUri ?: return@load
        val found = scanner.firstWithAudio(tree, path) ?: return@load toast(getString(R.string.no_audio))
        saveState() // before reading, in case the same folder is reopened
        val point = trackId?.let { ResumePoint(it, 0) } ?: savedPoint(found.first)
        show(found.first, found.second, point, play = true)
    }

    /** Next (+1) or previous (-1) folder. */
    fun switchFolder(direction: Int, fromStart: Boolean = false, leaving: ResumePoint? = null) =
        load(announce = true) {
            val tree = prefs.rootUri ?: return@load
            val current = folder ?: return@load
            val found = scanner.adjacent(tree, current, direction)
            if (found == null) {
                // Only one folder with music: auto-advance restarts it.
                if (fromStart) {
                    exo.seekTo(0, 0)
                    exo.play()
                }
                return@load
            }
            if (!fromStart) saveState(leaving)
            show(found.first, found.second, if (fromStart) null else savedPoint(found.first), play = true)
        }

    /** Called after the root directory was changed in settings. */
    fun openRoot() {
        startJob?.cancel()
        loadJob?.cancel()
        exo.stop()
        exo.clearMediaItems()
        folder = null
        tracks = emptyList()
        scanner.clearCache()
        onFolderChanged?.invoke()
        val tree = prefs.rootUri ?: return
        openFolder(listOf(scanner.rootNode(tree)))
    }

    /** Re-reads the current folder from disk, keeping the track, position and play state. */
    fun rescan() {
        scanner.clearCache()
        val path = folder ?: return startup(play = false, delaySec = 0)
        load(announce = false) {
            val tree = prefs.rootUri ?: return@load
            val point = currentPoint()
            val play = exo.playWhenReady
            saveState()
            val found = try {
                scanner.firstWithAudio(tree, path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The folder may have been removed: fall back to the root.
                scanner.firstWithAudio(tree, listOf(scanner.rootNode(tree)))
            } ?: return@load toast(getString(R.string.no_audio))
            val samePlace = found.first.last().docId == path.last().docId
            show(found.first, found.second, point?.takeIf { samePlace }, play)
            toast(getString(R.string.rescanned, found.second.files.size))
        }
    }

    private fun load(announce: Boolean, block: suspend () -> Unit) {
        if (loadJob?.isActive == true) return
        startJob?.cancel()
        loadJob = scope.launch {
            try {
                val before = folder
                block()
                if (announce && folder !== before) folder?.let { toast(it.last().name) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open folder", e)
                toast(getString(R.string.storage_unavailable))
            }
        }
    }

    private fun savedPoint(path: FolderPath): ResumePoint? =
        if (prefs.rememberPosition) prefs.resumePoint(path.last().docId) else null

    private fun show(path: FolderPath, listing: Listing, point: ResumePoint?, play: Boolean) {
        folder = path
        tracks = listing.files
        contentRoot = prefs.rootUri
        enrichedId = null
        errorCount = 0
        beforeSkip = null
        resumeOnMount = false

        val items = listing.files.map { file ->
            val metadata = MediaMetadata.Builder()
                .setTitle(file.baseName)
                .setAlbumTitle(path.last().name)
                .build()
            MediaItem.Builder().setMediaId(file.docId).setUri(file.uri).setMediaMetadata(metadata).build()
        }
        val index = listing.files.indexOfFirst { it.docId == point?.trackId }
        val position = if (index >= 0) point?.positionMs ?: 0L else 0L
        exo.setMediaItems(items, index.coerceAtLeast(0), position)
        exo.prepare()
        exo.playWhenReady = play
        onFolderChanged?.invoke()
    }

    private fun giveUp() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---- State -----------------------------------------------------------------------------

    private fun currentPoint(): ResumePoint? {
        val id = exo.currentMediaItem?.mediaId ?: return null
        val position = if (exo.playbackState == Player.STATE_ENDED) 0L else exo.currentPosition
        return ResumePoint(id, position)
    }

    private fun saveState(override: ResumePoint? = null) {
        // After a read error the player may be skipping blindly; keep the last good position.
        if (errorCount > 0) return
        val path = folder ?: return
        val point = override ?: currentPoint() ?: return
        prefs.lastSession = LastSession(path, point)
        if (prefs.rememberPosition) prefs.saveResumePoint(path.last().docId, point)
    }

    /** Reads tags for the playing track only and publishes them to the session. */
    private fun enrichCurrent() {
        val item = exo.currentMediaItem ?: return
        if (item.mediaId == enrichedId) return
        enrichedId = item.mediaId
        val uri = item.localConfiguration?.uri ?: return
        tagJob?.cancel()
        tagJob = scope.launch {
            val tags = scanner.tags(uri)
            val art = scanner.artwork(uri)?.let(::jpeg)
            // Drop artwork from other items so the session queue stays small over Binder.
            for (i in 0 until exo.mediaItemCount) {
                val other = exo.getMediaItemAt(i)
                if (other.mediaId != item.mediaId && other.mediaMetadata.artworkData != null) {
                    val bare = other.mediaMetadata.buildUpon().setArtworkData(null, null).build()
                    exo.replaceMediaItem(i, other.buildUpon().setMediaMetadata(bare).build())
                }
            }
            val index = exo.currentMediaItemIndex
            val current = exo.currentMediaItem
            if (current?.mediaId != item.mediaId) return@launch
            val metadata = current.mediaMetadata.buildUpon()
                .setTitle(tags.title ?: uriTitle(uri))
                .setArtist(tags.artist)
                .setAlbumTitle(tags.album ?: folder?.last()?.name)
                .setArtworkData(art, art?.let { MediaMetadata.PICTURE_TYPE_FRONT_COVER })
                .build()
            // Same URI, so ExoPlayer updates the item without interrupting playback.
            exo.replaceMediaItem(index, current.buildUpon().setMediaMetadata(metadata).build())
        }
    }

    private fun uriTitle(uri: Uri): String? = tracks.firstOrNull { it.uri == uri }?.baseName

    private fun jpeg(bitmap: Bitmap): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            enrichCurrent()
            saveState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) errorCount = 0
            if (playbackState != Player.STATE_ENDED) return
            val path = folder ?: return
            prefs.clearResumePoint(path.last().docId)
            if (exo.repeatMode == Player.REPEAT_MODE_OFF && prefs.autoAdvance) {
                switchFolder(1, fromStart = true)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) saveState()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            prefs.shuffle = shuffleModeEnabled
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            prefs.repeatMode = repeatMode
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Playback error", error)
            // Skip a broken file, but stop if several fail in a row (drive gone).
            if (++errorCount <= 3 && exo.mediaItemCount > 1) {
                exo.seekTo((exo.currentMediaItemIndex + 1) % exo.mediaItemCount, 0)
                exo.prepare()
            } else {
                exo.pause()
                toast(getString(R.string.cannot_play))
            }
        }
    }

    // ---- Track skipping and hardware keys --------------------------------------------------

    private fun skip(direction: Int) {
        if (exo.mediaItemCount == 0) return
        if (direction > 0) {
            when {
                exo.hasNextMediaItem() -> exo.seekToNextMediaItem()
                prefs.autoAdvance -> switchFolder(1, fromStart = true)
                else -> exo.seekTo(0, 0)
            }
        } else {
            // Restarts the track after 3 s, otherwise goes back one.
            exo.seekToPrevious()
        }
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        exo.play()
    }

    /** Keeps Next/Previous enabled at the ends of a folder, for widgets and keys alike. */
    private inner class FolderAwarePlayer(player: Player) : ForwardingPlayer(player) {
        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().addAll(*SKIP_COMMANDS).build()

        override fun isCommandAvailable(command: Int): Boolean =
            command in SKIP_COMMANDS || super.isCommandAvailable(command)

        override fun seekToNext() = skip(1)
        override fun seekToNextMediaItem() = skip(1)
        override fun seekToPrevious() = skip(-1)
        override fun seekToPreviousMediaItem() = skip(-1)
    }

    /**
     * Handles one hardware key event. Media3 only forwards ACTION_DOWN, so a release can't be
     * seen: the first DOWN skips at once, and an auto-repeat DOWN (button still held) turns
     * that skip into a folder switch.
     */
    fun handleKey(event: KeyEvent): Boolean {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> 1
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (exo.mediaItemCount > 0) return false
                startup(play = true, delaySec = 0)
                return true
            }
            else -> return false
        }
        if (exo.mediaItemCount == 0) {
            startup(play = true, delaySec = 0)
        } else if (event.repeatCount == 0) {
            longPressHandled = false
            beforeSkip = currentPoint()
            skip(direction)
        } else if (prefs.longPressFolders && !longPressHandled) {
            longPressHandled = true
            switchFolder(direction, leaving = beforeSkip)
        }
        return true
    }

    private val sessionCallback = object : MediaSession.Callback {
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            return handleKey(event)
        }
    }

    // ---- USB removal -----------------------------------------------------------------------

    private val storageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val tree = prefs.rootUri ?: return
            val volume = scanner.rootNode(tree).docId.substringBefore(':')
            if (intent.data?.lastPathSegment != volume) return
            if (intent.action == Intent.ACTION_MEDIA_MOUNTED) {
                scanner.clearCache()
                if (resumeOnMount && prefs.autoPlay) {
                    resumeOnMount = false
                    startup(play = true, delaySec = prefs.startupDelaySec)
                }
            } else if (exo.mediaItemCount > 0) {
                // Let go of open files at once, or Android may kill the process on eject.
                resumeOnMount = exo.playWhenReady
                saveState()
                loadJob?.cancel()
                tagJob?.cancel()
                exo.stop()
                exo.clearMediaItems()
                folder = null
                tracks = emptyList()
                scanner.clearCache()
                onFolderChanged?.invoke()
            }
        }
    }

    private fun registerStorageReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addDataScheme("file")
        }
        // Only protected system broadcasts, so no exported flag is needed on Android 14.
        registerReceiver(storageReceiver, filter)
    }

    // ---- Notifications ---------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val channel = NotificationChannel(
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** Satisfies the foreground-service deadline; Media3 replaces it once playback starts. */
    private fun showStartingNotification() {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.starting))
            .build()
        val id = DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(id, notification)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Foreground start refused", e)
        }
    }

    private fun restoreNotification() {
        if (!exo.playWhenReady) stopForeground(STOP_FOREGROUND_REMOVE)
        onUpdateNotification(session, exo.playWhenReady)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    companion object {
        const val ACTION_BIND_LOCAL = "com.carfolder.player.BIND_LOCAL"
        const val ACTION_AUTOPLAY = "com.carfolder.player.AUTOPLAY"
        private const val TAG = "PlaybackService"
        private const val SAVE_INTERVAL_MS = 5_000L
        private const val MOUNT_RETRY_MS = 2_000L
        private const val MOUNT_ATTEMPTS = 15
        private val SKIP_COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )
    }
}
