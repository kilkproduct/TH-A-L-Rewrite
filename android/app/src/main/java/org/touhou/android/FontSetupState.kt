package org.touhou.android

/**
 * First-launch font setup screen state machine backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object FontSetupState {

    enum class Screen {
        NOT_NEEDED,
        ASK,
        DONE
    }

    enum class Offer {
        NONE,
        OPTIONAL,
        REQUIRED
    }

    enum class ScanMessage {
        NOT_LOOKED,
        FOUND_ON_DEVICE,
        NOT_FOUND,
        NOT_FOUND_LOOKED_PARTIALLY
    }

    fun screen(fontInstalled: Boolean, permanentlyDismissed: Boolean): Screen =
        Screen.valueOf(RustCore.fontSetupScreen(fontInstalled, permanentlyDismissed))

    fun offer(fontWorks: Boolean, bundledAvailable: Boolean): Offer =
        Offer.valueOf(RustCore.fontSetupOffer(fontWorks, bundledAvailable))

    fun message(searchFinished: Boolean, found: Boolean, searchedSharedStorage: Boolean): ScanMessage =
        ScanMessage.valueOf(RustCore.fontScanMessage(searchFinished, found, searchedSharedStorage))

    fun shouldRequestPermission(permission: String?, granted: Boolean): Boolean =
        permission != null && !granted

    fun installLabel(message: ScanMessage): String =
        RustCore.fontInstallLabel(message.name)
}
