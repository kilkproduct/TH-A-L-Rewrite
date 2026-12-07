package org.touhou.android

import java.io.IOException

/**
 * TH06 archive and music resolution rules backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object Th06ImportRules {
    fun isMusicTrack(name: String): Boolean = RustCore.th06IsMusicTrack(name)

    fun isMusicLoopPoints(name: String): Boolean = RustCore.th06IsMusicLoop(name)

    fun isMusicFile(name: String): Boolean = RustCore.th06IsMusicFile(name)

    fun safeName(name: String): String {
        if (!RustCore.th06IsSafeName(name)) {
            throw IOException("Unsafe filename in selected folder")
        }
        return name
    }

    fun requiredArchiveSet(names: Collection<String>): List<String>? =
        RustCore.th06RequiredArchiveSet(names.toTypedArray())?.toList()

    fun matchingArchiveName(names: Collection<String>, expected: String): String? =
        RustCore.th06MatchingArchiveName(names.toTypedArray(), expected)

    fun describeProblem(names: Collection<String>): String =
        RustCore.th06DescribeProblem(names.toTypedArray())

    fun missingRoles(names: Collection<String>): List<String> =
        RustCore.th06MissingRoles(names.toTypedArray()).toList()

    fun roleOf(name: String): String? = RustCore.th06RoleOf(name)
}
