package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH17 backed by `RustCore`. */
internal object Th17LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th17"
    const val SAVE_RELATIVE_DIR = "saves/th17"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH17", errorText)
}
