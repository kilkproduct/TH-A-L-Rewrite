package org.touhou.android

/**
 * Launch-readiness and file-slot rules backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object ImportSteps {

    const val STEP_MUSIC = "music"
    const val STEP_FONT = "font"

    fun launchProblem(gameId: String, installed: List<String>): String? =
        RustCore.importStepsLaunchProblem(gameId, installed.toTypedArray())

    fun slotFor(gameId: String, name: String): String? =
        RustCore.importStepsSlotFor(gameId, name)
}
