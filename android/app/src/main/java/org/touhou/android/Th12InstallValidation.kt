package org.touhou.android

import java.io.File

/** Validation of an imported or staged TH12 directory backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th12InstallValidation {

    sealed class Outcome {
        data object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    fun inspect(
        directory: File,
        contentValidator: ((File) -> Boolean)? = null,
        executableValidator: ((File) -> Boolean)? = null,
        fontValidator: ((File) -> Boolean)? = null,
    ): Outcome {
        if (contentValidator == null && executableValidator == null && fontValidator == null) {
            val reason = RustCore.inspectInstalledDir("th12", directory.absolutePath)
            return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
        }
        val cVal = contentValidator ?: ::isValidContentFile
        val eVal = executableValidator ?: ::isValidExecutableFile
        val fVal = fontValidator ?: ::isValidFontFile
        if (!directory.isDirectory) {
            return Outcome.Rejected(
                "No Touhou 12 game files are imported yet. Import your game files folder to play."
            )
        }
        val content = Th12ImportRules.contentFile(directory)
            ?: return Outcome.Rejected(
                "Missing th12.dat. Import the folder containing your Touhou 12 game files."
            )
        if (!cVal(content)) {
            return Outcome.Rejected(
                "${content.name} is not a valid Touhou 12 (v1.00b) archive. Check that you selected " +
                    "your Touhou 12: Undefined Fantastic Object game files."
            )
        }
        val executable = Th12ImportRules.executableFile(directory)
            ?: return Outcome.Rejected(
                "Missing th12.exe (v1.00b). Touhou 12 requires both th12.dat and th12.exe."
            )
        if (!eVal(executable)) {
            return Outcome.Rejected(
                "${executable.name} is not a valid Touhou 12 v1.00b executable. Update or select " +
                    "the original Touhou 12 v1.00b game files."
            )
        }
        val fonts = directory.listFiles()
            ?.filter { it.isFile && Th12ImportRules.isAnyFontName(it.name) }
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
        RustCore.validateArchive(12, file.absolutePath, true)

    fun isValidExecutableFile(file: File): Boolean =
        RustCore.validateTh12Exe(file.absolutePath)

    fun isValidBgmFile(file: File): Boolean =
        RustCore.validateBgm(12, file.absolutePath)

    fun isValidFontFile(file: File): Boolean =
        RustCore.isValidFontFile(file.absolutePath)

    internal fun hasValidTha1HeaderJvm(file: File): Boolean =
        RustCore.validateArchive(12, file.absolutePath, true)

    internal fun hasValidTh12ExecutableJvm(file: File): Boolean =
        RustCore.validateTh12Exe(file.absolutePath)

    internal fun hasValidBgmHeaderJvm(file: File): Boolean =
        RustCore.validateBgm(12, file.absolutePath)
}
