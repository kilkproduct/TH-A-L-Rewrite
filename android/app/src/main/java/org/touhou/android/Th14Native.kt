package org.touhou.android

/** TH14 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th14Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(14, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(14, path)
}
