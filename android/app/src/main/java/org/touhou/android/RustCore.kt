package org.touhou.android

/**
 * Raw JNI gateway into `libtouhou_rust.so` (`rust/launcher-core`).
 *
 * All non-UI launcher business logic — archive/PE32/font binary validators (`TH06`–`TH20`),
 * folder import planning, install inspection, transactional directory swap, CP932 table
 * generation, crash/launch reports, GitHub Releases SemVer/SHA-256 updater verification,
 * Touhou Patch Center (`thcrap`) manifest/musiccmt conversion, TH09 relay netplay protocol
 * & RFC 6455 WebSocket helpers, and touch-controller geometry — executes natively in Rust
 * through these entrypoints.
 */
internal object RustCore {

    init {
        val explicitPath = System.getProperty("touhou.rust.lib")
        if (!explicitPath.isNullOrBlank()) {
            System.load(explicitPath)
        } else {
            System.loadLibrary("touhou_rust")
        }
    }

    /** Forces eager static initialization and returns true when `libtouhou_rust.so` is loaded. */
    fun ensureLoaded(): Boolean = runCatching { true }.getOrDefault(false)

    // --- Archive, PE32, BGM & Font validation ---

    @JvmStatic
    external fun validateArchive(gameNumber: Int, path: String, headerFallback: Boolean): Boolean

    @JvmStatic
    external fun validateBgm(gameNumber: Int, path: String): Boolean

    @JvmStatic
    external fun validateTh12Exe(path: String): Boolean

    @JvmStatic
    external fun pbg3HasVersionEntry(path: String, versionEntry: String): Boolean

    @JvmStatic
    external fun pbg3IndexEntryNames(path: String): Array<String>

    @JvmStatic
    external fun looksLikeFont(header: ByteArray): Boolean

    @JvmStatic
    external fun isValidFontFile(path: String): Boolean

    @JvmStatic
    external fun hasTh07BgmHeader(header: ByteArray): Boolean

    @JvmStatic
    external fun hasValidPbg4Header(header: ByteArray, fileLen: Long): Boolean

    // --- FolderImport, Th06ImportRules, FontInstallRules, FontSetupState, GameRegistry, Swap ---

    @JvmStatic
    external fun planFolderJson(gameId: String, candidatesJson: String): String

    @JvmStatic
    external fun unreadableReason(planJson: String, unreadableNames: Array<String>): String?

    @JvmStatic
    external fun th06IsMusicTrack(name: String): Boolean

    @JvmStatic
    external fun th06IsMusicLoop(name: String): Boolean

    @JvmStatic
    external fun th06IsMusicFile(name: String): Boolean

    @JvmStatic
    external fun th06IsSafeName(name: String): Boolean

    @JvmStatic
    external fun th06RequiredArchiveSet(names: Array<String>): Array<String>?

    @JvmStatic
    external fun th06MatchingArchiveName(names: Array<String>, expected: String): String?

    @JvmStatic
    external fun th06DescribeProblem(names: Array<String>): String

    @JvmStatic
    external fun th06MissingRoles(names: Array<String>): Array<String>

    @JvmStatic
    external fun th06RoleOf(name: String): String?

    @JvmStatic
    external fun importStepsLaunchProblem(gameId: String, installed: Array<String>): String?

    @JvmStatic
    external fun importStepsSlotFor(gameId: String, name: String): String?

    @JvmStatic
    external fun fontNamesFor(gameId: String): Array<String>

    @JvmStatic
    external fun fontStoredName(chosenName: String, header: ByteArray): String?

    @JvmStatic
    external fun fontSetupScreen(fontInstalled: Boolean, permanentlyDismissed: Boolean): String

    @JvmStatic
    external fun fontSetupOffer(fontWorks: Boolean, bundledAvailable: Boolean): String

    @JvmStatic
    external fun fontScanMessage(
        searchFinished: Boolean,
        found: Boolean,
        searchedSharedStorage: Boolean,
    ): String

    @JvmStatic
    external fun fontInstallLabel(scanMessage: String): String

    @JvmStatic
    external fun isGameImported(gamesRoot: String, gameId: String): Boolean

    @JvmStatic
    external fun hasGameFont(gamesRoot: String, gameId: String): Boolean

    @JvmStatic
    external fun hasEnglishPatch(filesDir: String, gameId: String): Boolean

    @JvmStatic
    external fun inspectInstalledDir(gameId: String, dirPath: String): String?

    @JvmStatic
    external fun transactionalRecover(targetPath: String, backupPath: String): String?

    @JvmStatic
    external fun transactionalInstall(
        stagingPath: String,
        targetPath: String,
        backupPath: String,
    ): String?

    // --- CP932 table ---

    @JvmStatic
    external fun cp932GenerateBytes(): ByteArray

    @JvmStatic
    external fun cp932EnsureGenerated(gameDir: String): Boolean

    // --- Crash notes, LaunchReport, LaunchConfig, UI summaries & Poster math ---

    @JvmStatic
    external fun crashNoteSessionWasStarting(saveRoot: String): Boolean

    @JvmStatic
    external fun crashNoteConsume(saveRoot: String): String?

    @JvmStatic
    external fun crashNoteDescribe(note: String): String

    @JvmStatic
    external fun consumeLastError(saveDir: String): String?

    @JvmStatic
    external fun th08ErrorHeadline(errorText: String): String

    @JvmStatic
    external fun genericErrorHeadline(gameLabel: String, errorText: String): String

    @JvmStatic
    external fun reportTailOf(filePath: String): String

    @JvmStatic
    external fun reportLogsFor(saveDir: String?, extraFile: String?): Array<String>

