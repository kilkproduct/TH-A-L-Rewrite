package org.touhou.android

/**
 * PBG3 archive inspection bridge backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object Pbg3Native {
    fun hasVersionEntry(archivePath: String): Boolean =
        RustCore.pbg3HasVersionEntry(archivePath, "ver0102.dat")

    /**
     * Entry names from a PBG3 archive's index, or an empty array when the file is
     * not a readable archive.
     */
    fun indexEntryNames(archivePath: String): Array<String> =
        RustCore.pbg3IndexEntryNames(archivePath)
}
