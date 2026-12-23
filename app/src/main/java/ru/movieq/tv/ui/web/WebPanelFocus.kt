package ru.movieq.tv.ui.web

import android.view.View
import android.widget.Button
import ru.movieq.tv.ui.auth.AuthWebViewController
import ru.movieq.tv.ui.search.SearchController

internal class WebPanelFocus(
    private val searchController: () -> SearchController?,
    private val authController: () -> AuthWebViewController?,
    private val currentFocus: () -> View?
) : WebCursorController.PanelFocusProvider {
    override fun focusControlPanel(): Boolean {
        val challenge = activeSearchChallenge()
        if (challenge == null) return authController()?.focusControlPanel() == true
        val target = challenge.getChallengeDoneButton() ?: return false
        target.requestFocus()
        return true
    }

    override fun focusWebContent(): Boolean {
        val challenge = activeSearchChallenge()
        val target = if (challenge != null) challenge.getChallengeWebView() else authController()?.getWebView()
        target ?: return false
        target.requestFocus()
        return true
    }

    override fun focusSiblingPanelButton(forward: Boolean) {
        val challenge = activeSearchChallenge()
        val buttons = if (challenge != null) {
            listOfNotNull(challenge.getChallengeDoneButton(), challenge.getChallengeCloseButton())
        } else {
            val auth = authController() ?: return
            listOfNotNull(auth.getDoneButton(), auth.getPrefillButton(), auth.getBackButton())
        }
        if (buttons.isEmpty()) return

        val currentIndex = buttons.indexOf(currentFocus() as? Button)
        val targetIndex = when {
            currentIndex < 0 && forward -> 0
            currentIndex < 0 -> buttons.lastIndex
            forward -> (currentIndex + 1).coerceAtMost(buttons.lastIndex)
            else -> (currentIndex - 1).coerceAtLeast(0)
        }
        buttons[targetIndex].requestFocus()
    }

    private fun activeSearchChallenge(): SearchController? =
        searchController()?.takeIf { it.isChallengeShowing() }
}
