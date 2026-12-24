#include "psp_libretro_host.h"

#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <string>
#include <unordered_map>
#include <utility>

namespace {
std::string fromJString(JNIEnv* env, jstring value) {
    if (!env || !value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

// Parses the "key=value;key=value" encoding produced by PSPSettings.
// Values may contain spaces (e.g. "Auto max quality", "Up to 1") but
// never ';' or '=', which keeps this split unambiguous.
std::unordered_map<std::string, std::string> parseCoreOptions(const std::string& encoded) {
    std::unordered_map<std::string, std::string> options;
    std::size_t start = 0;
    while (start < encoded.size()) {
        const std::size_t end = encoded.find(';', start);
        const std::string pair = encoded.substr(
            start, end == std::string::npos ? std::string::npos : end - start);
        const std::size_t equals = pair.find('=');
        if (equals != std::string::npos && equals > 0 && equals + 1 < pair.size()) {
            options[pair.substr(0, equals)] = pair.substr(equals + 1);
        }
        if (end == std::string::npos) break;
        start = end + 1;
    }
    return options;
}
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeHasCore(JNIEnv*, jobject) {
    return omnicore::psp::LibretroHost::instance().hasCore() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeRuntimeInfo(JNIEnv* env, jobject) {
    const std::string value = std::string("OmniCore PSP Runtime • PPSSPP libretro v2.0.2 • ") +
        (omnicore::psp::LibretroHost::instance().hasCore() ? "core ready" : "core missing");
    return env->NewStringUTF(value.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeStart(
    JNIEnv* env,
    jobject,
    jobject surface,
    jstring romPath,
    jstring systemDir,
    jstring saveDir,
    jint internalResolution,
    jstring coreOptions) {
    if (!surface) return JNI_FALSE;
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (!window) return JNI_FALSE;

    omnicore::psp::RuntimeConfig config;
    config.romPath = fromJString(env, romPath);
    config.systemDir = fromJString(env, systemDir);
    config.saveDir = fromJString(env, saveDir);
    config.internalResolution = static_cast<unsigned>(std::clamp(internalResolution, 1, 2));
    config.coreOptions = parseCoreOptions(fromJString(env, coreOptions));
    const bool valid = !config.romPath.empty() && !config.systemDir.empty() && !config.saveDir.empty();
    const bool started = valid && omnicore::psp::LibretroHost::instance().start(window, std::move(config));
    ANativeWindow_release(window);
    return started ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeUpdateCoreOptions(
    JNIEnv* env, jobject, jstring coreOptions) {
    omnicore::psp::LibretroHost::instance().updateCoreOptions(
        parseCoreOptions(fromJString(env, coreOptions)));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativePerfStats(
    JNIEnv* env, jobject) {
    const std::string stats = omnicore::psp::LibretroHost::instance().perfStats();
    return env->NewStringUTF(stats.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeStop(JNIEnv*, jobject) {
    omnicore::psp::LibretroHost::instance().stop();
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeSetPaused(JNIEnv*, jobject, jboolean paused) {
    omnicore::psp::LibretroHost::instance().setPaused(paused == JNI_TRUE);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeIsRunning(JNIEnv*, jobject) {
    return omnicore::psp::LibretroHost::instance().running() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeLastMessage(JNIEnv* env, jobject) {
    const std::string message = omnicore::psp::LibretroHost::instance().lastMessage();
    return env->NewStringUTF(message.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeSetButton(
    JNIEnv*, jobject, jint button, jboolean pressed) {
    if (button >= 0) {
        omnicore::psp::LibretroHost::instance().setButton(
            static_cast<unsigned>(button), pressed == JNI_TRUE);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeSetAnalog(
    JNIEnv*, jobject, jfloat x, jfloat y) {
    omnicore::psp::LibretroHost::instance().setAnalog(x, y);
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeSaveState(
    JNIEnv* env, jobject, jstring path) {
    const std::string value = fromJString(env, path);
    return omnicore::psp::LibretroHost::instance().saveState(value) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeLoadState(
    JNIEnv* env, jobject, jstring path) {
    const std::string value = fromJString(env, path);
    return omnicore::psp::LibretroHost::instance().loadState(value) ? JNI_TRUE : JNI_FALSE;
}
