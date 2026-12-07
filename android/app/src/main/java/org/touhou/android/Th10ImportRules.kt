package org.touhou.android

import java.io.File

/** Folder-import and storage layout rules for Touhou 10: Mountain of Faith, backed by `RustCore`. */
internal object Th10ImportRules {
    const val CONTENT_FILE = "th10.dat"
    const val BGM_FILE = "thbgm.dat"
    const val FONT_FILE = FontInstallRules.FILE_NAME
    const val SCORE_FILE = "scoreth10.dat"
    const val CONFIG_FILE = "th10.cfg"

    const val ROLE_CONTENT = "game"
    const val ROLE_MUSIC = ImportSteps.STEP_MUSIC
    const val ROLE_FONT = ImportSteps.STEP_FONT
    const val ROLE_SAVE = "save"

    fun isContentName(name: String): Boolean = name.equals(CONTENT_FILE, ignoreCase = true)
    fun isAlternateContentName(name: String): Boolean =
        name.equals("th10e.dat", ignoreCase = true) || name.equals("th10c.dat", ignoreCase = true)
    fun isAnyContentCandidateName(name: String): Boolean =
        isContentName(name) || isAlternateContentName(name)
    fun isBgmName(name: String): Boolean = name.equals(BGM_FILE, ignoreCase = true)
    fun isFontName(name: String): Boolean =
        name.equals(FONT_FILE, ignoreCase = true) || name.equals("msgothic.ttf", ignoreCase = true)
    fun isScoreName(name: String): Boolean = name.equals(SCORE_FILE, ignoreCase = true)
    fun isConfigName(name: String): Boolean = name.equals(CONFIG_FILE, ignoreCase = true)

    fun contentFile(directory: File): File? =
        directory.takeIf { it.isDirectory }?.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isContentName(it.name) }

    fun bgmFile(directory: File): File? =
        directory.takeIf { it.isDirectory }?.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && isBgmName(it.name) }

    fun hasContent(directory: File): Boolean = contentFile(directory) != null
    fun hasMusic(directory: File): Boolean = bgmFile(directory) != null

    fun planFolder(candidates: List<FolderImport.Candidate>): FolderImport.Result =
        FolderImport.planForFolder("th10", candidates)
}
