package org.touhou.android

/** TH12 archive and PE32 v1.00b validation bridge backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th12Native {
    fun isAvailable(): Boolean = RustCore.ensureLoaded()
    fun isValidContentArchive(path: String): Boolean = RustCore.validateArchive(12, path, false)
    fun isValidExecutable(path: String): Boolean = RustCore.validateTh12Exe(path)
    fun isValidBgmArchive(path: String): Boolean = RustCore.validateBgm(12, path)
}
