package org.touhou.android

/** TH17 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th17Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(17, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(17, path)
}
