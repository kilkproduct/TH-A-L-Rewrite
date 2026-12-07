package org.touhou.android

/** TH16 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th16Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(16, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(16, path)
}
