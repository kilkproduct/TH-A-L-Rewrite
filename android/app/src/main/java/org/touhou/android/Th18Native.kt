package org.touhou.android

/** TH18 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th18Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(18, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(18, path)
}
