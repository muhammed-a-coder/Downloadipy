package com.muhammed.downloadipy

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL

/**
 * yt-dlp ships inside the APK, pinned by youtubedl-android, so a change on
 * YouTube's side breaks downloads until a new build is published. Start the
 * library first, then ask it for its current release, once per app process.
 * The copy inside the app is never touched, so a phone with no connection
 * keeps working exactly as before and a failed update costs nothing but a
 * message.
 */
object Updater {

    /** Set when the start or the update failed; null while it worked. */
    @Volatile
    var message: String? = null
        private set

    /** True once the attempt is over, whether it worked or not. */
    @Volatile
    var finished = false
        private set

    @Volatile
    private var started = false

    @Synchronized
    fun run(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        Thread {
            try {
                // The update cannot run before the library is initialised; that
                // was the "instance not initialized" bug in 1.4.2.
                try {
                    YoutubeDL.getInstance().init(app)
                } catch (error: Exception) {
                    message = "yt-dlp could not start: " + reason(error) +
                        ". Downloads will not work until this succeeds; if it keeps failing, reinstall the app."
                    return@Thread
                }

                try {
                    YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                    message = null
                } catch (error: Exception) {
                    val bundled = try {
                        YoutubeDL.getInstance().version(app)
                    } catch (ignored: Exception) {
                        null
                    }
                    message = buildString {
                        append("Could not update yt-dlp")
                        if (!bundled.isNullOrBlank()) {
                            append("; still using the copy inside the app ($bundled)")
                        }
                        append(": ")
                        append(reason(error))
                        append(". If downloads start failing, YouTube changed something and a new app build is needed.")
                    }
                }
            } finally {
                finished = true
            }
        }.start()
    }

    private fun reason(error: Exception): String =
        (error.message ?: error.javaClass.simpleName).lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.removeSuffix(".")
            ?: error.javaClass.simpleName
}
