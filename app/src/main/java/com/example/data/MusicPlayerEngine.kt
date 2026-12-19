package com.example.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.widget.Toast
import com.example.OtpForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class MusicTrack(
    val id: String,
    val uriString: String,
    val title: String,
    val isVideo: Boolean = false,
    val durationMs: Long = 0L
)

data class MusicPlayerState(
    val tracks: List<MusicTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isPreparing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
) {
    val currentTrack: MusicTrack?
        get() = tracks.getOrNull(currentIndex)
}

object MusicPlayerEngine {
    private const val PREF_MUSIC = "RcMusicPlayerPrefs_v1"
    private const val KEY_PLAYLIST_JSON = "playlist_json_v1"
    private const val KEY_CURRENT_INDEX = "current_index_v1"
    private const val THUMB_DIR = "music_thumbs"

    private val videoExtensions = setOf("mp4", "mkv", "webm", "3gp", "mov", "avi", "m4v", "ts", "flv")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(MusicPlayerState())
    val state: StateFlow<MusicPlayerState> = _state.asStateFlow()

    private val _thumbnails = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<String, Bitmap>> = _thumbnails.asStateFlow()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var appContextRef: Context? = null

    private var mediaPlayer: MediaPlayer? = null
    private var progressTickerJob: Job? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> pauseInternal()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pauseInternal()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try {
                    mediaPlayer?.setVolume(0.3f, 0.3f)
                } catch (_: Throwable) {}
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                try {
                    mediaPlayer?.setVolume(1.0f, 1.0f)
                } catch (_: Throwable) {}
            }
        }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (isInitialized) return
        isInitialized = true
        scope.launch(Dispatchers.IO) {
            val loaded = loadPlaylistFromPrefs(appCtx)
            val savedIdx = try {
                appCtx.getSharedPreferences(PREF_MUSIC, Context.MODE_PRIVATE)
                    .getInt(KEY_CURRENT_INDEX, if (loaded.isNotEmpty()) 0 else -1)
            } catch (_: Throwable) {
                if (loaded.isNotEmpty()) 0 else -1
            }
            val safeIdx = if (loaded.isEmpty()) -1 else savedIdx.coerceIn(0, loaded.lastIndex)
            val initialDuration = loaded.getOrNull(safeIdx)?.durationMs ?: 0L
            _state.update { cur ->
                if (cur.tracks.isNotEmpty()) cur
                else cur.copy(
                    tracks = loaded,
                    currentIndex = safeIdx,
                    durationMs = initialDuration
                )
            }
            preloadThumbnails(appCtx, loaded)
        }
    }

    fun addTracks(
        context: Context,
        uris: List<Uri>,
        autoPlayFirstAdded: Boolean = true
    ) {
        if (uris.isEmpty()) return
        val appCtx = context.applicationContext
        appContextRef = appCtx
        init(appCtx)

        scope.launch(Dispatchers.IO) {
            val added = mutableListOf<MusicTrack>()
            val existingUris = _state.value.tracks.map { it.uriString }.toHashSet()
            var firstMatchedExistingIndex = -1

            for (uri in uris) {
                val uriStr = uri.toString()
                if (uriStr.isBlank()) continue
                try {
                    appCtx.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Throwable) {}

                if (existingUris.contains(uriStr)) {
                    if (firstMatchedExistingIndex < 0) {
                        firstMatchedExistingIndex = _state.value.tracks.indexOfFirst { it.uriString == uriStr }
                    }
                    continue
                }
                existingUris.add(uriStr)

                val meta = inspectTrackMetadata(appCtx, uri)
                val track = MusicTrack(
                    id = UUID.randomUUID().toString(),
                    uriString = uriStr,
                    title = meta.title,
                    isVideo = meta.isVideo,
                    durationMs = meta.durationMs
                )
                if (meta.thumbnail != null) {
                    saveThumbnailToCache(appCtx, track.id, meta.thumbnail)
                    _thumbnails.update { it + (track.id to meta.thumbnail) }
                }
                added.add(track)
            }

            withContext(Dispatchers.Main) {
                if (added.isNotEmpty()) {
                    val prevTracks = _state.value.tracks
                    val firstNewIndex = prevTracks.size
                    val updatedList = prevTracks + added
                    val targetIdx = if (autoPlayFirstAdded || _state.value.currentIndex !in updatedList.indices) {
                        firstNewIndex
                    } else {
                        _state.value.currentIndex
                    }
                    _state.update {
                        it.copy(
                            tracks = updatedList,
                            currentIndex = targetIdx
                        )
                    }
                    persistPlaylistAsync(appCtx, updatedList, targetIdx)
                    val msg = if (added.size == 1) {
                        "🎵 যোগ হয়েছে: ${added.first().title}"
                    } else {
                        "🎵 ${added.size}টি গান যোগ হয়েছে!"
                    }
                    Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                    if (autoPlayFirstAdded) {
                        playTrackAt(appCtx, firstNewIndex)
                    }
                } else if (firstMatchedExistingIndex >= 0 && autoPlayFirstAdded) {
                    playTrackAt(appCtx, firstMatchedExistingIndex)
                }
            }
        }
    }

    fun playTrackAt(context: Context, index: Int) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val snapshot = _state.value
        val track = snapshot.tracks.getOrNull(index) ?: return

        ensureForegroundAudioHost(appCtx, track.title)
        requestAudioFocus(appCtx)

        releasePlayerOnly()
        stopProgressTicker()

        _state.update {
            it.copy(
                currentIndex = index,
                isPlaying = false,
                isPreparing = true,
                positionMs = 0L,
                durationMs = track.durationMs
            )
        }
        persistCurrentIndexAsync(appCtx, index)

        val player = try {
            MediaPlayer()
        } catch (_: Throwable) {
            _state.update { it.copy(isPreparing = false, isPlaying = false) }
            return
        }
        mediaPlayer = player

        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            try {
                player.setWakeMode(appCtx, PowerManager.PARTIAL_WAKE_LOCK)
            } catch (_: Throwable) {}
            player.setDataSource(appCtx, Uri.parse(track.uriString))
            player.setOnPreparedListener { mp ->
                if (mediaPlayer !== mp) return@setOnPreparedListener
                val dur = try {
                    mp.duration.toLong().coerceAtLeast(0L)
                } catch (_: Throwable) {
                    track.durationMs
                }
                if (dur > 0L && track.durationMs != dur) {
                    updateTrackDuration(appCtx, track.id, dur)
                }
                try {
                    mp.setVolume(1.0f, 1.0f)
                    mp.start()
                    _state.update {
                        it.copy(
                            isPreparing = false,
                            isPlaying = true,
                            positionMs = 0L,
                            durationMs = dur
                        )
                    }
                    startProgressTicker()
                } catch (_: Throwable) {
                    _state.update { it.copy(isPreparing = false, isPlaying = false) }
                }
            }
            player.setOnCompletionListener { mp ->
                if (mediaPlayer !== mp) return@setOnCompletionListener
                val latest = _state.value
                if (latest.tracks.size > 1) {
                    val nextIdx = (latest.currentIndex + 1).mod(latest.tracks.size)
                    playTrackAt(appCtx, nextIdx)
                } else if (latest.tracks.size == 1) {
                    try {
                        mp.seekTo(0)
                        mp.start()
                        _state.update { it.copy(isPlaying = true, positionMs = 0L) }
                    } catch (_: Throwable) {
                        _state.update { it.copy(isPlaying = false, positionMs = 0L) }
                        stopProgressTicker()
                    }
                } else {
                    _state.update { it.copy(isPlaying = false, positionMs = 0L) }
                    stopProgressTicker()
                }
            }
            player.setOnErrorListener { mp, _, _ ->
                if (mediaPlayer !== mp) return@setOnErrorListener true
                releasePlayerOnly()
                stopProgressTicker()
                _state.update { it.copy(isPreparing = false, isPlaying = false) }
                Toast.makeText(appCtx, "⚠️ ফাইলটি চালু করা যায়নি: ${track.title}", Toast.LENGTH_SHORT).show()
                true
            }
            player.prepareAsync()
        } catch (_: Throwable) {
            releasePlayerOnly()
            stopProgressTicker()
            _state.update { it.copy(isPreparing = false, isPlaying = false) }
            Toast.makeText(appCtx, "⚠️ অডিও লোড করা যায়নি!", Toast.LENGTH_SHORT).show()
        }
    }

    fun togglePlayPause(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val cur = _state.value
        if (cur.tracks.isEmpty()) return
        if (cur.isPreparing) return

        val mp = mediaPlayer
        if (cur.isPlaying) {
            pauseInternal()
            return
        }

        if (mp != null) {
            try {
                ensureForegroundAudioHost(appCtx, cur.currentTrack?.title ?: "Music")
                requestAudioFocus(appCtx)
                mp.start()
                _state.update { it.copy(isPlaying = true) }
                startProgressTicker()
                return
            } catch (_: Throwable) {
                releasePlayerOnly()
            }
        }
        val targetIdx = if (cur.currentIndex in cur.tracks.indices) cur.currentIndex else 0
        playTrackAt(appCtx, targetIdx)
    }

    fun playNext(context: Context) {
        val cur = _state.value
        if (cur.tracks.isEmpty()) return
        val nextIdx = if (cur.currentIndex in cur.tracks.indices) {
            (cur.currentIndex + 1).mod(cur.tracks.size)
        } else 0
        playTrackAt(context, nextIdx)
    }

    fun playPrevious(context: Context) {
        val cur = _state.value
        if (cur.tracks.isEmpty()) return
        val mp = mediaPlayer
        if (mp != null && cur.positionMs > 4000L) {
            try {
                mp.seekTo(0)
                _state.update { it.copy(positionMs = 0L) }
                return
            } catch (_: Throwable) {}
        }
        val prevIdx = if (cur.currentIndex in cur.tracks.indices) {
            (cur.currentIndex - 1).mod(cur.tracks.size)
        } else 0
        playTrackAt(context, prevIdx)
    }

    fun seekTo(positionMs: Long) {
        val mp = mediaPlayer ?: return
        val dur = _state.value.durationMs
        val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        try {
            mp.seekTo(clamped.toInt())
            _state.update { it.copy(positionMs = clamped) }
        } catch (_: Throwable) {}
    }

    fun removeTrack(context: Context, trackId: String) {
        val appCtx = context.applicationContext
        val cur = _state.value
        val removeIdx = cur.tracks.indexOfFirst { it.id == trackId }
        if (removeIdx < 0) return

        val wasCurrent = removeIdx == cur.currentIndex
        val wasPlaying = cur.isPlaying
        val newList = cur.tracks.filterNot { it.id == trackId }

        if (wasCurrent) {
            releasePlayerOnly()
            stopProgressTicker()
        }

        val newIdx = when {
            newList.isEmpty() -> -1
            wasCurrent -> removeIdx.coerceAtMost(newList.lastIndex)
            removeIdx < cur.currentIndex -> cur.currentIndex - 1
            else -> cur.currentIndex
        }

        _state.update {
            it.copy(
                tracks = newList,
                currentIndex = newIdx,
                isPlaying = if (wasCurrent) false else it.isPlaying,
                isPreparing = false,
                positionMs = if (wasCurrent) 0L else it.positionMs,
                durationMs = if (wasCurrent) (newList.getOrNull(newIdx)?.durationMs ?: 0L) else it.durationMs
            )
        }
        _thumbnails.update { it - trackId }
        persistPlaylistAsync(appCtx, newList, newIdx)
        scope.launch(Dispatchers.IO) {
            try { File(File(appCtx.cacheDir, THUMB_DIR), "$trackId.jpg").delete() } catch (_: Throwable) {}
        }

        if (wasCurrent && wasPlaying && newIdx in newList.indices) {
            playTrackAt(appCtx, newIdx)
        }
    }

    fun clearPlaylist(context: Context) {
        val appCtx = context.applicationContext
        releasePlayerOnly()
        stopProgressTicker()
        abandonAudioFocus(appCtx)
        _state.value = MusicPlayerState()
        _thumbnails.value = emptyMap()
        persistPlaylistAsync(appCtx, emptyList(), -1)
        scope.launch(Dispatchers.IO) {
            try { File(appCtx.cacheDir, THUMB_DIR).deleteRecursively() } catch (_: Throwable) {}
        }
    }

    private fun pauseInternal() {
        try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        } catch (_: Throwable) {}
        stopProgressTicker()
        val pos = try {
            mediaPlayer?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: _state.value.positionMs
        } catch (_: Throwable) {
            _state.value.positionMs
        }
        _state.update { it.copy(isPlaying = false, positionMs = pos) }
    }

    private fun releasePlayerOnly() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            try {
                if (mp.isPlaying) mp.stop()
            } catch (_: Throwable) {}
            try {
                mp.reset()
            } catch (_: Throwable) {}
            try {
                mp.release()
            } catch (_: Throwable) {}
        }
    }

    private fun startProgressTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null && _state.value.isPlaying) {
                    val pos = try {
                        mp.currentPosition.toLong().coerceAtLeast(0L)
                    } catch (_: Throwable) {
                        _state.value.positionMs
                    }
                    _state.update { cur ->
                        if (cur.positionMs == pos) cur else cur.copy(positionMs = pos)
                    }
                }
                delay(500L)
            }
        }
    }

    private fun stopProgressTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
    }

    private fun ensureForegroundAudioHost(appCtx: Context, trackTitle: String) {
        try {
            OtpForegroundService.ensureRunning(appCtx, "🎵 Playing: $trackTitle")
        } catch (_: Throwable) {}
    }

    private fun requestAudioFocus(appCtx: Context) {
        try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                    .also { audioFocusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        } catch (_: Throwable) {}
    }

    private fun abandonAudioFocus(appCtx: Context) {
        try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(audioFocusListener)
            }
        } catch (_: Throwable) {}
    }

    private data class InspectedTrack(
        val title: String,
        val isVideo: Boolean,
        val durationMs: Long,
        val thumbnail: Bitmap?
    )

    private fun inspectTrackMetadata(context: Context, uri: Uri): InspectedTrack {
        val rawName = queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "Music Track"
        val ext = rawName.substringAfterLast('.', "").lowercase()
        val mime = try {
            context.contentResolver.getType(uri)?.lowercase().orEmpty()
        } catch (_: Throwable) {
            ""
        }
        val isVideo = mime.startsWith("video/") || videoExtensions.contains(ext)
        val cleanTitle = cleanTrackTitle(rawName)

        var durationMs = 0L
        var thumb: Bitmap? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durationMs = durStr?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val embedded = retriever.embeddedPicture
            if (embedded != null && embedded.isNotEmpty()) {
                thumb = decodeSampledBitmap(embedded)
            }
            if (thumb == null && isVideo) {
                val frame = retriever.getFrameAtTime(1_500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L)
                if (frame != null) {
                    thumb = scaleBitmap(frame, 180)
                }
            }
        } catch (_: Throwable) {
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {}
        }
        return InspectedTrack(
            title = cleanTitle,
            isVideo = isVideo,
            durationMs = durationMs,
            thumbnail = thumb
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
                else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun cleanTrackTitle(rawFileName: String): String {
        val base = rawFileName.trim().substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        val stripped = if (dot > 0 && base.length - dot <= 6) base.substring(0, dot) else base
        return stripped.ifBlank { "Music Track" }
    }

    private fun decodeSampledBitmap(bytes: ByteArray): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 240 || opts.outHeight / sample > 240) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            decoded?.let { scaleBitmap(it, 180) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun scaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun saveThumbnailToCache(appCtx: Context, trackId: String, bitmap: Bitmap) {
        try {
            val dir = File(appCtx.cacheDir, THUMB_DIR).apply { mkdirs() }
            val file = File(dir, "$trackId.jpg")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
        } catch (_: Throwable) {}
    }

    private fun preloadThumbnails(appCtx: Context, tracks: List<MusicTrack>) {
        if (tracks.isEmpty()) return
        val loadedMap = HashMap<String, Bitmap>()
        val thumbDir = File(appCtx.cacheDir, THUMB_DIR)
        for (track in tracks) {
            val cachedFile = File(thumbDir, "${track.id}.jpg")
            var bmp: Bitmap? = if (cachedFile.exists()) {
                try {
                    BitmapFactory.decodeFile(cachedFile.absolutePath)
                } catch (_: Throwable) {
                    null
                }
            } else null

            if (bmp == null) {
                val meta = inspectTrackMetadata(appCtx, Uri.parse(track.uriString))
                bmp = meta.thumbnail
                if (bmp != null) saveThumbnailToCache(appCtx, track.id, bmp)
            }
            if (bmp != null) {
                loadedMap[track.id] = bmp
            }
        }
        if (loadedMap.isNotEmpty()) {
            _thumbnails.update { it + loadedMap }
        }
    }

    private fun updateTrackDuration(appCtx: Context, trackId: String, durationMs: Long) {
        var changed = false
        _state.update { cur ->
            val updated = cur.tracks.map {
                if (it.id == trackId && it.durationMs != durationMs) {
                    changed = true
                    it.copy(durationMs = durationMs)
                } else it
            }
            if (changed) cur.copy(tracks = updated) else cur
        }
        if (changed) {
            val snap = _state.value
            persistPlaylistAsync(appCtx, snap.tracks, snap.currentIndex)
        }
    }

    private fun loadPlaylistFromPrefs(appCtx: Context): List<MusicTrack> {
        return try {
            val raw = appCtx.getSharedPreferences(PREF_MUSIC, Context.MODE_PRIVATE)
                .getString(KEY_PLAYLIST_JSON, null) ?: return emptyList()
            val arr = JSONArray(raw)
            val list = ArrayList<MusicTrack>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                val uri = obj.optString("uriString", "")
                val title = obj.optString("title", "Music Track")
                val isVideo = obj.optBoolean("isVideo", false)
                val durationMs = obj.optLong("durationMs", 0L)
                if (uri.isNotBlank()) {
                    list.add(MusicTrack(id = id, uriString = uri, title = title, isVideo = isVideo, durationMs = durationMs))
                }
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun persistPlaylistAsync(appCtx: Context, tracks: List<MusicTrack>, currentIndex: Int) {
        scope.launch(Dispatchers.IO) {
            try {
                val arr = JSONArray()
                for (t in tracks) {
                    arr.put(
                        JSONObject().apply {
                            put("id", t.id)
                            put("uriString", t.uriString)
                            put("title", t.title)
                            put("isVideo", t.isVideo)
                            put("durationMs", t.durationMs)
                        }
                    )
                }
                appCtx.getSharedPreferences(PREF_MUSIC, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_PLAYLIST_JSON, arr.toString())
                    .putInt(KEY_CURRENT_INDEX, currentIndex)
                    .apply()
            } catch (_: Throwable) {}
        }
    }

    private fun persistCurrentIndexAsync(appCtx: Context, currentIndex: Int) {
        scope.launch(Dispatchers.IO) {
            try {
                appCtx.getSharedPreferences(PREF_MUSIC, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_CURRENT_INDEX, currentIndex)
                    .apply()
            } catch (_: Throwable) {}
        }
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "%d:%02d".format(min, sec)
    }
}
