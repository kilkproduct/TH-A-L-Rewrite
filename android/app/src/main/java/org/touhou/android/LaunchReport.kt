package org.touhou.android

import java.io.File

/** Launch failure report composer, log trimmer, and persistence backed by `RustCore` (`libtouhou_rust.so`). */
internal object LaunchReport {

    const val FILE_NAME = "launch-report.txt"
    val LOG_NAMES = listOf("log.txt")

    fun compose(
        title: String,
        reason: String,
        crashNote: String?,
        appVersion: String,
        platform: String,
        dataDirectory: File?,
        saveDirectory: File?,
        logs: List<File>,
    ): String = RustCore.reportCompose(
        title = title,
        reason = reason,
        crashNote = crashNote,
        appVersion = appVersion,
        platform = platform,
        dataDir = dataDirectory?.absolutePath,
        saveDir = saveDirectory?.absolutePath,
        logPaths = logs.map { it.absolutePath }.toTypedArray(),
    )

    fun tailOf(file: File): String =
        RustCore.reportTailOf(file.absolutePath)

    fun logsFor(saveDirectory: File?, extra: File?): List<File> =
        RustCore.reportLogsFor(saveDirectory?.absolutePath, extra?.absolutePath)
            .map(::File)

    fun store(filesDir: File, report: String) {
        RustCore.reportStore(filesDir.absolutePath, report)
    }

    fun last(filesDir: File): String? =
        RustCore.reportLast(filesDir.absolutePath)

    fun summary(report: String): String =
        RustCore.reportSummary(report)

    fun gameOf(report: String): String? {
        val heading = report.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        for (game in listOf("th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th18", "th19", "th20")) {
            if (heading.startsWith(game, ignoreCase = true) &&
                heading.getOrNull(game.length) == ' '
            ) {
                return game
            }
        }
        return null
    }

    fun shouldOffer(message: String, report: String?): Boolean {
        if (message.isBlank() || report.isNullOrBlank()) return false
        val shown = message.trim()
        return report.contains(shown) || shown.contains(summary(report))
    }
}
