package org.touhou.android

import org.json.JSONObject

/**
 * One thcrap-style translation patch from Touhou Patch Center (`https://srv.thpatch.net`),
 * parsed and planned by `RustCore` (`libtouhou_rust.so`).
 */
internal data class ThcrapPatch(
    val id: String,
    val repository: String,
    val title: String,
    val games: Set<String>,
    val dependencies: List<String>,
    val files: List<String>?,
) {
    fun supports(gameId: String): Boolean =
        games.isEmpty() || games.any { it.equals(gameId, ignoreCase = true) }

    fun withFiles(names: List<String>): ThcrapPatch = copy(files = names)

    companion object {
        fun parseFileList(text: String): List<String>? =
            RustCore.thcrapParseFileList(text)?.toList()

        fun parse(repositoryId: String, fallbackId: String, text: String): ThcrapPatch? {
            val raw = RustCore.thcrapParseManifestJson(repositoryId, fallbackId, text) ?: return null
            val obj = JSONObject(raw)
            val gamesArr = obj.optJSONArray("games")
            val games = buildSet {
                if (gamesArr != null) {
                    for (i in 0 until gamesArr.length()) {
                        add(gamesArr.getString(i))
                    }
                }
            }
            val depsArr = obj.optJSONArray("dependencies")
            val deps = buildList {
                if (depsArr != null) {
                    for (i in 0 until depsArr.length()) {
                        add(depsArr.getString(i))
                    }
                }
            }
            val files: List<String>? = if (obj.isNull("files")) {
                null
            } else {
                val arr = obj.optJSONArray("files")
                buildList<String> {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            add(arr.getString(i))
                        }
                    }
                }
            }
            return ThcrapPatch(
                id = obj.getString("id"),
                repository = obj.getString("repository"),
                title = obj.getString("title"),
                games = games,
                dependencies = deps,
                files = files,
            )
        }
    }
}

/** Patch file role and overlay mapping backed by `RustCore` (`libtouhou_rust.so`). */
internal object PatchInstallPlan {

    fun roleOfArchive(name: String): String? =
        RustCore.patchRoleOfArchive(name)

    fun supportedFor(gameId: String): Boolean =
        RustCore.patchSupportedFor(gameId)

    fun overlayRelativePath(gameId: String, patchFilePath: String): String? =
        RustCore.patchOverlayRelativePath(gameId, patchFilePath)

    fun installableFiles(gameId: String, patch: ThcrapPatch): List<String> {
        val files = patch.files ?: return emptyList()
        return RustCore.patchInstallableFiles(gameId, files.toTypedArray()).toList()
    }

    fun installedNameFor(gameId: String, patchFilePath: String, existingNames: List<String>): String? =
        RustCore.patchInstalledNameFor(gameId, patchFilePath, existingNames.toTypedArray())
}
