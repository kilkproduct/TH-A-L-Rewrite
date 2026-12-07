package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH15 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th15InstallValidation {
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
            val reason = RustCore.inspectInstalledDir("th15", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected("No TH15 game data is installed yet. Pick the folder containing th15.dat to import.")
        }
        val content = Th15ImportRules.contentFile(directory)
            ?: return Outcome.Rejected("Missing TH15 game archive (th15.dat). Pick the folder containing your Touhou 15 game files.")
        if (!cVal(content)) {
            return Outcome.Rejected("${content.name} is not a valid Touhou 15 (v1.00b) archive. Check that you selected th15.dat (THA1) from Touhou 15: Legacy of Lunatic Kingdom.")
        }
        val font = directory.listFiles()?.firstOrNull { it.isFile && it.name.equals(Th15ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fVal(font)) {
            return Outcome.Rejected("${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font.")
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean = RustCore.validateArchive(15, file.absolutePath, true)
    fun isValidBgmFile(file: File): Boolean = RustCore.validateBgm(15, file.absolutePath)
    fun isValidFontFile(file: File): Boolean = RustCore.isValidFontFile(file.absolutePath)
}
