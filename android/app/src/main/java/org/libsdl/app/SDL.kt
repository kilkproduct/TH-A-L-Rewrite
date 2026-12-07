package org.libsdl.app

import android.app.Activity
import android.content.Context

/**
 * SDL library initialization.
 */
object SDL {

    @JvmField
    var mContext: Activity? = null

    @JvmStatic
    fun setupJNI() {
        SDLActivity.nativeSetupJNI()
        SDLAudioManager.nativeSetupJNI()
        SDLControllerManager.nativeSetupJNI()
    }

    @JvmStatic
    fun initialize() {
        setContext(null)
        SDLActivity.initialize()
        SDLAudioManager.initialize()
        SDLControllerManager.initialize()
    }

    @JvmStatic
    fun setContext(context: Activity?) {
        SDLAudioManager.setContext(context)
        mContext = context
    }

    @JvmStatic
    fun getContext(): Activity? = mContext

    @JvmStatic
    @Throws(UnsatisfiedLinkError::class, SecurityException::class, NullPointerException::class)
    fun loadLibrary(libraryName: String?) {
        loadLibrary(libraryName, mContext)
    }

    @JvmStatic
    @Throws(UnsatisfiedLinkError::class, SecurityException::class, NullPointerException::class)
    fun loadLibrary(libraryName: String?, context: Context?) {
        if (libraryName == null) {
            throw NullPointerException("No library name provided.")
        }
        try {
            val loader = context!!.classLoader
            val relinkClass = loader.loadClass("com.getkeepsafe.relinker.ReLinker")
            val relinkListenerClass = loader.loadClass("com.getkeepsafe.relinker.ReLinker\$LoadListener")
            val contextClass = loader.loadClass("android.content.Context")
            val stringClass = loader.loadClass("java.lang.String")

            val forceMethod = relinkClass.getDeclaredMethod("force")
            val relinkInstance = forceMethod.invoke(null)!!
            val relinkInstanceClass = relinkInstance.javaClass

            val loadMethod = relinkInstanceClass.getDeclaredMethod(
                "loadLibrary",
                contextClass,
                stringClass,
                stringClass,
                relinkListenerClass,
            )
            loadMethod.invoke(relinkInstance, context, libraryName, null, null)
        } catch (_: Throwable) {
            System.loadLibrary(libraryName)
        }
    }
}
