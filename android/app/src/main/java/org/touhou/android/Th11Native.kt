package org.touhou.android

/** TH11 archive validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th11Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(11, path, false)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(11, path)
}
