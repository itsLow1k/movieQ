package ru.movieq.tv.config

/** Checked in order after the active and saved profiles, skipping hidden addresses. */
object JacRedServers {
    const val DEFAULT_URL = "https://jac.red"
    val publicUrls: List<String> = listOf(
        DEFAULT_URL,
        "https://ru.jac.black",
        "https://jac.black",
        "https://jr.maxvol.pro",
        "https://jac-red.ru",
        "https://nmjc.duckdns.org",
        "https://jac.stull.xyz",
        "https://jacred.su"
    )
}
