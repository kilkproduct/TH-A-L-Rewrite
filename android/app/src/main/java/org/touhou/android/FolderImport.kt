package org.touhou.android

import org.json.JSONArray
import org.json.JSONObject

/**
 * Folder-import planning and validation rules backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object FolderImport {

    /** One file the importer will copy, and where it goes. */
    data class Plan(
        val role: String,
        val sourceName: String,
        val targetName: String,
        val required: Boolean = true,
        val directory: String = "."
    )

    /** One file the folder offers, and which of its folders it came from. */
    data class Candidate(val name: String, val directory: String = ".")

    /** Outcome of inspecting a folder: what to copy, or why it cannot be used. */
    sealed class Result {
        data class Ready(val plan: List<Plan>) : Result()
        data class Rejection(val reason: String) : Result()
    }

    fun plan(gameId: String, names: List<String>): Result =
        planForFolder(gameId, names.map { name -> Candidate(name, ".") })

    fun planForFolder(gameId: String, candidates: List<Candidate>): Result {
        val req = JSONArray()
        for (c in candidates) {
            req.put(
                JSONObject()
                    .put("name", c.name)
                    .put("directory", c.directory)
            )
        }
        val resp = JSONObject(RustCore.planFolderJson(gameId, req.toString()))
        if (!resp.optBoolean("ok", false)) {
            return Result.Rejection(resp.optString("reason", "Folder cannot be imported."))
        }
        val arr = resp.optJSONArray("plan") ?: JSONArray()
        val steps = ArrayList<Plan>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            steps += Plan(
                role = item.optString("role", ""),
                sourceName = item.optString("sourceName", ""),
                targetName = item.optString("targetName", ""),
                required = item.optBoolean("required", true),
                directory = item.optString("directory", "."),
            )
        }
        return Result.Ready(steps)
    }

    fun unreadableReason(plan: List<Plan>, unreadable: Set<String>): String? {
        val req = JSONArray()
        for (step in plan) {
            req.put(
                JSONObject()
                    .put("role", step.role)
                    .put("sourceName", step.sourceName)
                    .put("targetName", step.targetName)
                    .put("required", step.required)
                    .put("directory", step.directory)
            )
        }
        return RustCore.unreadableReason(req.toString(), unreadable.toTypedArray())
    }
}
