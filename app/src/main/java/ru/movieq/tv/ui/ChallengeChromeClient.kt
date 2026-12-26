package ru.movieq.tv.ui

import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient

internal abstract class ChallengeChromeClient : WebChromeClient() {
    protected abstract fun onChallengeBlocked()

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
        val message = consoleMessage.message()
        if (message.contains("Refused to load the script") &&
            message.contains("Content Security Policy") &&
            (message.contains("/cdn-cgi/challenge-platform/") || message.contains("https://challenges.cloudflare.com/"))
        ) {
            onChallengeBlocked()
            return true
        }
        return super.onConsoleMessage(consoleMessage)
    }

    companion object {
        const val BLOCKED = "WebView заблокировал проверку Cloudflare. Обновите Android System WebView."
    }
}
