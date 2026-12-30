package me.zhanghai.android.files.viewer.video

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.widget.SeekBar
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.VideoPlayerActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import org.videolan.libvlc.LibVLC
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt

/** Plays a video with libVLC, which brings its own decoders, so WMV, AVI or DTS work too. */
class VideoPlayerActivity : AppActivity() {
    private lateinit var binding: VideoPlayerActivityBinding

    /** The video as a file of this app, or null for an address that only the player reads. */
    private var path: Path? = null

    /** The address another screen gave for the video, until a different video is chosen. */
    private var data: Uri? = null

    /** When the screen was opened, until the first picture, for the time log. */
    private var openedAt = 0L
    private var engineReadyMillis = 0L
    private var player: VideoBackend? = null
    /** Set once ExoPlayer can't show this video or its subtitles. */
    private var isVlcRequired = false
    private var startJob: Job? = null
    private var subtitleJob: Job? = null

    private var position = 0L
    private var length = 0L
    private var playWhenReady = true
    private var isEnded = false
    private var hasStartedPlaying = false
    private var isSeeking = false

    /** The names of the subtitle files in the folder of the video. */
    private var subtitleNames = emptyList<String>()
    private var subtitleName: String? = null
    /** The names of the videos in the folder, in the order they are played. */
    private var videoNames = emptyList<String>()
    private var isFolderListed = false

    private var speed = 1f

    private val positionStore by lazy { VideoPositionStore(this) }
    private lateinit var gestures: VideoGestures

