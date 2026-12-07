package org.touhou.android

/**
 * Font header and canonical filename rules backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object FontInstallRules {

    /** The file name engines open. */
    const val FILE_NAME = "msgothic.ttc"

    /** True when these bytes begin like a font a font library will open. */
    fun looksLikeFont(header: ByteArray): Boolean =
        RustCore.looksLikeFont(header)

    /** Every name a title can draw its text with, most authoritative first. */
    fun namesFor(gameId: String): List<String> =
        RustCore.fontNamesFor(gameId).toList()

    /** The name to store a chosen file under, or null when it is not a font. */
    fun storedName(chosenName: String, header: ByteArray): String? =
        RustCore.fontStoredName(chosenName, header)
}
