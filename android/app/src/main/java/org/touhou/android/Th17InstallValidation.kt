package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH17 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th17InstallValidation {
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
            val reason = RustCore.inspectInstalledDir("th17", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected("No TH17 game data is installed yet. Pick the folder containing th17.dat to import.")
        }
        val content = Th17ImportRules.contentFile(directory)
            ?: return Outcome.Rejected("Missing TH17 game archive (th17.dat). Pick the folder containing your Touhou 17 game files.")
        if (!cVal(content)) {
            return Outcome.Rejected("${content.name} is not a valid Touhou 17 (v1.00b) archive. Check that you selected th17.dat (THA1) from Touhou 17: Wily Beast and Weakest Creature.")
        }
        val font = directory.listFiles()?.firstOrNull { it.isFile && it.name.equals(Th17ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fVal(font)) {
            return Outcome.Rejected("${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font.")
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean = RustCore.validateArchive(17, file.absolutePath, true)
    fun isValidBgmFile(file: File): Boolean = RustCore.validateBgm(17, file.absolutePath)
    fun isValidFontFile(file: File): Boolean = RustCore.isValidFontFile(file.absolutePath)
}
