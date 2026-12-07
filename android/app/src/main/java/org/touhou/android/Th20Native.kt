package org.touhou.android

/** TH20 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th20Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(20, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(20, path)
}
