package org.touhou.android

import java.io.File

/** Folder-import and layout rules for Touhou 8: Imperishable Night, backed by `RustCore`. */
internal object Th08ImportRules {
    const val RAW_CONTENT_FILE = "th08.dat"
    const val PACK_CONTENT_FILE = "th08.pak"
    const val RAW_BGM_FILE = "thbgm.dat"
    const val PACK_BGM_FILE = "thbgm.pak"
    const val FONT_FILE = FontInstallRules.FILE_NAME
    const val SCORE_FILE = "score.dat"
    const val CONFIG_FILE = "th08.cfg"

    const val ROLE_CONTENT = "game"
    const val ROLE_MUSIC = ImportSteps.STEP_MUSIC
    const val ROLE_FONT = ImportSteps.STEP_FONT
    const val ROLE_SAVE = "save"

    fun isRawContentName(name: String): Boolean = name.equals(RAW_CONTENT_FILE, ignoreCase = true)
    fun isPackContentName(name: String): Boolean = name.equals(PACK_CONTENT_FILE, ignoreCase = true)
    fun isContentName(name: String): Boolean = isRawContentName(name) || isPackContentName(name)

    fun isRawBgmName(name: String): Boolean = name.equals(RAW_BGM_FILE, ignoreCase = true)
    fun isPackBgmName(name: String): Boolean = name.equals(PACK_BGM_FILE, ignoreCase = true)
    fun isBgmName(name: String): Boolean = isRawBgmName(name) || isPackBgmName(name)

    fun isFontName(name: String): Boolean =
        name.equals(FONT_FILE, ignoreCase = true) || name.equals("msgothic.ttf", ignoreCase = true)

    fun isScoreName(name: String): Boolean = name.equals(SCORE_FILE, ignoreCase = true)
    fun isConfigName(name: String): Boolean = name.equals(CONFIG_FILE, ignoreCase = true)

    fun hasContent(directory: File): Boolean = contentFile(directory) != null

    fun contentFile(directory: File): File? {
        if (!directory.isDirectory) return null
        val files = directory.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        return files.firstOrNull { isPackContentName(it.name) }
            ?: files.firstOrNull { isRawContentName(it.name) }
    }

    fun bgmFile(directory: File): File? {
        if (!directory.isDirectory) return null
        val files = directory.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        return files.firstOrNull { isPackBgmName(it.name) }
            ?: files.firstOrNull { isRawBgmName(it.name) }
    }

    fun hasMusic(directory: File): Boolean = bgmFile(directory) != null

    fun planFolder(candidates: List<FolderImport.Candidate>): FolderImport.Result =
        FolderImport.planForFolder("th08", candidates)
}
