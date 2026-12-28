package ru.movieq.tv.data.settings

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.json.JSONTokener
import ru.movieq.tv.data.network.MovieQVps
import ru.movieq.tv.data.network.VpsSecurity

internal object SourceDirectory {
    private const val LIMIT = 48 * 1024
    private val sourceKeys = mapOf(
        SourceSearchMode.HTML to "rutracker", SourceSearchMode.RUTOR to "rutor",
        SourceSearchMode.HD_REZKA to "hdrezka", SourceSearchMode.JACRED to "jacred"
    )
    private val domain = Regex("""https://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}""")
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetching = AtomicBoolean()
    private val lists = MutableStateFlow<Map<SourceSearchMode, List<String>>>(emptyMap())
    val suggestions = lists.asStateFlow()

    fun parse(text: String): Map<SourceSearchMode, List<String>> {
        require(text.length <= LIMIT && text.count { it == '{' } == 1 && text.count { it == '[' } == sourceKeys.size)
        val input = JSONTokener(text)
        val root = JSONObject(input)
        require(input.nextClean() == '\u0000' && root.length() == sourceKeys.size)
        return sourceKeys.mapValues { (_, key) ->
            val addresses = root.getJSONArray(key)
            require(addresses.length() <= 32)
            List(addresses.length()) { index ->
                val url = addresses.get(index)
                require(url is String && url.length <= 261 && domain.matches(url))
                require(url.substringAfterLast('.') !in setOf("local", "localhost", "internal"))
                url
            }.distinct()
        }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        if (!fetching.compareAndSet(false, true)) return
        worker.launch {
            try {
                sync(app) { MovieQVps.client }
            } finally {
                fetching.set(false)
            }
        }
    }

    internal fun sync(app: Context, client: () -> OkHttpClient) {
        MovieQVps.quietly("sources") {
            val prefs = app.getSharedPreferences("source_directory", Context.MODE_PRIVATE)
            if (lists.value.isEmpty()) MovieQVps.quietly("sources cache") {
                prefs.getString("json", null)?.let {
                    VpsSecurity.checkList(it, prefs.getLong("revision", -1), prefs.getString("signature", null).orEmpty())
                    lists.value = parse(it)
                }
            }
            val request = MovieQVps.request("sources").build()
            client().newCall(request).execute().use { response ->
                if (response.code != 200) {
                    MovieQVps.log("sources", "HTTP " + response.code)
                    return@use
                }
                val body = response.body
                require(body.contentType()?.subtype == "json")
                require(!body.source().request(LIMIT + 1L))
                val text = body.string()
                val revision = requireNotNull(response.header("X-MovieQ-Revision")).toLong()
                val signature = requireNotNull(response.header("X-MovieQ-Signature"))
                VpsSecurity.checkList(text, revision, signature)
                val previous = prefs.getLong("revision", -1)
                require(revision >= previous)
                val checked = parse(text)
                if (revision != previous || lists.value != checked) {
                    check(prefs.edit().putString("json", text).putLong("revision", revision)
                        .putString("signature", signature).commit())
                    lists.value = checked
                }
            }
        }
    }
}
