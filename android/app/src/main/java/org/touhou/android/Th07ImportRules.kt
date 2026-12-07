package org.touhou.android

/**
 * TH07 import and header rules backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object Th07ImportRules {
    val gameFile = "th07.dat"
    val musicFile = "thbgm.dat"
    val musicTableFile = "thbgm.fmt"
    val fontFile = "msgothic.ttc"
    val requiredFiles: List<String> = listOf(gameFile)

    fun isMusicTableFile(name: String): Boolean = name.equals(musicTableFile, ignoreCase = true)

    fun matchingName(names: List<String>, expected: String): String? {
        val matches = names.filter { it.equals(expected, ignoreCase = true) }
        return matches.singleOrNull()
    }

    fun satisfiedRequiredFiles(names: Collection<String>, sizeOf: (String) -> Long?): List<String>? {
        val list = names.toList()
        val resolved = requiredFiles.map { required -> matchingName(list, required) ?: return null }
        val sizes = resolved.map { actual -> sizeOf(actual) ?: return null }
        if (sizes.any { it <= 0L }) return null
        return resolved
    }

    fun launchDataPresent(names: Collection<String>, sizeOf: (String) -> Long?): Boolean =
        satisfiedRequiredFiles(names, sizeOf) != null

    fun hasBgmHeader(header: ByteArray): Boolean = RustCore.hasTh07BgmHeader(header)

    fun isMusicFile(name: String): Boolean = name.equals(musicFile, ignoreCase = true)

    fun isMusicAsset(name: String): Boolean = isMusicFile(name) || isMusicTableFile(name)

    fun isFontFile(name: String): Boolean = name.equals(fontFile, ignoreCase = true)

    fun hasFontMagic(signature: ByteArray): Boolean = RustCore.looksLikeFont(signature)
}
