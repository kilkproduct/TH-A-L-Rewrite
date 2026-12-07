package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH13 backed by `RustCore`. */
internal object Th13LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th13"
    const val SAVE_RELATIVE_DIR = "saves/th13"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH13", errorText)
}
