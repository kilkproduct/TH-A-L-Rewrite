package org.libsdl.app

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/* This is a fake invisible editor view that receives the input and defines the
 * pan&scan region
 */
class SDLDummyEdit(context: Context) : View(context), View.OnKeyListener {
    @JvmField
    var ic: InputConnection? = null

    @JvmField
    var input_type: Int = 0

    init {
        isFocusableInTouchMode = true
        isFocusable = true
        setOnKeyListener(this)
    }

    fun setInputType(inputType: Int) {
        this.input_type = inputType
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onKey(v: View, keyCode: Int, event: KeyEvent): Boolean =
        SDLActivity.handleKeyEvent(v, keyCode, event, ic)

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK) {
            val edit = SDLActivity.mTextEdit
            if (edit != null && edit.visibility == View.VISIBLE) {
                SDLActivity.onNativeKeyboardFocusLost()
            }
        }
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        val conn = SDLInputConnection(this, true)
        ic = conn
        outAttrs.inputType = input_type
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return conn
    }
}
