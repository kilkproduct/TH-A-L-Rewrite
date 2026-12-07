package org.touhou.android

/** On-screen control preferences backed by `RustCore` (`libtouhou_rust.so`). */
internal object TouchPreferences {
    const val FILE = "launcher_preferences"
    const val HANDEDNESS = "touch_handedness"
    const val LEFT = "left"
    const val RIGHT = "right"

    fun isLeftHanded(storedValue: String?): Boolean =
        RustCore.touchIsLeftHanded(storedValue)

    fun valueFor(leftHanded: Boolean): String =
        RustCore.touchValueFor(leftHanded)
}
