package org.touhou.android

/** TH15 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th15Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(15, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(15, path)
}
