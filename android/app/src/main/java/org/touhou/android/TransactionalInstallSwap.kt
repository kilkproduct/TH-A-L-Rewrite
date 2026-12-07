package org.touhou.android

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Transactional directory swap backed by `RustCore` (`libtouhou_rust.so`), with
 * injectable [moveFile] hook support for JVM rollback tests.
 */
internal object TransactionalInstallSwap {
    fun recover(target: File, backup: File, moveFile: ((File, File) -> Unit)? = null) {
        if (moveFile == null) {
            val err = RustCore.transactionalRecover(target.absolutePath, backup.absolutePath)
            if (err != null) throw IOException(err)
            return
        }
        if (!target.exists() && backup.exists()) moveFile(backup, target)
        else if (target.exists() && backup.exists()) deleteRecursively(backup)
    }

    fun install(
        staging: File,
        target: File,
        backup: File,
        validate: (File) -> Unit = {},
        moveFile: ((File, File) -> Unit)? = null
    ) {
        validate(staging)
        if (moveFile == null) {
            val err = RustCore.transactionalInstall(
                staging.absolutePath,
                target.absolutePath,
                backup.absolutePath,
            )
            if (err != null) throw IOException(err)
            return
        }
        if (backup.exists()) deleteRecursively(backup)
        val hadTarget = target.exists()
        if (hadTarget) moveFile(target, backup)
        try {
            moveFile(staging, target)
        } catch (failure: Exception) {
            if (hadTarget && backup.exists()) moveFile(backup, target)
            throw failure
        }
        if (backup.exists()) deleteRecursively(backup)
    }

    @Suppress("unused")
    private fun move(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath())
        }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteRecursively)
        if (file.exists() && !file.delete()) throw IOException("Cannot remove temporary import data")
    }
}
