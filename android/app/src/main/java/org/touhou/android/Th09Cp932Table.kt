package org.touhou.android

import java.io.File

/**
 * Generates the deterministic 131,072-byte CP932 (Shift-JIS / Windows-31J) ->
 * UTF-16LE lookup table (`cp932.bin`) via `RustCore` (`libtouhou_rust.so`).
 */
internal object Th09Cp932Table {
    const val FILE_NAME = "cp932.bin"
    const val TABLE_BYTES = 131_072 // 65,536 entries * 2 bytes (UTF-16LE)

    /** Computes the 131,072-byte CP932 -> UTF-16LE lookup table in Rust. */
    fun generateBytes(): ByteArray = RustCore.cp932GenerateBytes()

    /** Ensures `<gameDir>/cp932.bin` exists with the expected 131,072-byte size. */
    fun ensureGenerated(gameDir: File): Boolean =
        RustCore.cp932EnsureGenerated(gameDir.absolutePath)
}
