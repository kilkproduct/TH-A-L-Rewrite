package org.touhou.android

import java.io.File

/** Folder-import and storage layout rules for Touhou 12: Undefined Fantastic Object, backed by `RustCore`. */
internal object Th12ImportRules {
    const val CONTENT_FILE = "th12.dat"
    const val EXECUTABLE_FILE = "th12.exe"
    const val BGM_FILE = "thbgm.dat"
    const val FONT_FILE = FontInstallRules.FILE_NAME
    const val MINCHO_FONT_FILE = "msmincho.ttc"
    const val SCORE_FILE = "scoreth12.dat"
    const val CONFIG_FILE = "th12.cfg"

    const val ROLE_CONTENT = "game"
    const val ROLE_EXECUTABLE = "executable"
    const val ROLE_MUSIC = ImportSteps.STEP_MUSIC
    const val ROLE_FONT = ImportSteps.STEP_FONT
    const val ROLE_SAVE = "save"

    fun isContentName(name: String): Boolean = name.equals(CONTENT_FILE, ignoreCase = true)
    fun isAlternateContentName(name: String): Boolean =
        name.equals("th12e.dat", ignoreCase = true) || name.equals("th12c.dat", ignoreCase = true)
    fun isAnyContentCandidateName(name: String): Boolean =
        isContentName(name) || isAlternateContentName(name)
    fun isExecutableName(name: String): Boolean = name.equals(EXECUTABLE_FILE, ignoreCase = true)
    fun isAlternateExecutableName(name: String): Boolean =
        name.equals("th12e.exe", ignoreCase = true) || name.equals("th12c.exe", ignoreCase = true)
    fun isBgmName(name: String): Boolean = name.equals(BGM_FILE, ignoreCase = true)
    fun isFontName(name: String): Boolean =
        name.equals(FONT_FILE, ignoreCase = true) || name.equals("msgothic.ttf", ignoreCase = true)
    fun isMinchoFontName(name: String): Boolean =
        name.equals(MINCHO_FONT_FILE, ignoreCase = true) || name.equals("msmincho.ttf", ignoreCase = true)
    fun isAnyFontName(name: String): Boolean = isFontName(name) || isMinchoFontName(name)
    fun isScoreName(name: String): Boolean = name.equals(SCORE_FILE, ignoreCase = true)
    fun isConfigName(name: String): Boolean = name.equals(CONFIG_FILE, ignoreCase = true)

    fun contentFile(directory: File): File? =
        directory.takeIf { it.isDirectory }?.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isContentName(it.name) }

    fun executableFile(directory: File): File? =
        directory.takeIf { it.isDirectory }?.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isExecutableName(it.name) }

    fun bgmFile(directory: File): File? =
        directory.takeIf { it.isDirectory }?.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isBgmName(it.name) }

    fun hasRequiredFiles(directory: File): Boolean =
        contentFile(directory) != null && executableFile(directory) != null

    fun hasMusic(directory: File): Boolean = bgmFile(directory) != null

    fun planFolder(candidates: List<FolderImport.Candidate>): FolderImport.Result =
        FolderImport.planForFolder("th12", candidates)
}
