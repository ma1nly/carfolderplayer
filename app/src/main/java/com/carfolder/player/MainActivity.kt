package com.carfolder.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import com.carfolder.player.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PlayerPreferences
    private lateinit var scanner: FolderScanner
    private lateinit var adapter: TrackAdapter
    private val scope = MainScope()
    private val handler = Handler(Looper.getMainLooper())

    private var service: PlaybackService? = null
    private var bound = false
    private var seeking = false
    private var shownTrackId: String? = null
    private var artJob: Job? = null
    private var rootPicked = false
    private var rescanRequested = false
    private var restarted = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val connected = (binder as PlaybackService.LocalBinder).service
            service = connected
            connected.player.addListener(playerListener)
            connected.onFolderChanged = { renderFolder() }

            val rootChanged = connected.contentRoot != null && connected.contentRoot != prefs.rootUri
            if (rootPicked || rootChanged) {
                rootPicked = false
                connected.openRoot()
            } else if (rescanRequested) {
                connected.rescan()
            } else if (restarted) {
                connected.startup(play = true, delaySec = 0)
            } else if (connected.player.mediaItemCount == 0 && prefs.rootUri != null) {
                connected.startup(prefs.autoPlay, if (prefs.autoPlay) prefs.startupDelaySec else 0)
            }
            rescanRequested = false
            restarted = false
            renderFolder()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = renderPlayer()
    }

    private val ticker = object : Runnable {
        override fun run() {
            renderProgress()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = PlayerPreferences(this)
        scanner = FolderScanner.get(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = TrackAdapter(scanner, scope) { index ->
            val player = service?.player ?: return@TrackAdapter
            player.seekTo(index, 0)
            player.prepare()
            player.play()
        }
        binding.trackList.layoutManager = LinearLayoutManager(this)
        binding.trackList.adapter = adapter
        binding.trackList.itemAnimator = null
        binding.title.isSelected = true // starts the marquee
        binding.artwork.clipToOutline = true // the XML attribute only works from API 31
        setArtPlaceholder()

        binding.prevFolder.setOnClickListener { service?.switchFolder(-1) }
        binding.nextFolder.setOnClickListener { service?.switchFolder(1) }
        binding.folderName.setOnClickListener { pickFolder() }
        binding.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.previous.setOnClickListener { service?.player?.seekToPrevious() }
        binding.next.setOnClickListener { service?.player?.seekToNext() }
        binding.playPause.setOnClickListener { togglePlay() }
        binding.shuffle.setOnClickListener {
            service?.player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        binding.repeat.setOnClickListener {
            val player = service?.player ?: return@setOnClickListener
            player.repeatMode = when (player.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.elapsed.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                service?.player?.seekTo(bar.progress.toLong())
            }
        })

        if (prefs.rootUri == null) pickRoot()
    }

    /** Requests sent back by the settings screen; applied once the service is bound. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.action) {
            ACTION_RESCAN -> rescanRequested = true
            ACTION_RESTARTED -> restarted = true
        }
    }

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, PlaybackService::class.java)
        startService(intent)
        bound = bindService(intent.setAction(PlaybackService.ACTION_BIND_LOCAL), connection, BIND_AUTO_CREATE)
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        service?.let {
            it.player.removeListener(playerListener)
            it.onFolderChanged = null
        }
        service = null
        if (bound) unbindService(connection)
        bound = false
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    /** While this window has focus, wheel keys arrive here instead of at the media session. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val current = service
        if (current != null && event.keyCode in SKIP_KEYS) {
            if (event.action == KeyEvent.ACTION_DOWN) current.handleKey(event)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun togglePlay() {
        val current = service ?: return
        val player = current.player
        if (player.mediaItemCount == 0) {
            if (prefs.rootUri == null) pickRoot() else current.startup(play = true, delaySec = 0)
        } else if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
            player.play()
        }
    }

    private fun pickRoot() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_ROOT)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode != REQUEST_ROOT || resultCode != RESULT_OK || uri == null) return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.rootUri = uri
        // onActivityResult runs after onStart, so the service may or may not be bound yet.
        val current = service
        if (current != null) current.openRoot() else rootPicked = true
    }

    private fun pickFolder() {
        val tree = prefs.rootUri ?: return pickRoot()
        val start = service?.folder ?: listOf(scanner.rootNode(tree))
        FolderPickerDialog(this, scanner, scope, tree, start) { service?.openFolder(it) }.show()
    }

    private fun renderFolder() {
        val current = service ?: return
        binding.folderName.text = current.folder?.last()?.name
            ?: getString(if (prefs.rootUri == null) R.string.choose_music else R.string.no_folder)
        adapter.submit(current.tracks)
        shownTrackId = "" // forces artwork and highlight to refresh, even with no track
        renderPlayer()
    }

    private fun renderPlayer() {
        val player = service?.player ?: return
        val playing = player.playWhenReady && player.mediaItemCount > 0 &&
            player.playbackState != Player.STATE_ENDED
        binding.playPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        binding.shuffle.isActivated = player.shuffleModeEnabled
        binding.repeat.isActivated = player.repeatMode != Player.REPEAT_MODE_OFF
        binding.repeat.setImageResource(
            if (player.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )

        val item = player.currentMediaItem
        val metadata = item?.mediaMetadata
        val title = metadata?.title ?: getString(R.string.nothing_playing)
        // Re-setting identical text would restart the marquee.
        if (binding.title.text.toString() != title.toString()) binding.title.text = title
        binding.subtitle.text = listOfNotNull(metadata?.artist, metadata?.albumTitle).joinToString(" — ")

        if (item?.mediaId != shownTrackId) {
            shownTrackId = item?.mediaId
            showArtwork(item?.localConfiguration?.uri)
            val index = if (item == null) -1 else player.currentMediaItemIndex
            adapter.setActive(index)
            if (index >= 0) binding.trackList.scrollToPosition((index - 1).coerceAtLeast(0))
        }
        renderProgress()
    }

    private fun showArtwork(uri: Uri?) {
        artJob?.cancel()
        setArtPlaceholder()
        if (uri == null) return
        artJob = scope.launch {
            scanner.artwork(uri)?.let {
                binding.artwork.setPadding(0, 0, 0, 0)
                binding.artwork.scaleType = ImageView.ScaleType.CENTER_CROP
                binding.artwork.setImageBitmap(it)
            }
        }
    }

    private fun setArtPlaceholder() {
        val inset = (32 * resources.displayMetrics.density).toInt()
        binding.artwork.setPadding(inset, inset, inset, inset)
        binding.artwork.scaleType = ImageView.ScaleType.FIT_CENTER
        binding.artwork.setImageResource(R.drawable.ic_music)
    }

    private fun renderProgress() {
        val player = service?.player ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        binding.duration.text = formatTime(duration)
        if (seeking) return
        binding.seekBar.max = duration.toInt()
        binding.seekBar.progress = player.currentPosition.toInt()
        binding.elapsed.text = formatTime(player.currentPosition)
    }

    companion object {
        const val ACTION_RESCAN = "com.carfolder.player.RESCAN"
        const val ACTION_RESTARTED = "com.carfolder.player.RESTARTED"
        private const val REQUEST_ROOT = 1
        private val SKIP_KEYS = intArrayOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }
}

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val hours = total / 3600
    val minutes = total / 60 % 60
    val seconds = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%02d:%02d".format(minutes, seconds)
}
