package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH20 backed by `RustCore`. */
internal object Th20LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th20"
    const val SAVE_RELATIVE_DIR = "saves/th20"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH20", errorText)
}
