package com.muhammed.downloadipy

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var urlField: EditText
    private lateinit var loadButton: Button
    private lateinit var statusView: TextView
    private lateinit var countView: TextView
    private lateinit var listView: LinearLayout
    private lateinit var downloadButton: Button
    private lateinit var progressView: TextView

    private val selected = LinkedHashSet<Int>()
    private val rows = HashMap<Int, Row>()
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var polling = false
    private var updateShown = false

    private class Row(
        val root: LinearLayout,
        val check: CheckBox,
        val title: TextView,
        val sub: TextView,
        val chip: TextView,
        val detail: TextView
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlField = findViewById(R.id.url)
        loadButton = findViewById(R.id.load)
        statusView = findViewById(R.id.status)
        countView = findViewById(R.id.count)
        listView = findViewById(R.id.list)
        downloadButton = findViewById(R.id.download)
        progressView = findViewById(R.id.progress)

        urlField.inputType = InputType.TYPE_TEXT_VARIATION_URI
        loadButton.setOnClickListener { load() }
        downloadButton.setOnClickListener { startDownload() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        updateCount()
        Updater.run(this)
        watchUpdate()
    }

    override fun onResume() {
        super.onResume()
        startPolling()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
    }

    private fun load() {
        val url = urlField.text.toString().trim()
        if (url.isEmpty()) {
            showStatus("Paste a playlist link first.", true)
            return
        }
        loadButton.isEnabled = false
        loadButton.text = "Loading…"
        showStatus("Fetching the playlist…", false)

        worker.execute {
            try {
                val tracks = Spotify.playlist(url)
                runOnUiThread {
                    Session.tracks = tracks
                    selected.clear()
                    render(tracks)
                    showStatus(tracks.size.toString() + " tracks loaded", false)
                    loadButton.isEnabled = true
                    loadButton.text = "Load tracks"
                }
            } catch (error: Exception) {
                runOnUiThread {
                    showStatus(error.message ?: "Could not read that playlist.", true)
                    loadButton.isEnabled = true
                    loadButton.text = "Load tracks"
                }
            }
        }
    }

    private fun render(tracks: List<Track>) {
        listView.removeAllViews()
        rows.clear()

        for (track in tracks) {
            val root = LinearLayout(this)
            root.orientation = LinearLayout.HORIZONTAL
            root.setPadding(0, dp(12), 0, dp(12))
            root.gravity = Gravity.TOP

            val check = CheckBox(this)
            check.isChecked = false
            check.scaleX = 1.15f
            check.scaleY = 1.15f
            check.setPadding(0, 0, dp(8), 0)
            check.contentDescription = track.title
            check.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) selected.add(track.id) else selected.remove(track.id)
                updateCount()
            }
            root.addView(check, LinearLayout.LayoutParams(dp(44), dp(44)))

            val meta = LinearLayout(this)
            meta.orientation = LinearLayout.VERTICAL
            meta.setPadding(dp(4), 0, 0, 0)

            val title = TextView(this)
            title.text = track.title
            title.textSize = 16f
            title.setTextColor(0xFFF2F4F8.toInt())
            meta.addView(title)

            val sub = TextView(this)
            sub.text = track.artist + (track.duration?.let { " · " + Matcher.mmss(it) } ?: "")
            sub.textSize = 14f
            sub.setTextColor(0xFF9AA3B2.toInt())
            meta.addView(sub)

            val chip = TextView(this)
            chip.textSize = 13f
            chip.setPadding(dp(8), dp(2), dp(8), dp(2))
            chip.visibility = View.GONE
            meta.addView(chip)

            val detail = TextView(this)
            detail.textSize = 13f
            detail.setTextColor(0xFF9AA3B2.toInt())
            detail.visibility = View.GONE
            meta.addView(detail)

            root.addView(meta, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            root.setOnClickListener { check.isChecked = !check.isChecked }

            listView.addView(root)
            rows[track.id] = Row(root, check, title, sub, chip, detail)

            val divider = View(this)
            divider.setBackgroundColor(0xFF242832.toInt())
            listView.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        }

        updateCount()
        refresh()
    }

    private fun updateCount() {
        val total = Session.tracks.size
        val picked = selected.size
        countView.text = if (total == 0) "" else buildString {
            append(total)
            append(if (total == 1) " track" else " tracks")
            if (picked > 0) append(" · $picked selected")
        }
        downloadButton.isEnabled = picked > 0 && !JobState.running
        downloadButton.text = if (picked == 0) "Download" else
            "Download $picked " + (if (picked == 1) "track" else "tracks")
    }

    private fun startDownload() {
        val ids = selected.toIntArray()
        if (ids.isEmpty()) return
        for (id in ids) {
            rows[id]?.let { row ->
                row.chip.visibility = View.GONE
                row.detail.visibility = View.GONE
            }
        }
        progressView.visibility = View.VISIBLE
        progressView.text = "Starting…"
        JobState.markRunning()
        DownloadService.start(this, ids)
        startPolling()
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        handler.postDelayed(object : Runnable {
            override fun run() {
                refresh()
                if (JobState.running) handler.postDelayed(this, 700) else polling = false
            }
        }, 400)
    }

    private fun refresh() {
        for (item in JobState.snapshot()) {
            val row = rows[item.id] ?: continue
            if (item.status == "queued") continue

            row.chip.visibility = View.VISIBLE
            row.chip.text = when (item.status) {
                "working" -> "Working…"
                "saved" -> "Saved"
                "nomatch" -> "NO MATCH"
                else -> "Failed"
            }
            row.chip.setTextColor(
                when (item.status) {
                    "saved" -> 0xFF3DDC84.toInt()
                    "nomatch" -> 0xFFFFCC66.toInt()
                    "failed" -> 0xFFFF6B6B.toInt()
                    else -> 0xFF9AA3B2.toInt()
                }
            )

            row.detail.visibility = View.VISIBLE
            row.detail.text = when (item.status) {
                "saved" -> listOf(item.file, item.message).filter { it.isNotEmpty() }.joinToString(" · ")
                else -> item.message
            }
        }

        val counts = JobState.counts()
        val saved = counts[0]
        val nomatch = counts[1]
        val failed = counts[2]
        val pending = counts[3]

        if (JobState.running) {
            val done = saved + nomatch + failed
            progressView.visibility = View.VISIBLE
            progressView.text = buildString {
                append("Downloading ")
                append(done + 1)
                append(" of ")
                append(done + pending)
                if (JobState.percent.isNotEmpty()) {
                    append(" · ")
                    append(JobState.percent)
                }
            }
            downloadButton.isEnabled = false
        } else if (done(saved, nomatch, failed)) {
            progressView.visibility = View.VISIBLE
            progressView.text = "Finished: $saved saved, $nomatch no match, $failed failed"
            downloadButton.isEnabled = selected.isNotEmpty()
        }

        showUpdateFailure()
    }

    /** yt-dlp could not be refreshed, so say so instead of leaving an old one in place. */
    private fun showUpdateFailure() {
        val text = Updater.message ?: return
        if (updateShown) return
        updateShown = true
        showStatus(text, true)
    }

    /** The update runs in the background; look at it for a few seconds after launch. */
    private fun watchUpdate() {
        handler.postDelayed(object : Runnable {
            private var tries = 0

            override fun run() {
                tries++
                showUpdateFailure()
                if (!Updater.finished && tries < 15) handler.postDelayed(this, 1500)
            }
        }, 1500)
    }

    private fun done(saved: Int, nomatch: Int, failed: Int) = (saved + nomatch + failed) > 0

    private fun showStatus(text: String, error: Boolean) {
        statusView.text = text
        statusView.setTextColor(if (error) 0xFFFF6B6B.toInt() else 0xFF9AA3B2.toInt())
    }

    private fun dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)
}
