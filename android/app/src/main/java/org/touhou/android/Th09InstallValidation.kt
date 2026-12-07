package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH09 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th09InstallValidation {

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
            val reason = RustCore.inspectInstalledDir("th09", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No TH09 game data is installed yet. Pick the folder containing th09.dat to import."
            )
        }
        val content = Th09ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH09 game archive (th09.dat). Pick the folder containing your Touhou 9 game files."
            )
        if (!cVal(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 9 (v1.50a) archive. Check that you selected " +
                    "th09.dat (PBGZ) from Touhou 9: Phantasmagoria of Flower View."
            )
        }
        val font = directory.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(Th09ImportRules.FONT_FILE, ignoreCase = true) }
        if (font != null && !fVal(font)) {
            return Outcome.Rejected(
                "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            )
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean =
        RustCore.validateArchive(9, file.absolutePath, true)

    fun isValidBgmFile(file: File): Boolean =
        RustCore.validateBgm(9, file.absolutePath)

    fun isValidFontFile(file: File): Boolean =
        RustCore.isValidFontFile(file.absolutePath)

    internal fun hasValidPbgzHeaderJvm(file: File): Boolean =
        RustCore.validateArchive(9, file.absolutePath, true)

    internal fun hasValidBgmHeaderJvm(file: File): Boolean =
        RustCore.validateBgm(9, file.absolutePath)
}
