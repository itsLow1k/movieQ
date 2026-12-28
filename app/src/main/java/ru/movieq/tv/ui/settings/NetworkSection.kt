package ru.movieq.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.network.NetworkSettings
import ru.movieq.tv.data.network.ProxyCredentials

@Composable
internal fun NetworkSection(
    rows: SettingsRows,
    saving: Boolean,
    showChoice: (ChoiceRequest) -> Unit,
    showEditor: (EditorRequest) -> Unit,
    save: (NetworkSettings) -> Unit
) {
    val network by ExternalNetwork.settings.collectAsStateWithLifecycle()
    fun editProxy(enableOnSave: Boolean) {
        showEditor(EditorRequest(
            "Адрес HTTP-прокси", "Введите адрес и порт, например proxy.example:8080.",
            network.proxyAddress,
            validate = {
                val endpoint = NetworkSettings.parseProxy(it)
                when {
                    endpoint == null -> "Укажите адрес и порт HTTP-прокси"
                    network.credentialsUnavailable && endpoint != NetworkSettings.parseProxy(network.proxyAddress) ->
                        "Сначала укажите новые данные прокси или выберите «Без авторизации»."
                    else -> null
                }
            }
        ) { value ->
            save(network.withProxyAddress(requireNotNull(NetworkSettings.parseProxy(value)), enableOnSave))
        })
    }

    rows.Group("Прокси", "proxyMode") {
        val proxyModeSummary = when {
            saving -> "Сохраняем…"
            network.blocked -> "Прокси заблокирован. Проверьте авторизацию."
            network.proxyEnabled -> "Внешний HTTP-прокси"
            else -> "Настройки Android"
        }
        rows.SettingRow("proxyMode", "Режим прокси", proxyModeSummary) {
            if (saving) return@SettingRow
            showChoice(ChoiceRequest(
                "Режим прокси", "Прокси нужен только для соединений movieQ. TorrServe использует сеть Android.",
                network.proxyEnabled.toString(), listOf(Choice("Настройки Android", "false"), Choice("HTTP-прокси приложения", "true"))
            ) { choice ->
                val enabled = choice.toBoolean()
                if (enabled && NetworkSettings.parseProxy(network.proxyAddress) == null) editProxy(enableOnSave = true)
                else save(network.copy(proxyEnabled = enabled))
            })
        }
        val proxySummary = when {
            network.proxyAddress.isBlank() -> "Не задан"
            network.proxyEnabled -> network.proxyAddress
            else -> "${network.proxyAddress} · выключен"
        }
        rows.SettingRow("proxyAddress", "Адрес HTTP-прокси", proxySummary) {
            if (!saving) editProxy(enableOnSave = false)
        }
        val credentials = network.proxyCredentials
        rows.SettingRow(
            "proxyAuth", "Авторизация HTTP-прокси",
            when {
                network.credentialsUnavailable -> "Не удалось прочитать данные. Введите заново или выберите «Без авторизации»."
                credentials == null -> "Без авторизации"
                else -> "Логин и пароль сохранены"
            }
        ) {
            if (saving) return@SettingRow
            val address = NetworkSettings.parseProxy(network.proxyAddress)
            if (address == null) {
                editProxy(enableOnSave = false)
                return@SettingRow
            }
            showChoice(ChoiceRequest(
                "Авторизация HTTP-прокси", "Укажите логин и пароль, если их требует прокси.",
                (credentials != null).toString(),
                listOf(Choice("Без авторизации", "false"), Choice("Логин и пароль", "true"))
            ) { choice ->
                if (choice.toBoolean()) {
                    showEditor(EditorRequest(
                        "Логин прокси", "Введите логин для ${address.authority}.", credentials?.username.orEmpty(),
                        validate = { if (!ProxyCredentials.validUsername(it)) "Введите логин без двоеточия" else null }
                    ) { username ->
                        showEditor(EditorRequest(
                            "Пароль прокси", "Введите пароль для ${address.authority}.", credentials?.password.orEmpty(),
                            password = true,
                            validate = { if (!ProxyCredentials.validPassword(it)) "Введите корректный пароль" else null }
                        ) { password ->
                            save(network.copy(proxyCredentials = ProxyCredentials(username, password), credentialsUnavailable = false))
                        })
                    })
                } else {
                    save(network.copy(proxyCredentials = null, credentialsUnavailable = false))
                }
            })
        }
    }
}
