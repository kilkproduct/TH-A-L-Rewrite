package org.touhou.android

import java.io.File

/** Storage path conventions, crash/error handoff, and netplay preferences for TH09 backed by `RustCore`. */
internal object Th09LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th09"
    const val SAVE_RELATIVE_DIR = "saves/th09"
    const val LAST_ERROR_FILE = "last_error.txt"

    const val NETPLAY_PREFS_FILE = "th09_netplay"
    const val KEY_RELAY_URL = "relay_url"
    const val KEY_BUILD_ID = "build_id"
    const val DEFAULT_BUILD_ID = "th09-android-1.50a"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH09", errorText)
}
