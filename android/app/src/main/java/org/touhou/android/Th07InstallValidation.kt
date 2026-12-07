package org.touhou.android

import java.io.File

/** Pre-install checks for a TH07 data folder backed by `RustCore` (`libtouhou_rust.so`). */
internal object Th07InstallValidation {

    sealed class Outcome {
        object Ready : Outcome()
        data class Rejected(val reason: String) : Outcome()
    }

    fun inspect(root: File): Outcome {
        val reason = RustCore.inspectInstalledDir("th07", root.absolutePath)
        return if (reason == null) Outcome.Ready else Outcome.Rejected(reason)
    }
}
