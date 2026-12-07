package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH11 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th11InstallValidation {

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
            val reason = RustCore.inspectInstalledDir("th11", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No TH11 game data is installed yet. Pick the folder containing th11.dat to import."
            )
        }
        val content = Th11ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing TH11 game archive (th11.dat). Pick the folder containing your Touhou 11 game files."
            )
        if (!cVal(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 11 (v1.00a) archive. Check that you selected " +
                    "th11.dat (THA1) from Touhou 11: Subterranean Animism."
            )
        }
        val fonts = directory.listFiles()
            ?.filter { it.isFile && Th11ImportRules.isAnyFontName(it.name) }
            .orEmpty()
        for (font in fonts) {
            if (!fVal(font)) {
                return Outcome.Rejected(
                    "${font.name} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
                )
            }
        }
        return Outcome.Ready
    }

    fun isValidContentFile(file: File): Boolean =
        RustCore.validateArchive(11, file.absolutePath, true)

    fun isValidBgmFile(file: File): Boolean =
        RustCore.validateBgm(11, file.absolutePath)

    fun isValidFontFile(file: File): Boolean =
        RustCore.isValidFontFile(file.absolutePath)

    internal fun hasValidTha1HeaderJvm(file: File): Boolean =
        RustCore.validateArchive(11, file.absolutePath, true)

    internal fun hasValidBgmHeaderJvm(file: File): Boolean =
        RustCore.validateBgm(11, file.absolutePath)
}
