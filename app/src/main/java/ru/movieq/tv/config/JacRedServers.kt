package ru.movieq.tv.config

/** Checked in order after the active and saved profiles, skipping hidden addresses. */
object JacRedServers {
    const val DEFAULT_URL = "https://jac-red.ru"
    val publicUrls: List<String> = listOf(
        DEFAULT_URL,
        "https://jr.maxvol.pro",
        "https://ru.jac.black",
        "https://jac.red",
        "https://jacred.su"
    )
}
