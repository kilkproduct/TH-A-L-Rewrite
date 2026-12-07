package org.touhou.android

/** TH09 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th09Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(9, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(9, path)
}
