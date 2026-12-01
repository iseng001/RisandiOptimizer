package com.risandi.app

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class AudioTrack(
    val title: String,
    val source: String, // "Lokal" atau "GDrive"
    val uri: String
)

object MusicEngine {
    private var player: ExoPlayer? = null
    val tracks = MutableStateFlow<List<AudioTrack>>(emptyList())
    val nowPlaying = MutableStateFlow("Belum ada musik")
    val isPlaying = MutableStateFlow(false)

    private fun ensurePlayer(context: Context): ExoPlayer {
        if (player == null) {
            player = ExoPlayer.Builder(context.applicationContext).build()
        }
        return player!!
    }

    suspend fun scanLocalAudio(context: Context): Int = withContext(Dispatchers.IO) {
        val found = mutableListOf<AudioTrack>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE
        )
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val title = c.getString(titleCol) ?: "Audio #$id"
                    val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()).toString()
                    found.add(AudioTrack(title, "Lokal", uri))
                }
            }
        } catch (_: Throwable) {}
        val gdriveOnly = tracks.value.filter { it.source == "GDrive" }
        tracks.value = found + gdriveOnly
        found.size
    }

    suspend fun scanGDriveLink(rawUrl: String): Int = withContext(Dispatchers.IO) {
        val added = mutableListOf<AudioTrack>()
        val fileRegex = Regex("(?:/d/|id=)([a-zA-Z0-9_-]{15,})")
        val folderRegex = Regex("/folders/([a-zA-Z0-9_-]{15,})")

        if (folderRegex.containsMatchIn(rawUrl)) {
            try {
                val conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                    connectTimeout = 6000
                }
                val html = conn.inputStream.bufferedReader().readText()
                val ids = Regex("\"([a-zA-Z0-9_-]{25,40})\"").findAll(html).map { it.groupValues[1] }.distinct().take(15)
                var idx = 1
                ids.forEach { fid ->
                    val direct = "https://drive.usercontent.google.com/download?id=$fid&confirm=t"
                    added.add(AudioTrack("GDrive Track #$idx", "GDrive", direct))
                    idx++
                }
            } catch (_: Throwable) {}
        } else {
            val match = fileRegex.find(rawUrl)
            val direct = if (match != null) {
                "https://drive.usercontent.google.com/download?id=${match.groupValues[1]}&confirm=t"
            } else rawUrl
            added.add(AudioTrack("Cloud Stream (${direct.takeLast(10)})", "GDrive", direct))
        }
        tracks.value = added + tracks.value
        added.size
    }

    fun play(context: Context, track: AudioTrack) {
        val p = ensurePlayer(context)
        p.setMediaItem(MediaItem.fromUri(track.uri))
        p.prepare()
        p.play()
        nowPlaying.value = track.title
        isPlaying.value = true
        
        val intent = android.content.Intent(context, MusicService::class.java)
        context.startForegroundService(intent)
    }

    fun togglePause() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
            isPlaying.value = false
        } else {
            p.play()
            isPlaying.value = true
        }
    }

    fun seekDelta(ms: Long) {
        val p = player ?: return
        p.seekTo((p.currentPosition + ms).coerceAtLeast(0))
    }

    fun stop(context: Context? = null) {
        player?.stop()
        isPlaying.value = false
        nowPlaying.value = "Berhenti"
        context?.startService(android.content.Intent(context, MusicService::class.java).apply { action = "STOP" })
    }
}