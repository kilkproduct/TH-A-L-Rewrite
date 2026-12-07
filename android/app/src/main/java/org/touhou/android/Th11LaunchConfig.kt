package org.touhou.android

import java.io.File

/** Storage path conventions and error handoff for TH11 backed by `RustCore`. */
internal object Th11LaunchConfig {
    const val DATA_RELATIVE_DIR = "games/th11"
    const val SAVE_RELATIVE_DIR = "saves/th11"
    const val LAST_ERROR_FILE = "last_error.txt"

    fun consumeLastError(saveDir: File): String? =
        RustCore.consumeLastError(saveDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.genericErrorHeadline("TH11", errorText)
}