    @JvmStatic
    external fun reportCompose(
        title: String,
        reason: String,
        crashNote: String?,
        appVersion: String,
        platform: String,
        dataDir: String?,
        saveDir: String?,
        logPaths: Array<String>,
    ): String

    @JvmStatic
    external fun reportStore(filesDir: String, report: String)

    @JvmStatic
    external fun reportLast(filesDir: String): String?

    @JvmStatic
    external fun reportSummary(report: String): String

    @JvmStatic
    external fun stageSummary(installed: Boolean, fontInstalled: Boolean, patched: Boolean): String

    @JvmStatic
    external fun requiredArchiveSummary(gameId: String): String

    @JvmStatic
    external fun optionalFilesSummary(gameId: String): String

    @JvmStatic
    external fun looksLikeErrorNotice(message: String): Boolean

    @JvmStatic
    external fun computePosterSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int

    // --- AppUpdater ---

    @JvmStatic
    external fun semverParseStable(raw: String): Long

    @JvmStatic
    external fun semverParseInstalled(raw: String): Long

    @JvmStatic
    external fun isTrustedHttpsUrl(rawUrl: String): Boolean

    @JvmStatic
    external fun isValidSha256Hex(raw: String): Boolean

    @JvmStatic
    external fun constantTimeSha256Eq(a: String, b: String): Boolean

    @JvmStatic
    external fun sha256BytesHex(data: ByteArray): String

    @JvmStatic
    external fun computeFileSha256(path: String): String?

    @JvmStatic
    external fun parseSha256SumsJson(content: String): String

    @JvmStatic
    external fun parseManifestJson(
        manifestJson: String,
        fallbackNotes: String,
        fallbackHtmlUrl: String,
    ): String?

    @JvmStatic
    external fun verifyDownloadedApk(
        apkPath: String,
        expectedSha256: String,
        installedPkg: String?,
        installedVc: Long,
        installedCerts: Array<String>,
        archivePkg: String?,
        archiveVc: Long,
        archiveCerts: Array<String>,
    ): String?

    @JvmStatic
    external fun formatBytesHuman(bytes: Long): String

    // --- ThcrapPatch, PatchInstallPlan, MusicCmt & Netplay ---

    @JvmStatic
    external fun thcrapParseFileList(text: String): Array<String>?

    @JvmStatic
    external fun thcrapParseManifestJson(repoId: String, fallbackId: String, text: String): String?

    @JvmStatic
    external fun patchSupportedFor(gameId: String): Boolean

    @JvmStatic
    external fun patchRoleOfArchive(name: String): String?

    @JvmStatic
    external fun patchOverlayRelativePath(gameId: String, patchFilePath: String): String?

    @JvmStatic
    external fun patchInstallableFiles(gameId: String, files: Array<String>): Array<String>

    @JvmStatic
    external fun patchInstalledNameFor(
        gameId: String,
        patchFilePath: String,
        existingNames: Array<String>,
    ): String?

    @JvmStatic
    external fun convertMusicCmtJsonToTxt(jsonText: String): String?

    @JvmStatic
    external fun netplayNormalizeRoomCode(raw: String): String

    @JvmStatic
    external fun netplayIsValidRoomCode(code: String): Boolean

    @JvmStatic
    external fun netplayEncodeCreate(build: String, unlocked: Int, difficulty: Int, focus: Int): String

    @JvmStatic
    external fun netplayEncodeJoin(
        code: String,
        build: String,
        unlocked: Int,
        difficulty: Int,
        focus: Int,
    ): String

    @JvmStatic
    external fun netplayEncodeReady(): String

    @JvmStatic
    external fun netplayEncodeInput(frame: Int, keys: Int, moving: Int, x: Float, y: Float): String

    @JvmStatic
    external fun netplayEncodeHash(frame: Int, hashUnsigned: Long): String

    @JvmStatic
    external fun netplayEncodeResult(): String

    @JvmStatic
    external fun netplayEncodeLeave(): String

    @JvmStatic
    external fun netplayParseIncomingJson(json: String): String?

    @JvmStatic
    external fun netplayWebSocketAccept(clientKey: String): String

    @JvmStatic
    external fun netplayNormalizeRelayUri(raw: String): String?

    @JvmStatic
    external fun netplayEncodeMaskedFrame(
        opcode: Int,
        payload: ByteArray,
        maskKey: ByteArray,
    ): ByteArray

    // --- TouchBoard & TouchPreferences ---

    @JvmStatic
    external fun touchIsLeftHanded(storedValue: String?): Boolean

    @JvmStatic
    external fun touchValueFor(leftHanded: Boolean): String

    @JvmStatic
    external fun touchCluster(width: Float, height: Float, handedness: Int): FloatArray

    @JvmStatic
    external fun touchRect(controlIdx: Int, width: Float, height: Float, handedness: Int): FloatArray

    @JvmStatic
    external fun touchHitTest(
        controlIdx: Int,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Int,
    ): Boolean

    @JvmStatic
    external fun touchButtonAt(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Int,
        includeAuto: Boolean,
    ): Int

    @JvmStatic
    external fun touchInDeadZone(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Int,
    ): Boolean

    @JvmStatic
    external fun touchSteersAt(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Int,
        alreadySteering: Boolean,
        includeAuto: Boolean,
    ): Boolean

    @JvmStatic
    external fun touchFullThrowOf(height: Float): Float

    @JvmStatic
    external fun touchVectorOf(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        height: Float,
    ): FloatArray

    @JvmStatic
    external fun touchReanchor(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        height: Float,
    ): FloatArray?

    @JvmStatic
    external fun touchDirectionOf(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        screenWidth: Float,
    ): Int

    @JvmStatic
    external fun touchIsActionButtonKey(keycode: Int): Boolean
}
