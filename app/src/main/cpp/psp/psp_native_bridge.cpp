#include "psp_libretro_host.h"

#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <string>
#include <unordered_map>
#include <vector>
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

extern "C" JNIEXPORT jlong JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeStart(
    JNIEnv* env,
    jobject,
    jobject surface,
    jstring romPath,
    jstring systemDir,
    jstring saveDir,
    jint internalResolution,
    jstring coreOptions,
    jlong surfaceGeneration) {
    if (!surface) return 0;
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (!window) return 0;

    omnicore::psp::RuntimeConfig config;
    config.romPath = fromJString(env, romPath);
    config.systemDir = fromJString(env, systemDir);
    config.saveDir = fromJString(env, saveDir);
    config.internalResolution = static_cast<unsigned>(std::clamp(internalResolution, 1, 2));
    config.coreOptions = parseCoreOptions(fromJString(env, coreOptions));
    const bool valid = !config.romPath.empty() && !config.systemDir.empty() && !config.saveDir.empty();
    const std::uint64_t generation = valid
        ? omnicore::psp::LibretroHost::instance().start(
            window, std::move(config), static_cast<std::uint64_t>(surfaceGeneration))
        : 0;
    ANativeWindow_release(window);
    return static_cast<jlong>(generation);
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeUpdateCoreOptions(
    JNIEnv* env, jobject, jlong generation, jstring coreOptions) {
    omnicore::psp::LibretroHost::instance().updateCoreOptions(
        parseCoreOptions(fromJString(env, coreOptions)),
        static_cast<std::uint64_t>(generation));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeAttachSurface(
    JNIEnv* env, jobject, jobject surface, jlong generation, jlong surfaceGeneration) {
    if (!surface) return JNI_FALSE;
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (!window) return JNI_FALSE;
    const bool queued = omnicore::psp::LibretroHost::instance().attachSurface(
        window,
        static_cast<std::uint64_t>(generation),
        static_cast<std::uint64_t>(surfaceGeneration));
    ANativeWindow_release(window);
    return queued ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeAttachStatus(
    JNIEnv* env, jobject, jlong generation) {
    const std::string status = omnicore::psp::LibretroHost::instance().attachStatus(
        static_cast<std::uint64_t>(generation));
    return env->NewStringUTF(status.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeDetachSurface(
    JNIEnv*, jobject, jlong generation, jlong surfaceGeneration) {
    omnicore::psp::LibretroHost::instance().detachSurface(
        static_cast<std::uint64_t>(generation),
        static_cast<std::uint64_t>(surfaceGeneration));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativePerfStats(
    JNIEnv* env, jobject) {
    const std::string stats = omnicore::psp::LibretroHost::instance().perfStats();
    return env->NewStringUTF(stats.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeStop(
    JNIEnv*, jobject, jlong generation) {
    omnicore::psp::LibretroHost::instance().stop(
        static_cast<std::uint64_t>(generation));
}

extern "C" JNIEXPORT void JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeSetPaused(
    JNIEnv*, jobject, jlong generation, jboolean paused) {
    omnicore::psp::LibretroHost::instance().setPaused(
        paused == JNI_TRUE, static_cast<std::uint64_t>(generation));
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
    JNIEnv* env, jobject, jlong generation, jstring path) {
    const std::string value = fromJString(env, path);
    return omnicore::psp::LibretroHost::instance().saveState(
        value, static_cast<std::uint64_t>(generation)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeLoadState(
    JNIEnv* env, jobject, jlong generation, jstring path) {
    const std::string value = fromJString(env, path);
    return omnicore::psp::LibretroHost::instance().loadState(
        value, static_cast<std::uint64_t>(generation)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_omnicore_emulator_core_psp_PSPNativeBridge_nativeApplyCheats(
    JNIEnv* env, jobject, jlong generation, jstring encoded) {
    // One cheat per line: "<0|1>\t_L 0xADDR 0xVALUE _L ...". Bounded so
    // a malformed payload can never balloon native memory.
    const std::string payload = fromJString(env, encoded);
    if (payload.size() > 4u * 1024u * 1024u) return JNI_FALSE;
    std::vector<std::pair<bool, std::string>> cheats;
    std::size_t start = 0;
    while (start <= payload.size() && cheats.size() < 512) {
        const std::size_t end = payload.find('\n', start);
        const std::string line = payload.substr(
            start, end == std::string::npos ? std::string::npos : end - start);
        if (line.size() > 2 && line[1] == '\t' && (line[0] == '0' || line[0] == '1')) {
            cheats.emplace_back(line[0] == '1', line.substr(2));
        }
        if (end == std::string::npos) break;
        start = end + 1;
    }
    return omnicore::psp::LibretroHost::instance().applyCheats(
        cheats, static_cast<std::uint64_t>(generation)) ? JNI_TRUE : JNI_FALSE;
}
