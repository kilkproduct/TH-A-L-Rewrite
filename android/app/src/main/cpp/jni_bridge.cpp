#include "th06_android_crash.hpp"
#include "th06_android_storage_extra.hpp"
#include "android_move_vector.hpp"
#include <jni.h>
#include <string>

// Points the TH06 engine's storage adapter at the imported data root and the
// private save root. Declared in org.touhou.android.Th06Native.
extern "C" void th06_android_storage_set_paths(const char* dataRoot, const char* saveRoot);
extern "C" const char* th06_android_storage_failure(void);

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_setStoragePaths(JNIEnv* env, jobject, jstring dataRoot, jstring saveRoot) {
    std::string data;
    std::string save;
    if (dataRoot != nullptr) {
        const char* utf = env->GetStringUTFChars(dataRoot, nullptr);
        if (utf != nullptr) {
            data = utf;
            env->ReleaseStringUTFChars(dataRoot, utf);
        }
    }
    if (saveRoot != nullptr) {
        const char* utf = env->GetStringUTFChars(saveRoot, nullptr);
        if (utf != nullptr) {
            save = utf;
            env->ReleaseStringUTFChars(saveRoot, utf);
        }
    }
    th06_android_storage_set_paths(data.c_str(), save.c_str());
    // A crash is only explainable if the handler was installed before the engine
    // started, so this is the first thing the launch does with the save root.
    th06_android_crash_install(save.c_str());
}

// Marks the start of a session, so a native crash is attributed to this launch
// rather than to a later one. Declared in org.touhou.android.Th06Native.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_beginSession(JNIEnv*, jobject) {
    th06_android_crash_begin_session(nullptr);
}

// Marks the session as ended, so the absence of a crash note is not read as one.
// Declared in org.touhou.android.Th06Native.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_endSession(JNIEnv*, jobject) {
    th06_android_crash_end_session();
}

// Records that the player has touched the screen. Declared in
// org.touhou.android.Th06Native and called by the on-screen board on the first
// finger down. The engine's title screen skips its twelve-second attract demo once
// this is set; without it a player reading the menu looked idle and the demo took
// the screen away from them.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_noteTouch(JNIEnv*, jobject) {
    android_move_vector_note_touch();
}

// The direction the on-screen stick is asking the player to walk in.
//
// Two floats: x to the right, y down, length the fraction of the game's own top speed.
// The engine's button model can only say eight directions, so this is how a phone gets
// "a little to the left". An empty array stops the player, which is also what a
// released stick sends.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th06Native_setTouchVector(JNIEnv* env, jobject, jfloat x, jfloat y) {
    (void)env;
    android_move_vector_set(x, y);
}

// True while TH06's in-game pause or retry menu is active, so TouchBoardView can
// switch from continuous analog dodging to crisp vertical option scrolling.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th06Native_isInPauseMenu(JNIEnv*, jobject) {
    return th06_android_in_pause_menu() != 0 ? JNI_TRUE : JNI_FALSE;
}

// The engine's own fatal message for this launch, or an empty string.
// Declared in org.touhou.android.Th06Native. Covers the failures that are not a
// missing file -- no usable GL context, a corrupt config, the font failing to
// open -- which otherwise close the activity with nothing on screen.
extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th06Native_lastFatalMessage(JNIEnv* env, jobject) {
    const char* message = th06_android_fatal_message();
    return env->NewStringUTF(message != nullptr ? message : "");
}

// The first required game file that failed to open, or an empty string.
// Declared in org.touhou.android.Th06Native. The launcher shows this instead of
// letting a failed startup look like the app closing itself.
extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th06Native_lastLaunchFailure(JNIEnv* env, jobject) {
    const char* failure = th06_android_storage_failure();
    return env->NewStringUTF(failure != nullptr ? failure : "");
}
