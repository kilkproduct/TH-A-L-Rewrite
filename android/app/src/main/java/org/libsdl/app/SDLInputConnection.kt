package org.libsdl.app

import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText

internal open class SDLInputConnection(
    targetView: View,
    fullEditor: Boolean,
) : BaseInputConnection(targetView, fullEditor) {

    protected var mEditText: EditText = EditText(SDL.getContext())
    protected var mCommittedText: String = ""

    override fun getEditable(): Editable = mEditText.editableText

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (SDLActivity.onNativeSoftReturnKey()) {
                return true
            }
        }
        return super.sendKeyEvent(event)
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!super.commitText(text, newCursorPosition)) {
            return false
        }
        updateText()
        return true
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!super.setComposingText(text, newCursorPosition)) {
            return false
        }
        updateText()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (beforeLength > 0 && afterLength == 0) {
            var rem = beforeLength
            while (rem-- > 0) {
                nativeGenerateScancodeForUnichar('\b')
            }
            return true
        }
        if (!super.deleteSurroundingText(beforeLength, afterLength)) {
            return false
        }
        updateText()
        return true
    }

    protected open fun updateText() {
        val content = editable ?: return
        val text = content.toString()
        val compareLength = minOf(text.length, mCommittedText.length)
        var matchLength = 0
        while (matchLength < compareLength) {
            val codePoint = mCommittedText.codePointAt(matchLength)
            if (codePoint != text.codePointAt(matchLength)) {
                break
            }
            matchLength += Character.charCount(codePoint)
        }
        var offset = matchLength
        while (offset < mCommittedText.length) {
            val codePoint = mCommittedText.codePointAt(offset)
            nativeGenerateScancodeForUnichar('\b')
            offset += Character.charCount(codePoint)
        }

        if (matchLength < text.length) {
            val pendingText = text.subSequence(matchLength, text.length).toString()
            if (!SDLActivity.dispatchingKeyEvent()) {
                offset = 0
                while (offset < pendingText.length) {
                    val codePoint = pendingText.codePointAt(offset)
                    if (codePoint == '\n'.code) {
                        if (SDLActivity.onNativeSoftReturnKey()) {
                            return
                        }
                    }
                    if (codePoint in 1..127) {
                        nativeGenerateScancodeForUnichar(codePoint.toChar())
                    }
                    offset += Character.charCount(codePoint)
                }
            }
            nativeCommitText(pendingText, 0)
        }
        mCommittedText = text
    }

    companion object {
        @JvmStatic
        external fun nativeCommitText(text: String, newCursorPosition: Int)

        @JvmStatic
        external fun nativeGenerateScancodeForUnichar(c: Char)
    }
}
