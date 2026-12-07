package org.touhou.android

import java.io.File

/** Private storage paths and crash/failure record helpers for TH08 backed by `RustCore`. */
internal object Th08LaunchConfig {
    const val LAST_ERROR_NAME = "last_error.txt"
    const val LOG_NAME = "th08.log"
    const val SAVE_RELATIVE_DIR = "saves/th08"
    const val DATA_RELATIVE_DIR = "games/th08"

    fun clearLastError(savesDir: File) {
        runCatching { File(savesDir, LAST_ERROR_NAME).delete() }
    }

    fun consumeLastError(savesDir: File): String? =
        RustCore.consumeLastError(savesDir.absolutePath)

    fun headline(errorText: String): String =
        RustCore.th08ErrorHeadline(errorText)
}
