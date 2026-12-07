package org.touhou.android

/** TH08 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th08Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(8, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(8, path)
}
