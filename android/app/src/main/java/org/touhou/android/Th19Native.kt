package org.touhou.android

/** TH19 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th19Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(19, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(19, path)
}
