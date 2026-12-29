package ru.movieq.tv

import ru.movieq.tv.ui.common.isTouchDevice
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ru.movieq.tv.ui.theme.TvScreenColors
import androidx.compose.ui.graphics.toArgb
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import java.io.IOException
import java.security.MessageDigest

internal class TermsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val documents = readDocuments()
            if (version(documents).toHexString() != BuildConfig.LEGAL_DOCUMENTS_SHA256) {
                fail()
                return
            }
            showTerms(documents, accepted())
        } catch (_: IOException) {
            fail()
        }
    }

    private fun accept(documents: String) {
        try {
            android.util.AtomicFile(marker()).let { file ->
                val stream = file.startWrite()
                try {
                    stream.write(version(documents))
                    file.finishWrite(stream)
                } catch (error: IOException) {
                    file.failWrite(stream)
                    throw error
                }
            }
            if (accepted()) {
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            } else fail()
        } catch (_: IOException) {
            fail()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun surface(fill: Int, outline: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(14).toFloat()
        setStroke(dp(2), outline)
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun action(title: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 16f
        setPadding(dp(20), 0, dp(20), 0)
        fun paintButton(focused: Boolean) {
            val fill = when {
                focused -> TvScreenColors.focus
                primary -> TvScreenColors.accent
                else -> TvScreenColors.button
            }
            background = surface(fill.toArgb())
            setTextColor(if (focused || primary) TvScreenColors.onFocus.toArgb() else Color.WHITE)
            scaleX = if (focused) 1.04f else 1f
            scaleY = scaleX
        }
        paintButton(false)
        setOnFocusChangeListener { _, focused -> paintButton(focused) }
        setOnClickListener { click() }
    }

    private fun showTerms(documents: String, alreadyAccepted: Boolean) {
        val phone = isTouchDevice() && resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val accent = TvScreenColors.accent.toArgb()
        val muted = Color.rgb(195, 205, 215)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TvScreenColors.background.toArgb())
            fitsSystemWindows = isTouchDevice()
            if (phone) setPadding(dp(12), dp(12), dp(12), dp(12)) else setPadding(dp(48), dp(24), dp(48), dp(22))
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (!phone) addView(label("movieQ", 25f, accent, true))
            addView(label("Условия использования и данные", if (phone) 19f else 23f, Color.WHITE, true).apply {
                if (!phone) setPadding(dp(24), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (!phone) addView(label(documents.lineSequence().first().substringAfterLast("•").trim(), 15f, muted))
        }
        page.addView(header)
        val article = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (phone) setPadding(dp(14), dp(12), dp(14), dp(12)) else setPadding(dp(28), dp(12), dp(32), dp(24))
        }
        article.addView(label("Перед началом работы", 20f, accent, true))
        article.addView(label(
            "movieQ бесплатен для личного использования. Лицензия на приложение не даёт прав на фильмы и другие материалы. " +
                "При просмотре через BitTorrent возможна автоматическая раздача файлов.",
            16f, Color.WHITE
        ).apply { setPadding(0, dp(7), 0, 0) })
        article.addView(label(
            "После принятия условий movieQ автоматически отправляет статистику использования и сбоев. " +
                "Для подсчёта установок передаётся примерный тип устройства без модели. " +
                "В отчётах нет имени, контактных данных, истории просмотров и идентификатора устройства. " +
                "При подключении сервер видит IP-адрес.",
            16f, Color.WHITE
        ).apply { setPadding(0, dp(8), 0, dp(6)) })
        val heading = Regex("""[0-9]+[.] .+""")
        for (line in documents.lineSequence().drop(1).map { it.trim() }.filter { it.isNotEmpty() }) {
            val document = line.startsWith("# ")
            val section = heading.matches(line) || line.startsWith("#")
            val paragraph = label(line.trimStart('#', ' '), when {
                document -> 24f
                section -> 20f
                else -> 16f
            }, if (section) accent else Color.WHITE, section)
            paragraph.setPadding(0, dp(if (section) 16 else 7), 0, 0)
            paragraph.setLineSpacing(dp(3).toFloat(), 1f)
            article.addView(paragraph)
        }
        val reader = ScrollView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            isScrollbarFadingEnabled = false
            addView(article)
            fun highlight(active: Boolean) {
                background = surface(TvScreenColors.panel.toArgb(),
                    if (active) accent else TvScreenColors.divider.toArgb())
            }
            highlight(false)
            setOnFocusChangeListener { _, active -> highlight(active) }
        }
        page.addView(reader, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            setMargins(0, dp(16), 0, dp(16))
        })
        val footer = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (phone) orientation = LinearLayout.VERTICAL
            else addView(label("↑ ↓  Прокрутка", 15f, muted), LinearLayout.LayoutParams(0, -2, 1f))
            if (alreadyAccepted) {
                addView(action("Закрыть", true) { finish() })
            } else {
                addView(action("Отказаться и выйти", false) { finishAndRemoveTask() })
                addView(action("Принимаю условия", true) { accept(documents) },
                    LinearLayout.LayoutParams(-2, -2).apply { if (phone) topMargin = dp(8) else marginStart = dp(20) })
            }
        }
        if (phone) for (index in 0 until footer.childCount) {
            footer.getChildAt(index).layoutParams.width = LinearLayout.LayoutParams.MATCH_PARENT
        }
        page.addView(footer)
        setContentView(page)
        if (!phone) reader.setOnClickListener { footer.getChildAt(1).requestFocus() }
        reader.requestFocus()
    }

    private fun fail() {
        Toast.makeText(this, "Не удалось прочитать или сохранить условия movieQ", Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        private fun android.content.Context.marker() = java.io.File(noBackupFilesDir, "movieq-terms")

        private fun Activity.readDocuments() = listOf("LICENSE", "PRIVACY.md").joinToString("\n\n") { name ->
            assets.open(name).bufferedReader().use { it.readText() }.removePrefix("\uFEFF").replace("\r\n", "\n")
        }

        private fun version(documents: String) =
            MessageDigest.getInstance("SHA-256").digest(documents.toByteArray())

        internal fun hasAccepted(context: android.content.Context) = runCatching { context.accepted() }.getOrDefault(false)

        private fun android.content.Context.accepted(): Boolean {
            val file = marker()
            return file.isFile && file.length() == 32L &&
                file.readBytes().toHexString() == BuildConfig.LEGAL_DOCUMENTS_SHA256
        }

        fun requireAcceptance(activity: Activity): Boolean = with(activity) {
            try {
                if (accepted()) return true
            } catch (_: IOException) {
                // The terms screen handles missing documents and storage errors.
            }
            startActivity(Intent(this, TermsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
            false
        }
    }
}
