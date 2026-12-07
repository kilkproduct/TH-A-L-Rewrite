package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH08 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th08InstallValidation {

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    fun inspect(
        directory: File,
        contentValidator: ((File) -> Boolean)? = null,
        fontValidator: ((File) -> Boolean)? = null,
    ): Outcome {
        if (contentValidator == null && fontValidator == null) {
            val reason = RustCore.inspectInstalledDir("th08", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected("No TH08 game data is installed yet. Select th08.dat (or th08.pak) to import.")
        }
        val content = Th08ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH08 game archive (th08.dat or th08.pak). Select your Touhou 8 game files or folder."
            )
        if (!cVal(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 8 (v1.00d) archive. Check that you selected " +
                    "th08.dat (PBGZ) or th08.pak from Touhou 8: Imperishable Night."
            )
        }
        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th08ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fVal(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean =
        RustCore.validateArchive(8, file.absolutePath, true)

    fun isValidBgmFile(file: File): Boolean =
        RustCore.validateBgm(8, file.absolutePath)

    fun isValidFontFile(file: File): Boolean =
        RustCore.isValidFontFile(file.absolutePath)

    internal fun hasValidContentHeaderJvm(file: File): Boolean =
        RustCore.validateArchive(8, file.absolutePath, true)

    internal fun hasValidBgmHeaderJvm(file: File): Boolean =
        RustCore.validateBgm(8, file.absolutePath)
}
