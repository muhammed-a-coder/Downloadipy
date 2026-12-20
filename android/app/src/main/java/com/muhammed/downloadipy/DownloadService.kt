package com.muhammed.downloadipy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.IBinder
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Runs the download queue in a foreground service so a long playlist keeps
 * going when the screen turns off.
 */
class DownloadService : Service() {

    companion object {
        private const val CHANNEL_ID = "downloadipy"
        private const val NOTIFICATION_ID = 41
        const val EXTRA_IDS = "ids"

        fun start(context: Context, ids: IntArray) {
            val intent = Intent(context, DownloadService::class.java)
            intent.putExtra(EXTRA_IDS, ids)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
        } catch (error: Exception) {
            // reported per track when the first download fails
        }
        createChannel()
        Updater.run(this)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Downloadipy download progress"
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("Downloadipy")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ids = intent?.getIntArrayExtra(EXTRA_IDS) ?: IntArray(0)
        startForeground(NOTIFICATION_ID, notification("Starting…"))

        Thread {
            try {
                runQueue(ids)
            } finally {
                JobState.finish()
                stopForeground(true)
                stopSelf()
            }
        }.start()

        return START_NOT_STICKY
    }

    private fun runQueue(ids: IntArray) {
        val queue = ids.toList().mapNotNull { Session.track(it) }
        JobState.start(queue)

        var done = 0
        for (track in queue) {
            val item = JobState.item(track.id) ?: continue
            item.status = "working"
            item.message = "searching YouTube"
            updateNotification("${track.title} · searching")
            try {
                val candidates = search(track)
                val chosen = Matcher.pick(track, candidates)
                updateNotification("${track.title} · downloading")
                val file = download(chosen.url)

                val actual = lengthOf(file)
                if (track.duration != null && actual > 0 &&
                    Math.abs(actual - track.duration) > Matcher.TOLERANCE + 1
                ) {
                    file.delete()
                    throw Matcher.NoMatch(
                        "NO MATCH: \"${track.title}\" by ${track.artist} - the download runs " +
                            "${Matcher.mmss(actual)} but Spotify says ${Matcher.mmss(track.duration)}; " +
                            "discarded, nothing was saved."
                    )
                }

                val meta = Spotify.trackMeta(track.uri)
                val title = meta?.title?.ifEmpty { null } ?: track.title
                val artists = meta?.artists?.ifEmpty { null } ?: listOf(track.artist)
                val cover = Spotify.coverBytes(meta?.cover)
                val lyrics = try {
                    Lyrics.fetch(artists.firstOrNull() ?: track.artist, title, track.duration)
                } catch (error: Exception) {
                    null
                }

                Tagger.write(file, title, artists, cover, lyrics?.plain)
                val name = safeName(title) + ".mp3"
                val saved = Store.save(this, file, name)
                file.delete()

                item.status = "saved"
                item.file = saved
                item.message = buildList {
                    if (cover != null) add("cover")
                    add(if (lyrics != null) "lyrics from ${lyrics.source}" else "no lyrics found (tried LRCLib and Lyrics.ovh)")
                }.joinToString(", ")
            } catch (error: Matcher.NoMatch) {
                item.status = "nomatch"
                item.message = error.message ?: "NO MATCH"
            } catch (error: Exception) {
                item.status = "failed"
                item.message = (error.message ?: "failed").lineSequence().firstOrNull { it.isNotBlank() }
                    ?: "failed"
            } finally {
                JobState.setPercent("")
                done++
                updateNotification("$done of ${queue.size} done")
            }
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(text))
    }

    private fun search(track: Track): List<Matcher.Candidate> {
        val request = YoutubeDLRequest("ytsearch10:${track.artist} ${track.title}")
        request.addOption("--flat-playlist")
        request.addOption("-J")
        request.addOption("--no-warnings")
        request.addOption("--ignore-errors")

        val response = YoutubeDL.getInstance().execute(request, "search-${track.id}")
        val json = response.out
        if (json.isBlank()) {
            throw IllegalStateException(
                (response.err.lineSequence().firstOrNull { it.isNotBlank() } ?: "yt-dlp search failed")
            )
        }
        val start = json.indexOf('{')
        if (start < 0) throw IllegalStateException("yt-dlp search returned no JSON")
        val root = JSONObject(json.substring(start))
        val entries: JSONArray = root.optJSONArray("entries") ?: JSONArray()

        val out = ArrayList<Matcher.Candidate>()
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: continue
            val live = entry.optString("live_status") in listOf("is_live", "is_upcoming")
            val duration = if (entry.has("duration") && !entry.isNull("duration")) {
                Math.round(entry.optDouble("duration", 0.0)).toInt()
            } else null
            val id = entry.optString("id")
            val url = entry.optString("url").ifEmpty { "https://www.youtube.com/watch?v=$id" }
            out.add(
                Matcher.Candidate(
                    title = entry.optString("title"),
                    duration = duration,
                    channel = entry.optString("channel").ifEmpty { entry.optString("uploader") },
                    url = url,
                    views = entry.optLong("view_count", 0L),
                    live = live
                )
            )
        }
        return out
    }

    private fun download(url: String): File {
        val folder = File(cacheDir, "dl")
        folder.mkdirs()
        folder.listFiles()?.forEach { it.delete() }

        val request = YoutubeDLRequest(url)
        request.addOption("-f", "bestaudio/best")
        request.addOption("-x")
        request.addOption("--audio-format", "mp3")
        request.addOption("--audio-quality", "192K")
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        request.addOption("-o", File(folder, "track.%(ext)s").absolutePath)

        val response = YoutubeDL.getInstance().execute(request, "download") { progress, _, _ ->
            JobState.setPercent(String.format("%.0f%%", progress))
        }
        val file = File(folder, "track.mp3")
        if (response.exitCode != 0 || !file.exists()) {
            throw IllegalStateException(
                response.err.lineSequence().firstOrNull { it.isNotBlank() } ?: "download failed"
            )
        }
        return file
    }

    private fun lengthOf(file: File): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            Math.round(ms / 1000.0).toInt()
        } catch (error: Exception) {
            0
        } finally {
            try {
                retriever.release()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun safeName(text: String): String {
        val cleaned = text.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1f]"), "_").trim().trimEnd('.', ' ')
        return cleaned.take(120).ifEmpty { "audio" }
    }
}
