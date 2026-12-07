package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH16 backed by `RustCore`. */
internal object Th16LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th16"
    const val SAVE_RELATIVE_DIR = "saves/th16"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH16", errorText)
}
