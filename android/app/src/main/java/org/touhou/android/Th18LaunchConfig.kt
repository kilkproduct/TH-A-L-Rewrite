package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH18 backed by `RustCore`. */
internal object Th18LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th18"
    const val SAVE_RELATIVE_DIR = "saves/th18"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH18", errorText)
}