    private val handler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable { setControlsVisible(false) }
    private val hideRestartRunnable = Runnable { binding.restartButton.isVisible = false }
    private val hideGestureRunnable = Runnable { binding.gestureText.isVisible = false }
    private val playNextRunnable = Runnable { openNeighbor(1) }

    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            pause()
        }
    }

    // Don't suddenly play aloud when headphones are unplugged.
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            pause()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        openedAt = SystemClock.elapsedRealtime()
        binding = VideoPlayerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, binding.root).systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ViewCompat.setOnApplyWindowInsetsListener(binding.controlsLayout) { view, insets ->
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        volumeControlStream = AudioManager.STREAM_MUSIC

        path = intent.extraPath
        data = intent.data
        if (path == null && data == null) {
            finish()
            return
        }
        if (savedInstanceState != null) {
            savedInstanceState.getString(KEY_PATH_URI)?.let {
                // Another video of the folder was chosen.
                path = Paths.get(URI.create(it))
                data = null
            }
            speed = savedInstanceState.getFloat(KEY_SPEED, 1f)
            position = savedInstanceState.getLong(KEY_POSITION)
            playWhenReady = savedInstanceState.getBoolean(KEY_PLAY_WHEN_READY, true)
            subtitleName = savedInstanceState.getString(KEY_SUBTITLE_NAME)
        }
        updateTitle()

        gestures = VideoGestures(binding.touchView, gestureListener)
        binding.touchView.setOnClickListener {
            setControlsVisible(!binding.controlsLayout.isVisible)
        }
        binding.previousButton.setOnClickListener { openNeighbor(-1) }
        binding.nextButton.setOnClickListener { openNeighbor(1) }
        binding.speedButton.setOnClickListener { chooseSpeed() }
        binding.restartButton.setOnClickListener {
            binding.restartButton.isVisible = false
            seekTo(0)
        }
        binding.backButton.setOnClickListener { finish() }
        binding.playButton.setOnClickListener { togglePlay() }
        binding.rewindButton.setOnClickListener { seekBy(-SEEK_STEP_MILLIS) }
        binding.forwardButton.setOnClickListener { seekBy(SEEK_STEP_MILLIS) }
        binding.rotateButton.setOnClickListener { rotate() }
        binding.subtitleButton.setOnClickListener { chooseSubtitle() }
        binding.audioButton.setOnClickListener { chooseAudio() }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.positionText.text = formatTime(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isSeeking = true
                handler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isSeeking = false
                seekTo(seekBar.progress.toLong())
                scheduleHideControls()
            }
        })
        updateSpeedButton()
        updateNeighborButtons()
        updateControls()
        setControlsVisible(true)
        if (savedInstanceState == null) {
            resumeWhereLeft()
        }
    }

    private fun updateTitle() {
        binding.titleText.text = path?.fileName?.toString() ?: data?.lastPathSegment
    }

    /** The name under which the position in the video is remembered. */
    private val positionKey: String
        get() = data?.takeIf { path == null }?.toString() ?: path!!.toUri().toString()

    private fun resumeWhereLeft() {
        handler.removeCallbacks(hideRestartRunnable)
        position = positionStore.load(positionKey)
        binding.restartButton.isVisible = position > 0
        if (position > 0) {
            binding.restartButton.text =
                getString(R.string.video_player_resumed_format, formatTime(position))
            handler.postDelayed(hideRestartRunnable, RESTART_BUTTON_DELAY_MILLIS)
        }
    }

    private fun savePosition() {
        positionStore.save(positionKey, position, length)
    }

    override fun onStart() {
        super.onStart()

        if (path == null && intent.data == null) {
            return
        }
        ContextCompat.registerReceiver(
            this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (!isEnded) {
            startPlayer()
        }
    }

    override fun onStop() {
        super.onStop()

        handler.removeCallbacks(playNextRunnable)
        // The video may still be on its way to being opened.
        startJob?.cancel()

        if (path == null && intent.data == null) {
            return
        }
        unregisterReceiver(noisyReceiver)
        releasePlayer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putLong(KEY_POSITION, position)
        outState.putBoolean(KEY_PLAY_WHEN_READY, playWhenReady)
        outState.putString(KEY_SUBTITLE_NAME, subtitleName)
        outState.putFloat(KEY_SPEED, speed)
        if (data == null) {
            path?.let { outState.putString(KEY_PATH_URI, it.toUri().toString()) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        ViewCompat.requestApplyInsets(binding.controlsLayout)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        // A dialog brings the system bars back.
        if (hasFocus && this::binding.isInitialized && !binding.controlsLayout.isVisible) {
            setControlsVisible(false)
        }
    }

    private fun startPlayer() {
        startJob?.cancel()
        startJob = lifecycleScope.launch {
            var opened: ParcelFileDescriptor? = null
            try {
                val linuxFile = path?.takeIf { it.isLinuxPath }?.toFile()
                // ExoPlayer for the common files of this phone, VLC for everything else.
                if (linuxFile != null && !isVlcRequired && ExoBackend.canTry(linuxFile.name)) {
                    listFolder()
                    val subtitle = subtitleName
                        ?: VideoSubtitles.findFor(linuxFile.name, subtitleNames)
                    if (subtitle == null || ExoBackend.canShowSubtitle(subtitle)) {
                        createExoPlayer(linuxFile, subtitle?.let { prepareSubtitleFile(path!!, it) })
                        return@launch
                    }
                }
                var uri: Uri? = null
                if (linuxFile == null) {
                    val source = data ?: path!!.fileProviderUri
                    if (source.scheme == "content") {
                        // Files on servers are read through the descriptor as they are needed.
                        withContext(Dispatchers.IO) {
                            opened = contentResolver.openFileDescriptor(source, "r")
                                ?: throw IOException("Cannot open $source")
                        }
                    } else {
                        uri = source
                    }
                }
                // Making the engine takes long the first time.
                val libVlc = withContext(Dispatchers.IO) { VideoEngine.get() }
                logStartTime("engine ready")
                engineReadyMillis = SystemClock.elapsedRealtime() - openedAt
                createVlcPlayer(libVlc, linuxFile, uri, opened)
                // The player owns it now.
                opened = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showError(e.toString())
            } finally {
                opened?.close()
            }
        }
    }

    private fun createExoPlayer(file: File, subtitle: File?) {
        releasePlayer()
        binding.videoLayout.isVisible = false
        binding.exoView.isVisible = true
        prepareScreen()
        engineReadyMillis = SystemClock.elapsedRealtime() - openedAt
        player = ExoBackend(
            this, binding.exoView, file, subtitle, position, playWhenReady, backendListener
        )
        onPlayRequested()
    }

    private fun createVlcPlayer(
        libVlc: LibVLC,
        file: File?,
        uri: Uri?,
        opened: ParcelFileDescriptor?
    ) {
        releasePlayer()
        binding.exoView.isVisible = false
        binding.videoLayout.isVisible = true
        prepareScreen()
        player = VlcBackend(
            libVlc, binding.videoLayout, file, uri, opened, position, backendListener
        )
        onPlayRequested()
    }

    private fun prepareScreen() {
        hasStartedPlaying = false
        isEnded = false
        binding.errorText.isVisible = false
        if (playWhenReady) {
            requestAudioFocus()
        }
    }

    private fun onPlayRequested() {
        logStartTime("play requested")
        updateControls()
    }

    private fun logStartTime(step: String) {
        if (VideoEngine.IS_TIME_LOG_ON && openedAt != 0L) {
            Log.i(VideoEngine.LOG_TAG, "$step at ${SystemClock.elapsedRealtime() - openedAt} ms")
        }
    }

    // For finding out why a video starts late. To be removed once that is settled.
    private fun showStartTime() {
        if (!VideoEngine.IS_TIME_LOG_ON || openedAt == 0L) {
            return
        }
        val total = SystemClock.elapsedRealtime() - openedAt
        val text = "${player?.name}: 첫 화면 ${total}ms (엔진 대기 ${engineReadyMillis}ms, " +
            "엔진 생성 ${VideoEngine.createMillis}ms)"
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun releasePlayer() {
        subtitleJob?.cancel()
        val player = player ?: return
        this.player = null
        if (!isEnded && hasStartedPlaying) {
            val time = player.time
            if (time > 0) {
                position = time
            }
            savePosition()
        }
        player.release()
        binding.root.keepScreenOn = false
        abandonAudioFocus()
    }

    private val backendListener = object : VideoBackend.Listener {
        override fun onPlaying() {
            val player = player ?: return
            logStartTime("playing")
            if (!hasStartedPlaying) {
                hasStartedPlaying = true
                loadFolder()
                if (speed != 1f) {
                    player.setRate(speed)
                }
                if (!playWhenReady) {
                    player.pause()
                }
                scheduleHideControls()
            }
            updateControls()
        }

        override fun onPaused() {
            updateControls()
        }

        override fun onFirstPicture() {
            logStartTime("first picture")
            showStartTime()
            openedAt = 0
        }

        override fun onLength(millis: Long) {
            length = millis
            updateControls()
        }

        override fun onTime(millis: Long) {
            position = millis
            updateProgress()
        }

        override fun onEnded() {
            isEnded = true
            playWhenReady = false
            position = 0
            binding.root.keepScreenOn = false
            positionStore.remove(positionKey)
            updateControls()
            if (Settings.VIDEO_AUTO_NEXT.valueCompat && neighborName(1) != null) {
                // The player must not be released from inside its own event.
                handler.post(playNextRunnable)
            } else {
                setControlsVisible(true)
            }
        }

        override fun onError() {
            if (player is ExoBackend) {
                // Not from inside the event of the player that is given up.
                handler.post { switchToVlc() }
                return
            }
            showError(getString(R.string.video_player_error))
            // The next video may still be chosen.
            loadFolder()
        }
    }

    private fun switchToVlc() {
        // Errors may come more than once, or after the screen was left.
        if (player !is ExoBackend) {
            return
        }
        isVlcRequired = true
        releasePlayer()
        startPlayer()
    }

    private fun showError(message: String) {
        binding.errorText.text = message
        binding.errorText.isVisible = true
        binding.root.keepScreenOn = false
        setControlsVisible(true)
    }

    private fun togglePlay() {
        val player = player
        if (isEnded || player == null) {
            playWhenReady = true
            startPlayer()
        } else if (player.isPlaying) {
            pause()
        } else {
            playWhenReady = true
            requestAudioFocus()
            player.play()
        }
        scheduleHideControls()
    }

    private fun pause() {
        playWhenReady = false
        player?.let {
            if (it.isPlaying) {
                it.pause()
            }
        }
        setControlsVisible(true)
    }

    private fun seekBy(millis: Long) {
        seekTo(position + millis)
        scheduleHideControls()
    }

    private fun seekTo(millis: Long) {
        var target = millis.coerceAtLeast(0)
        if (length > 0) {
            target = target.coerceAtMost((length - 1000).coerceAtLeast(0))
        }
        position = target
        if (isEnded) {
            playWhenReady = true
            startPlayer()
        } else {
            player?.seekTo(target)
        }
        updateProgress()
    }

    @Suppress("DEPRECATION")
    private fun requestAudioFocus() {
        audioManager.requestAudioFocus(
            audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN
        )
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocus() {
        audioManager.abandonAudioFocus(audioFocusListener)
    }

    private fun updateControls() {
        val isPlaying = !isEnded && player?.isPlaying == true
        binding.playButton.setImageResource(
            if (isPlaying) R.drawable.video_pause_icon else R.drawable.video_play_icon
        )
        binding.playButton.contentDescription =
            getString(if (isPlaying) R.string.video_player_pause else R.string.video_player_play)
        binding.root.keepScreenOn = isPlaying
        updateProgress()
    }

    private fun updateProgress() {
        binding.lengthText.text = formatTime(length)
        binding.seekBar.max = length.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        if (!isSeeking) {
            binding.positionText.text = formatTime(position)
            binding.seekBar.progress = position.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        }
    }

    private fun formatTime(millis: Long): String {
        val seconds = millis / 1000
        return if (seconds >= 3600) {
            String.format(
                Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60
            )
        } else {
            String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        handler.removeCallbacks(hideControlsRunnable)
        binding.controlsLayout.isVisible = visible
        val controller = WindowCompat.getInsetsController(window, binding.root)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
            scheduleHideControls()
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable)
        if (player?.isPlaying == true && !isSeeking) {
            handler.postDelayed(hideControlsRunnable, HIDE_CONTROLS_DELAY_MILLIS)
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        handler.removeCallbacks(hideControlsRunnable)
        handler.removeCallbacks(hideRestartRunnable)
        handler.removeCallbacks(hideGestureRunnable)
        handler.removeCallbacks(playNextRunnable)
    }

    private fun rotate() {
        val isLandscape =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        scheduleHideControls()
    }

    /** Lists the folder once, then shows the chosen subtitles or those named after the video. */
    private fun loadFolder() {
        val path = path ?: return
        subtitleJob?.cancel()
        subtitleJob = lifecycleScope.launch {
            listFolder()
            // ExoPlayer was given its subtitles when it was made.
            if (!hasStartedPlaying || player is ExoBackend) {
                return@launch
            }
            val name = subtitleName
                ?: VideoSubtitles.findFor(path.fileName.toString(), subtitleNames)
                ?: return@launch
            addSubtitle(path, name)
        }
    }

    private suspend fun listFolder() {
        val path = path ?: return
        if (isFolderListed) {
            return
        }
        val folder = try {
            withContext(Dispatchers.IO) { path.listVideoFolder() }
        } catch (e: Exception) {
            if (e is CancellationException) {
                throw e
            }
            // Other apps may hand over a single file without its folder.
            e.printStackTrace()
            VideoFolder(emptyList(), emptyList())
        }
        subtitleNames = folder.subtitleNames
        videoNames = folder.videoNames
        isFolderListed = true
        updateNeighborButtons()
    }

    /** Returns the name of the video [offset] places after this one, or null. */
    private fun neighborName(offset: Int): String? {
        val name = path?.fileName?.toString() ?: return null
        val index = videoNames.indexOf(name)
        return if (index == -1) null else videoNames.getOrNull(index + offset)
    }

    private fun updateNeighborButtons() {
        for ((button, offset) in listOf(binding.previousButton to -1, binding.nextButton to 1)) {
            button.isEnabled = neighborName(offset) != null
            button.alpha = if (button.isEnabled) 1f else 0.35f
        }
    }

    private fun openNeighbor(offset: Int) {
        val name = neighborName(offset) ?: return
        handler.removeCallbacks(playNextRunnable)
        startJob?.cancel()
        // Saves the position of the video that is left.
        releasePlayer()
        path = path!!.parent.resolve(name)
        data = null
        length = 0
        subtitleName = null
        isVlcRequired = false
        isEnded = false
        hasStartedPlaying = false
        playWhenReady = true
        updateTitle()
        resumeWhereLeft()
        updateNeighborButtons()
        updateControls()
        startPlayer()
        setControlsVisible(true)
    }

    private fun chooseSpeed() {
        if (player == null && !isEnded) {
            return
        }
        val names = SPEEDS.map { formatSpeed(it) }
        showChoices(R.string.video_player_speed, names, SPEEDS.indexOf(speed)) { which ->
            speed = SPEEDS[which]
            player?.setRate(speed)
            updateSpeedButton()
        }
    }

    private fun formatSpeed(speed: Float): String =
        getString(R.string.video_player_speed_value_format, speed.toString())

    private fun updateSpeedButton() {
        binding.speedButton.text = if (speed == 1f) {
            getString(R.string.video_player_speed)
        } else {
            formatSpeed(speed)
        }
    }

    private fun showGesture(text: String) {
        handler.removeCallbacks(hideGestureRunnable)
        binding.gestureText.text = text
        binding.gestureText.isVisible = true
    }

    private fun hideGestureLater() {
        handler.removeCallbacks(hideGestureRunnable)
        handler.postDelayed(hideGestureRunnable, GESTURE_TEXT_DELAY_MILLIS)
    }

    private val gestureListener = object : VideoGestures.Listener {
        private var startPosition = 0L
        private var seekTarget = 0L
        private var startVolume = 0
        private var startBrightness = 0f

        override fun onTap() {
            binding.touchView.performClick()
        }

        override fun onDoubleTap(side: Int) {
            if (side == 0) {
                togglePlay()
                return
            }
            seekBy(side * SEEK_STEP_MILLIS)
            showGesture(
                getString(
                    if (side < 0) {
                        R.string.video_player_rewind
                    } else {
                        R.string.video_player_forward
                    }
                )
            )
            hideGestureLater()
        }

        override fun onDragStart(drag: VideoGestures.Drag): Boolean {
            when (drag) {
                VideoGestures.Drag.SEEK -> {
                    if (length <= 0 || player == null) {
                        return false
                    }
                    startPosition = position
                    seekTarget = position
                    isSeeking = true
                }
                VideoGestures.Drag.VOLUME ->
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                VideoGestures.Drag.BRIGHTNESS -> startBrightness = currentBrightness()
            }
            return true
        }

        override fun onDrag(drag: VideoGestures.Drag, fraction: Float) {
            when (drag) {
                VideoGestures.Drag.SEEK -> {
                    seekTarget = (startPosition + (fraction * DRAG_SEEK_SPAN_MILLIS).toLong())
                        .coerceIn(0, length)
                    val seconds = (seekTarget - startPosition) / 1000
                    showGesture(
                        getString(
                            R.string.video_player_gesture_seek_format, formatTime(seekTarget),
                            if (seconds > 0) "+$seconds" else seconds.toString()
                        )
                    )
                }
                VideoGestures.Drag.VOLUME -> {
                    val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val volume = (startVolume + (fraction * max).roundToInt()).coerceIn(0, max)
                    try {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
                    } catch (e: SecurityException) {
                        // Muting may not be allowed while the device is set to be silent.
                        e.printStackTrace()
                    }
                    showGesture(
                        getString(
                            R.string.video_player_gesture_volume_format, volume * 100 / max
                        )
                    )
                }
                VideoGestures.Drag.BRIGHTNESS -> {
                    val brightness = (startBrightness + fraction).coerceIn(0.01f, 1f)
                    window.attributes = window.attributes.apply { screenBrightness = brightness }
                    showGesture(
                        getString(
                            R.string.video_player_gesture_brightness_format,
                            (brightness * 100).roundToInt()
                        )
                    )
                }
            }
        }

        override fun onDragEnd(drag: VideoGestures.Drag, isCanceled: Boolean) {
            if (drag == VideoGestures.Drag.SEEK) {
                isSeeking = false
                if (!isCanceled) {
                    seekTo(seekTarget)
                } else {
                    updateProgress()
                }
            }
            hideGestureLater()
        }
    }

    /** The brightness of this screen, or of the system while this screen follows it. */
    private fun currentBrightness(): Float {
        val brightness = window.attributes.screenBrightness
        if (brightness >= 0) {
            return brightness
        }
        return (android.provider.Settings.System.getInt(
            contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128
        ) / 255f).coerceIn(0.01f, 1f)
    }

    private suspend fun prepareSubtitleFile(path: Path, name: String): File? =
        try {
            withContext(Dispatchers.IO) { path.prepareSubtitle(applicationContext, name) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            showToast(e.toString())
            null
        }

    private suspend fun addSubtitle(path: Path, name: String) {
        val file = prepareSubtitleFile(path, name) ?: return
        player?.addSubtitle(file)
    }

    /** Offers the subtitles inside the video and the subtitle files next to it. */
    private fun chooseSubtitle() {
        val player = player ?: return
        val tracks = player.subtitleTracks()
        val names = tracks.map { it.name } +
            subtitleNames.map { getString(R.string.video_player_subtitle_file_format, it) }
        if (names.isEmpty()) {
            showToast(R.string.video_player_no_subtitles)
            return
        }
        val current = tracks.indexOfFirst { it.isSelected }
        showChoices(R.string.video_player_subtitle, names, current) { which ->
            // The player may be another one by now.
            if (this.player !== player) {
                return@showChoices
            }
            if (which < tracks.size) {
                tracks[which].select()
            } else {
                val path = path ?: return@showChoices
                val name = subtitleNames[which - tracks.size]
                subtitleName = name
                subtitleJob?.cancel()
                if (player is ExoBackend && !ExoBackend.canShowSubtitle(name)) {
                    switchToVlc()
                } else {
                    subtitleJob = lifecycleScope.launch { addSubtitle(path, name) }
                }
            }
        }
    }

    private fun chooseAudio() {
        val player = player ?: return
        val tracks = player.audioTracks()
        if (tracks.isEmpty()) {
            showToast(R.string.video_player_no_audio)
            return
        }
        val current = tracks.indexOfFirst { it.isSelected }
        showChoices(R.string.video_player_audio, tracks.map { it.name }, current) { which ->
            if (this.player === player) {
                tracks[which].select()
            }
        }
    }

    private fun showChoices(
        titleRes: Int,
        names: List<String>,
        current: Int,
        onChosen: (Int) -> Unit
    ) {
        handler.removeCallbacks(hideControlsRunnable)
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setSingleChoiceItems(names.toTypedArray<CharSequence>(), current) { dialog, which ->
                dialog.dismiss()
                onChosen(which)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { scheduleHideControls() }
            .show()
    }

    companion object {
        private const val KEY_POSITION = "position"
        private const val KEY_PLAY_WHEN_READY = "play_when_ready"
        private const val KEY_SUBTITLE_NAME = "subtitle_name"
        private const val KEY_SPEED = "speed"
        private const val KEY_PATH_URI = "path_uri"

        private const val SEEK_STEP_MILLIS = 10_000L
        private const val HIDE_CONTROLS_DELAY_MILLIS = 4_000L
        private const val RESTART_BUTTON_DELAY_MILLIS = 7_000L
        private const val GESTURE_TEXT_DELAY_MILLIS = 700L
        /** How far a drag across the whole screen goes. */
        private const val DRAG_SEEK_SPAN_MILLIS = 120_000L

        private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

        fun canShow(mimeType: MimeType): Boolean = mimeType.isVideo
    }
}
