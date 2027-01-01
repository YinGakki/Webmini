package com.rx.geminipro

/** Port of Webmini's loopback proxy, set by the app before AI Studio downloads. */
object AiDownloadProxy {
    @Volatile
    var port: Int = 0
}
