package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH19 backed by `RustCore`. */
internal object Th19LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th19"
    const val SAVE_RELATIVE_DIR = "saves/th19"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH19", errorText)
}
