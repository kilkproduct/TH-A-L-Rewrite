package org.touhou.android

import android.content.Context

/** Registration is derived from atomically installed private game directories via `RustCore`. */
internal class GameRegistry(context: Context) {
    private val filesDir = context.filesDir
    private val root = java.io.File(filesDir, "games")

    fun isImported(gameId: String): Boolean =
        RustCore.isGameImported(root.absolutePath, gameId)

    fun hasFont(gameId: String): Boolean =
        RustCore.hasGameFont(root.absolutePath, gameId)

    fun hasEnglishPatch(gameId: String): Boolean =
        RustCore.hasEnglishPatch(filesDir.absolutePath, gameId)
}
