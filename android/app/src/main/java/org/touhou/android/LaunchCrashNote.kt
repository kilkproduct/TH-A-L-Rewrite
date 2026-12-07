package org.touhou.android

import java.io.File

/** Crash note consumption and user hint formatting backed by `RustCore` (`libtouhou_rust.so`). */
internal object LaunchCrashNote {

    const val CRASH_FILE = "launch.crash.txt"
    const val SESSION_FILE = "launch.in-progress"

    fun consume(saveRoot: File): String? =
        RustCore.crashNoteConsume(saveRoot.absolutePath)

    fun sessionWasStarting(saveRoot: File): Boolean =
        RustCore.crashNoteSessionWasStarting(saveRoot.absolutePath)

    fun describe(note: String): String =
        RustCore.crashNoteDescribe(note)
}
