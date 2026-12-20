package com.muhammed.downloadipy

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Spotify sign-in with OAuth PKCE: no client secret is shipped, because there
 * is none to ship. The app opens Spotify's own page, Spotify sends the phone
 * back to com.muhammed.downloadipy://callback with a one-time code, and the app
 * trades that code for a token. Only the two read-only playlist scopes are
 * asked for; nothing here can change anything in the account.
 */
object SpotifyAuth {

    const val CLIENT_ID = "ca000c2a69124306ac8541bba2bee39d"
    const val REDIRECT = "com.muhammed.downloadipy://callback"
    const val SCOPES = "playlist-read-private playlist-read-collaborative"

    private const val PREFS = "spotify"
    private const val AUTHORIZE = "https://accounts.spotify.com/authorize"
    private const val TOKEN = "https://accounts.spotify.com/api/token"

    fun isSignedIn(context: Context): Boolean =
        !prefs(context).getString(KEY_REFRESH, null).isNullOrEmpty()

    fun accountName(context: Context): String? = prefs(context).getString(KEY_NAME, null)

    /** Opens Spotify's sign-in page in the browser. */
    fun signIn(context: Context) {
        val verifier = randomString(64)
        val state = randomString(16)
        val challenge = base64Url(sha256(verifier.toByteArray(Charsets.US_ASCII)))
        prefs(context).edit()
            .putString(KEY_VERIFIER, verifier)
            .putString(KEY_STATE, state)
            .apply()

        val url = AUTHORIZE + "?" + form(
            "client_id" to CLIENT_ID,
            "response_type" to "code",
            "redirect_uri" to REDIRECT,
            "code_challenge_method" to "S256",
            "code_challenge" to challenge,
            "state" to state,
            "scope" to SCOPES,
            "show_dialog" to "false"
        )
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Called when Spotify sends the phone back. Returns null on success. */
    fun handleRedirect(context: Context, uri: Uri): String? {
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrEmpty()) {
            return "Spotify did not sign you in: $error"
        }
        val code = uri.getQueryParameter("code")
            ?: return "Spotify came back without a code. Try signing in again."
        val state = uri.getQueryParameter("state")
        val store = prefs(context)
        if (state != store.getString(KEY_STATE, null)) {
            return "That sign-in did not match this app. Try again."
        }
        val verifier = store.getString(KEY_VERIFIER, null)
            ?: return "The sign-in expired. Try again."

        val body = form(
            "client_id" to CLIENT_ID,
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT,
            "code_verifier" to verifier
        )
        val json = post(TOKEN, body)
            ?: return "Could not reach Spotify. Check the connection and try again."
        val access = json.optString("access_token")
        if (access.isEmpty()) {
            return json.optString("error_description")
                .ifEmpty { "Spotify refused the sign-in." }
        }
        val refresh = json.optString("refresh_token")
        store.edit()
            .putString(KEY_ACCESS, access)
            .putString(KEY_REFRESH, refresh.ifEmpty { store.getString(KEY_REFRESH, null) ?: "" })
            .putLong(KEY_EXPIRES, System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
            .remove(KEY_VERIFIER)
            .remove(KEY_STATE)
            .apply()
        return null
    }

    /** A usable access token, refreshed when it is close to expiring. */
    fun token(context: Context): String? {
        val store = prefs(context)
        val access = store.getString(KEY_ACCESS, null)
        val expires = store.getLong(KEY_EXPIRES, 0L)
        if (!access.isNullOrEmpty() && System.currentTimeMillis() < expires - 60_000) {
            return access
        }
        val refresh = store.getString(KEY_REFRESH, null)
        if (refresh.isNullOrEmpty()) return null
        val json = post(
            TOKEN,
            form(
                "client_id" to CLIENT_ID,
                "grant_type" to "refresh_token",
                "refresh_token" to refresh
            )
        ) ?: return null
        val fresh = json.optString("access_token")
        if (fresh.isEmpty()) return null
        store.edit()
            .putString(KEY_ACCESS, fresh)
            .putLong(KEY_EXPIRES, System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
            .apply()
        return fresh
    }

    fun rememberName(context: Context, name: String?) {
        if (!name.isNullOrEmpty()) prefs(context).edit().putString(KEY_NAME, name).apply()
    }

    fun signOut(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun post(url: String, body: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val bytes = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { out: OutputStream -> out.write(bytes) }
            val stream = if (connection.responseCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val text = stream?.bufferedReader()?.use { it.readText() } ?: return null
            JSONObject(text)
        } catch (error: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (key, value) -> key + "=" + Uri.encode(value) }

    private fun randomString(length: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val random = SecureRandom()
        return buildString {
            repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private const val KEY_ACCESS = "access"
    private const val KEY_REFRESH = "refresh"
    private const val KEY_EXPIRES = "expires"
    private const val KEY_VERIFIER = "verifier"
    private const val KEY_STATE = "state"
    private const val KEY_NAME = "name"
}
