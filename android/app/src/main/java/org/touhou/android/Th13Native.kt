package org.touhou.android

/** TH13 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th13Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(13, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(13, path)
}
