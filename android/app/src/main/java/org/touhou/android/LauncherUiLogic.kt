package org.touhou.android

/**
 * Pure presentation helpers for the Stage launcher, kept free of Compose types so
 * every behavior can be unit-tested directly on the JVM and delegated to `RustCore`.
 */
internal object LauncherUiLogic {

    /**
     * Picks the title to focus first on the Cover-Art Stage: the first installed
     * title in catalog order, falling back to the first catalog entry when nothing
     * is imported yet.
     */
    fun pickFeaturedTitle(titles: List<TitleMeta>, installed: Map<String, Boolean>): TitleMeta =
        titles.firstOrNull { installed[it.id] == true } ?: titles.first()

    /** Index of [pickFeaturedTitle] inside [titles], or 0 if empty. */
    fun pickInitialPageIndex(titles: List<TitleMeta>, installed: Map<String, Boolean>): Int {
        if (titles.isEmpty()) return 0
        val target = pickFeaturedTitle(titles, installed).id
        return titles.indexOfFirst { it.id == target }.coerceAtLeast(0)
    }

    /** Count of titles currently imported and ready to play. */
    fun installedCount(titles: List<TitleMeta>, installed: Map<String, Boolean>): Int =
        titles.count { installed[it.id] == true }

    /** Concise single-line readiness subtitle shown on the Stage dossier. */
    fun stageSummary(
        @Suppress("UNUSED_PARAMETER") title: TitleMeta,
        installed: Boolean,
        fontInstalled: Boolean,
        patched: Boolean,
    ): String = RustCore.stageSummary(installed, fontInstalled, patched)

    /** Required game files summary used in setup and diagnostics for each title. */
    fun requiredArchiveSummary(gameId: String): String =
        RustCore.requiredArchiveSummary(gameId)

    /** Optional files automatically picked up from the chosen game files folder. */
    fun optionalFilesSummary(gameId: String): String =
        RustCore.optionalFilesSummary(gameId)

    /** True when a transient launcher notice describes a failure or rejection. */
    fun looksLikeErrorNotice(message: String): Boolean =
        RustCore.looksLikeErrorNotice(message)
}
