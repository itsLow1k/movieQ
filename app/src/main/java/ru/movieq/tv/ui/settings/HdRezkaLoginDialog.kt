package ru.movieq.tv.ui.settings

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import okhttp3.HttpUrl
import ru.movieq.tv.data.source.hdrezka.HdRezkaAccessException
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentials
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentialsStore
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite

@Composable
internal fun HdRezkaLoginDialog(
    address: String,
    onSubmitted: (HttpUrl) -> Unit,
    onBrowser: () -> Unit,
    onDismiss: () -> Unit,
    knownAddresses: List<String> = emptyList()
) {
    val context = LocalContext.current
    val store = remember(context) { HdRezkaCredentialsStore(context) }
    SourceLoginDialog(
        title = "Вход в HDRezka",
        address = address,
        loginLabel = "Email",
        tagPrefix = "hdrezka",
        submitLabel = "Войти",
        onDismiss = onDismiss,
        loadCredentials = { store.load().let { it.login to it.password } },
        saveCredentials = { login, password -> store.save(HdRezkaCredentials(login, password)) },
        onSubmit = { login, password ->
            try {
                val origin = checkNotNull(HdRezkaSite.origin(address))
                val knownOrigins = knownAddresses.mapNotNull(HdRezkaSite::origin).toSet()
                val target = HdRezkaClient(origin).resolveLoginOrigin(knownOrigins)
                onSubmitted(HdRezkaClient(target).login(login, password))
            } catch (access: HdRezkaAccessException) {
                if (access.problem == HdRezkaSite.BROWSER_REQUIRED) onBrowser()
                else throw access
            } catch (error: java.io.IOException) {
                Metrics.failure(FailureAt.AUTH, error, point = "rezka")
                throw error
            }
        },
        onBrowser = onBrowser,
        requireCredentials = true
    )
}
