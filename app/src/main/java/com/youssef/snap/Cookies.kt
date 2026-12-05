package com.youssef.snap

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import java.io.File

object Cookies {
    private const val FILE_NAME = "cookies.txt"

    fun file(context: Context): File? =
        File(context.filesDir, FILE_NAME).takeIf { it.exists() && it.length() > 0 }

    fun isSignedIn(context: Context): Boolean = file(context) != null

    /** Reads the cookies the WebView got after login and writes them in yt-dlp's format. */
    fun saveFromWebView(context: Context): Boolean {
        val cm = CookieManager.getInstance()
        cm.flush()
        val expiry = System.currentTimeMillis() / 1000 + 60L * 60 * 24 * 365
        val lines = mutableListOf("# Netscape HTTP Cookie File")
        val sources = listOf(
            "https://www.youtube.com" to ".youtube.com",
            "https://accounts.google.com" to ".google.com"
        )
        for ((pageUrl, domain) in sources) {
            val raw = cm.getCookie(pageUrl) ?: continue
            raw.split("; ").forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@forEach
                val name = pair.substring(0, idx)
                val value = pair.substring(idx + 1)
                lines += "$domain\tTRUE\t/\tTRUE\t$expiry\t$name\t$value"
            }
        }
        val hasAuth = lines.any { it.contains("\tSID\t") || it.contains("\t__Secure-3PSID\t") }
        if (!hasAuth) return false

        File(context.filesDir, FILE_NAME).writeText(lines.joinToString("\n") + "\n")
        // Stop the WebView from rotating these cookies behind our back
        cm.removeAllCookies(null)
        cm.flush()
        return true
    }

    /** Import a cookies.txt (Netscape format) picked by the user. */
    fun importFrom(context: Context, uri: Uri): Boolean {
        val text = context.contentResolver.openInputStream(uri)
            ?.bufferedReader()?.use { it.readText() } ?: return false
        if (!text.contains("youtube.com")) return false
        File(context.filesDir, FILE_NAME).writeText(text)
        return true
    }

    fun clear(context: Context) {
        File(context.filesDir, FILE_NAME).delete()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}