package ru.movieq.tv

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/** HTML UI tests must not inherit a user's selected API source from a previous run. */
internal class HtmlModeRule : ExternalResource() {
    private val preferences get() = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("rutracker_site", Context.MODE_PRIVATE)
    private var previous: String? = null
    override fun before() {
        previous = preferences.getString("interaction_mode", null)
        check(preferences.edit().putString("interaction_mode", "HTML").commit())
    }
    override fun after() { preferences.edit().putString("interaction_mode", previous).commit() }
}
