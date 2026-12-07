package org.touhou.android

/** TH10 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th10Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(10, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(10, path)
}
