package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH19 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th19InstallValidation {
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
            val reason = RustCore.inspectInstalledDir("th19", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected("No TH19 game data is installed yet. Pick the folder containing th19.dat to import.")
        }
        val content = Th19ImportRules.contentFile(directory)
            ?: return Outcome.Rejected("Missing TH19 game archive (th19.dat). Pick the folder containing your Touhou 19 game files.")
        if (!cVal(content)) {
            return Outcome.Rejected("${content.name} is not a valid Touhou 19 archive. Check that you selected th19.dat (THA1) from Touhou 19: Unfinished Dream of All Living Ghost.")
        }
        val font = directory.listFiles()?.firstOrNull { it.isFile && it.name.equals(Th19ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fVal(font)) {
            return Outcome.Rejected("${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font.")
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean = RustCore.validateArchive(19, file.absolutePath, true)
    fun isValidBgmFile(file: File): Boolean = RustCore.validateBgm(19, file.absolutePath)
    fun isValidFontFile(file: File): Boolean = RustCore.isValidFontFile(file.absolutePath)
}
