package ru.movieq.tv

import android.app.Application
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.ui.hdrezka.HdRezkaResults
import ru.movieq.tv.data.source.hdrezka.HdRezkaBrowserSession

class MovieQApp : Application() {
    internal var hdRezkaResults: HdRezkaResults? = null

    override fun onCreate() {
        super.onCreate()
        AppErrorLogger.initialize(this)
        AppErrorLogger.installGlobalHandler()
        ExternalNetwork.initialize(this)
        HdRezkaBrowserSession.initialize(this)
        AppErrorLogger.log(
            tag = "MovieQApp",
            message = "Application started. Error log file: ${AppErrorLogger.getLogFilePath()}"
        )
    }
}
