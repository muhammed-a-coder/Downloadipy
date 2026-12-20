package com.muhammed.downloadipy

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private companion object {
        const val START = 0
        const val PLAYLISTS = 1
        const val TRACKS = 2
    }

    private lateinit var backView: TextView
    private lateinit var taglineView: TextView
    private lateinit var signOutView: TextView
    private lateinit var startPanel: LinearLayout
    private lateinit var playlistScroll: View
    private lateinit var columnOne: LinearLayout
    private lateinit var columnTwo: LinearLayout
    private lateinit var trackHeader: View
    private lateinit var trackScroll: View
    private lateinit var bottomBar: View
    private lateinit var urlField: EditText
    private lateinit var loadButton: android.widget.Button
    private lateinit var signInButton: android.widget.Button
    private lateinit var statusView: TextView
    private lateinit var countView: TextView
    private lateinit var selectAllView: TextView
    private lateinit var listView: LinearLayout
    private lateinit var downloadButton: android.widget.Button
    private lateinit var progressView: TextView

    private val selected = LinkedHashSet<Int>()
    private val rows = HashMap<Int, Row>()
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var polling = false
    private var updateShown = false
    private var loading = false
    private var screen = START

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

        backView = findViewById(R.id.back)
        taglineView = findViewById(R.id.tagline)
        signOutView = findViewById(R.id.signOut)
        startPanel = findViewById(R.id.startPanel)
        playlistScroll = findViewById(R.id.playlistScroll)
        columnOne = findViewById(R.id.columnOne)
        columnTwo = findViewById(R.id.columnTwo)
        trackHeader = findViewById(R.id.trackHeader)
        trackScroll = findViewById(R.id.trackScroll)
        bottomBar = findViewById(R.id.bottomBar)
        urlField = findViewById(R.id.url)
        loadButton = findViewById(R.id.load)
        signInButton = findViewById(R.id.signIn)
        statusView = findViewById(R.id.status)
        countView = findViewById(R.id.count)
        selectAllView = findViewById(R.id.selectAll)
        listView = findViewById(R.id.list)
        downloadButton = findViewById(R.id.download)
        progressView = findViewById(R.id.progress)

        urlField.inputType = InputType.TYPE_TEXT_VARIATION_URI
        loadButton.setOnClickListener { load() }
        signInButton.setOnClickListener { SpotifyAuth.signIn(this) }
        signOutView.setOnClickListener { signOut() }
        selectAllView.setOnClickListener { toggleAll() }
        downloadButton.setOnClickListener { startDownload() }
        backView.setOnClickListener { goBack() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        updateCount()
        val redirected = handleAuth(intent)
        if (!redirected) {
            if (SpotifyAuth.isSignedIn(this)) {
                showScreen(PLAYLISTS)
                loadPlaylists()
            } else {
                showScreen(START)
            }
        }
        Updater.run(this)
        watchUpdate()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleAuth(intent)
        }
    }

    /** True when this launch came back from Spotify. */
    private fun handleAuth(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (data.scheme != "com.muhammed.downloadipy" || data.host != "callback") return false
        showStatus("Finishing sign-in…", false)
        worker.execute {
            val error = SpotifyAuth.handleRedirect(this, data)
            runOnUiThread {
                if (error != null) {
                    showStatus(error, true)
                    showScreen(START)
                } else {
                    showStatus("Signed in to Spotify", false)
                    showScreen(PLAYLISTS)
                    loadPlaylists()
                }
            }
        }
        return true
    }

    private fun signOut() {
        SpotifyAuth.signOut(this)
        Session.tracks = emptyList()
        selected.clear()
        rows.clear()
        listView.removeAllViews()
        columnOne.removeAllViews()
        columnTwo.removeAllViews()
        taglineView.text = getString(R.string.tagline)
        showStatus("Signed out", false)
        showScreen(START)
    }

    private fun goBack() {
        if (screen == TRACKS) {
            if (SpotifyAuth.isSignedIn(this)) {
                showScreen(PLAYLISTS)
            } else {
                showScreen(START)
            }
        } else {
            showScreen(START)
        }
    }

    private fun showScreen(target: Int) {
        screen = target
        startPanel.visibility = if (target == START) View.VISIBLE else View.GONE
        playlistScroll.visibility = if (target == PLAYLISTS) View.VISIBLE else View.GONE
        trackScroll.visibility = if (target == TRACKS) View.VISIBLE else View.GONE
        trackHeader.visibility = if (target == TRACKS) View.VISIBLE else View.GONE
        bottomBar.visibility = if (target == TRACKS) View.VISIBLE else View.GONE
        backView.visibility = if (target == START) View.GONE else View.VISIBLE
        signOutView.visibility =
            if (target == PLAYLISTS && SpotifyAuth.isSignedIn(this)) View.VISIBLE else View.GONE
        if (target == START) taglineView.text = getString(R.string.tagline)
        if (target == PLAYLISTS) {
            val name = SpotifyAuth.accountName(this)
            taglineView.text = if (name.isNullOrEmpty()) "Your playlists" else "Your playlists · $name"
        }
        updateCount()
    }

    // --- Spotify playlists -------------------------------------------------

    private fun loadPlaylists() {
        showStatus("Loading your playlists…", false)
        worker.execute {
            val token = SpotifyAuth.token(this)
            if (token == null) {
                runOnUiThread {
                    SpotifyAuth.signOut(this)
                    showStatus("Spotify needs you to sign in again.", true)
                    showScreen(START)
                }
                return@execute
            }
            SpotifyAuth.rememberName(this, SpotifyApi.me(token))
            val reply = SpotifyApi.playlists(token)
            runOnUiThread {
                renderPlaylists(reply.items)
                val failure = reply.failure
                if (failure != null) {
                    showStatus(failure, true)
                } else if (reply.items.isEmpty()) {
                    showStatus("Spotify answered, but this account has no playlists it will share with the app.", true)
                } else {
                    showStatus("${reply.items.size} playlists", false)
                }
            }
        }
    }

    private fun renderPlaylists(playlists: List<SpotifyApi.Playlist>) {
        columnOne.removeAllViews()
        columnTwo.removeAllViews()
        for ((index, playlist) in playlists.withIndex()) {
            val card = playlistCard(playlist)
            val column = if (index % 2 == 0) columnOne else columnTwo
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.bottomMargin = dp(12)
            column.addView(card, params)
        }
    }

    private fun playlistCard(playlist: SpotifyApi.Playlist): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = getDrawable(R.drawable.bg_row)
        card.setPadding(dp(8), dp(8), dp(8), dp(10))
        card.isClickable = true

        val cover = ImageView(this)
        cover.scaleType = ImageView.ScaleType.CENTER_CROP
        val rounded = GradientDrawable()
        rounded.cornerRadius = dp(14).toFloat()
        rounded.setColor(0x1AFFFFFF)
        cover.background = rounded
        cover.clipToOutline = true
        card.addView(cover, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(132)))
        Images.load(playlist.cover, cover)

        val name = TextView(this)
        name.text = playlist.name
        name.textSize = 13f
        name.maxLines = 2
        name.ellipsize = android.text.TextUtils.TruncateAt.END
        name.setTextColor(0xFFF1F4F9.toInt())
        val nameParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        nameParams.topMargin = dp(8)
        card.addView(name, nameParams)

        val sub = TextView(this)
        sub.text = if (playlist.count > 0) "${playlist.count} tracks" else playlist.owner
        sub.textSize = 11f
        sub.setTextColor(0xFF8A93A3.toInt())
        card.addView(sub)

        card.setOnClickListener { openPlaylist(playlist) }
        return card
    }

    private fun openPlaylist(playlist: SpotifyApi.Playlist) {
        showStatus("Loading ${playlist.name}…", false)
        worker.execute {
            val token = SpotifyAuth.token(this)
            val reply = if (token != null) {
                SpotifyApi.tracks(token, playlist.id)
            } else {
                SpotifyApi.Result(emptyList(), "Spotify needs you to sign in again.")
            }
            runOnUiThread {
                val failure = reply.failure
                if (failure != null) {
                    showStatus(failure, true)
                    return@runOnUiThread
                }
                if (reply.items.isEmpty()) {
                    showStatus("Spotify returned no tracks for that playlist.", true)
                    return@runOnUiThread
                }
                Session.tracks = reply.items
                selected.clear()
                taglineView.text = playlist.name
                render(reply.items)
                showStatus("${reply.items.size} tracks", false)
                showScreen(TRACKS)
            }
        }
    }

    // --- pasted link -------------------------------------------------------

    private fun load() {
        val raw = urlField.text.toString().trim()
        if (raw.isEmpty()) {
            showStatus("Paste a playlist link or a playlist id first.", true)
            return
        }
        val id = SpotifyApi.playlistId(raw)
        if (id == null) {
            showStatus(
                "That is not a playlist link or id. Paste https://open.spotify.com/playlist/... , " +
                    "spotify:playlist:... or the 22-character id on its own.",
                true
            )
            return
        }
        val target = SpotifyApi.playlistUrl(id)
        startLoading()
        worker.execute {
            try {
                val token = SpotifyAuth.token(this)
                var failure: String? = null
                val viaApi = if (token != null) {
                    val reply = SpotifyApi.tracks(token, id)
                    failure = reply.failure
                    reply.items
                } else {
                    emptyList()
                }
                val tracks = if (viaApi.isNotEmpty()) {
                    viaApi
                } else if (failure == null) {
                    // Not signed in, or the API gave nothing usable: read the public page.
                    Spotify.playlist(target)
                } else {
                    emptyList()
                }
                runOnUiThread {
                    if (tracks.isEmpty()) {
                        showStatus(failure ?: "Spotify returned no tracks for that playlist.", true)
                    } else {
                        Session.tracks = tracks
                        selected.clear()
                        taglineView.text = "Pasted playlist"
                        render(tracks)
                        showStatus("${tracks.size} tracks loaded", false)
                        showScreen(TRACKS)
                    }
                    stopLoading()
                }
            } catch (error: Throwable) {
                // Anything at all, so the button can never stay on "Loading...".
                runOnUiThread {
                    val message = (error.message ?: error.javaClass.simpleName).trim()
                    showStatus(
                        if (message.isEmpty()) "Could not read that playlist." else message,
                        true
                    )
                    stopLoading()
                }
            }
        }
    }

    private val loadWatchdog = Runnable {
        if (loading) {
            stopLoading()
            showStatus(
                "Spotify did not answer in time, so loading was stopped. Check the connection and try again.",
                true
            )
        }
    }

    private fun startLoading() {
        loading = true
        loadButton.isEnabled = false
        loadButton.alpha = 0.6f
        loadButton.text = "Loading…"
        showStatus("Fetching the playlist…", false)
        handler.removeCallbacks(loadWatchdog)
        handler.postDelayed(loadWatchdog, 45_000)
    }

    private fun stopLoading() {
        loading = false
        handler.removeCallbacks(loadWatchdog)
        resetLoadButton()
    }

    private fun resetLoadButton() {
        loadButton.isEnabled = true
        loadButton.alpha = 1f
        loadButton.text = getString(R.string.load)
    }

    // --- track list --------------------------------------------------------

    private fun render(tracks: List<Track>) {
        listView.removeAllViews()
        rows.clear()

        for (track in tracks) {
            val root = LinearLayout(this)
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.background = getDrawable(R.drawable.bg_row)
            root.setPadding(dp(6), dp(10), dp(12), dp(10))
            val rowParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            rowParams.bottomMargin = dp(8)

            val check = CheckBox(this)
            check.isChecked = false
            check.contentDescription = track.title
            check.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) selected.add(track.id) else selected.remove(track.id)
                updateCount()
            }
            root.addView(check, LinearLayout.LayoutParams(dp(40), dp(40)))

            val meta = LinearLayout(this)
            meta.orientation = LinearLayout.VERTICAL
            meta.setPadding(dp(4), 0, 0, 0)

            val title = TextView(this)
            title.text = track.title
            title.textSize = 15f
            title.maxLines = 2
            title.setTextColor(0xFFF1F4F9.toInt())
            meta.addView(title)

            val sub = TextView(this)
            sub.text = track.artist + (track.duration?.let { " · " + Matcher.mmss(it) } ?: "")
            sub.textSize = 13f
            sub.setTextColor(0xFF8A93A3.toInt())
            meta.addView(sub)

            val chip = TextView(this)
            chip.textSize = 11f
            chip.setPadding(dp(8), dp(2), dp(8), dp(2))
            chip.background = getDrawable(R.drawable.bg_chip)
            chip.visibility = View.GONE
            val chipParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            chipParams.topMargin = dp(6)
            meta.addView(chip, chipParams)

            val detail = TextView(this)
            detail.textSize = 12f
            detail.setTextColor(0xFF8A93A3.toInt())
            detail.visibility = View.GONE
            meta.addView(detail)

            root.addView(meta, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            root.setOnClickListener { check.isChecked = !check.isChecked }

            listView.addView(root, rowParams)
            rows[track.id] = Row(root, check, title, sub, chip, detail)
        }

        updateCount()
        refresh()
    }

    private fun toggleAll() {
        val all = Session.tracks.isNotEmpty() && selected.size == Session.tracks.size
        selected.clear()
        if (!all) {
            for (track in Session.tracks) selected.add(track.id)
        }
        for ((id, row) in rows) {
            row.check.isChecked = selected.contains(id)
        }
        updateCount()
    }

    private fun updateCount() {
        val total = Session.tracks.size
        val picked = selected.size
        countView.text = if (total == 0) "" else {
            "$total tracks" + if (picked > 0) " · $picked selected" else ""
        }
        selectAllView.text = if (total > 0 && picked == total) {
            getString(R.string.select_none)
        } else {
            getString(R.string.select_all)
        }
        val enabled = picked > 0 && !JobState.running
        downloadButton.isEnabled = enabled
        downloadButton.alpha = if (enabled) 1f else 0.45f
        downloadButton.text = when {
            picked == 0 -> getString(R.string.download)
            picked == total -> "Download all $picked"
            else -> "Download $picked"
        }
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
        progressView.text = "Starting…"
        JobState.markRunning()
        DownloadService.start(this, ids)
        updateCount()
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
                "working" -> "Working"
                "saved" -> "Saved"
                "nomatch" -> "NO MATCH"
                else -> "Failed"
            }
            row.chip.setTextColor(
                when (item.status) {
                    "saved" -> 0xFF1ED760.toInt()
                    "nomatch" -> 0xFFFFCC66.toInt()
                    "failed" -> 0xFFFF6B6B.toInt()
                    else -> 0xFFB9C2CF.toInt()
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
            downloadButton.alpha = 0.45f
        } else if (saved + nomatch + failed > 0) {
            progressView.text = "Finished: $saved saved, $nomatch no match, $failed failed"
            updateCount()
        }
    }

    private fun showUpdateFailure() {
        val text = Updater.message ?: return
        if (updateShown) return
        updateShown = true
        showStatus(text, true)
    }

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

    private fun showStatus(text: String, error: Boolean) {
        statusView.text = text
        statusView.setTextColor(if (error) 0xFFFF8A8A.toInt() else 0xFF8A93A3.toInt())
    }

    private fun dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)
}
