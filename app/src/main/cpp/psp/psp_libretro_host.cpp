#include "psp_libretro_host.h"

#include <android/log.h>
#include <android/native_window_jni.h>
#include <EGL/eglext.h>

#include <algorithm>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <dlfcn.h>
#include <chrono>
#include <thread>
#include <vector>
#include <unistd.h>
#include <utility>

namespace omnicore::psp {
namespace {

constexpr char kCoreSoname[] = "libppsspp_libretro_android.so";
constexpr unsigned kGetVariableCommand = RETRO_ENVIRONMENT_GET_VARIABLE;
constexpr unsigned kSetVariablesCommand = RETRO_ENVIRONMENT_SET_VARIABLES;
constexpr unsigned kGetVariableUpdateCommand = RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE;
constexpr unsigned kSetPixelFormatCommand = RETRO_ENVIRONMENT_SET_PIXEL_FORMAT;
constexpr unsigned kGetPreferredHwRenderCommand = 56;
constexpr unsigned kGetSystemDirectoryCommand = RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY;
constexpr unsigned kGetSaveDirectoryCommand = RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY;
constexpr unsigned kGetContentDirectoryCommand = RETRO_ENVIRONMENT_GET_CONTENT_DIRECTORY;
constexpr unsigned kGetLogInterfaceCommand = RETRO_ENVIRONMENT_GET_LOG_INTERFACE;
constexpr unsigned kGetCanDupeCommand = RETRO_ENVIRONMENT_GET_CAN_DUPE;
constexpr unsigned kSetInputDescriptorsCommand = RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS;
constexpr unsigned kSetMessageCommand = RETRO_ENVIRONMENT_SET_MESSAGE;
constexpr unsigned kGetCoreOptionsVersionCommand = RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION;
constexpr unsigned kSetCoreOptionsCommand = RETRO_ENVIRONMENT_SET_CORE_OPTIONS;
constexpr unsigned kSetCoreOptionsIntlCommand = RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL;
constexpr unsigned kSetCoreOptionsDisplayCommand = RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY;
constexpr unsigned kGetLanguageCommand = RETRO_ENVIRONMENT_GET_LANGUAGE;
constexpr unsigned kSetSystemAvInfoCommand = RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO;
constexpr unsigned kSetGeometryCommand = RETRO_ENVIRONMENT_SET_GEOMETRY;
constexpr unsigned kGetMessageInterfaceVersionCommand = 59;
constexpr unsigned kGetInputMaxUsersCommand = RETRO_ENVIRONMENT_GET_INPUT_MAX_USERS;
constexpr unsigned kSetControllerInfoCommand = RETRO_ENVIRONMENT_SET_CONTROLLER_INFO;
constexpr unsigned kGetInputBitmasksCommand = RETRO_ENVIRONMENT_GET_INPUT_BITMASKS;
constexpr unsigned kSetPerformanceLevelCommand = RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL;
constexpr unsigned kSetAudioBufferStatusCommand = 62;
constexpr unsigned kSetMinimumAudioLatencyCommand = 63;
constexpr unsigned kGetAudioVideoEnableCommand = abi::RETRO_ENVIRONMENT_GET_AUDIO_VIDEO_ENABLE;
constexpr unsigned kGetFastForwardingCommand = abi::RETRO_ENVIRONMENT_GET_FASTFORWARDING;
constexpr unsigned kGetTargetRefreshRateCommand = abi::RETRO_ENVIRONMENT_GET_TARGET_REFRESH_RATE;
constexpr unsigned kSetCoreOptionsV2Command = 67;
constexpr unsigned kSetCoreOptionsV2IntlCommand = 68;
constexpr unsigned kSetCoreOptionsUpdateDisplayCommand = 69;

std::string trim(std::string value) {
    const auto first = value.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return {};
    const auto last = value.find_last_not_of(" \t\r\n");
    return value.substr(first, last - first + 1);
}

bool requiredSymbol(void* handle, const char* name) {
    return handle != nullptr && dlsym(handle, name) != nullptr;
}

int androidPriority(enum retro_log_level level) {
    switch (level) {
        case RETRO_LOG_DEBUG: return ANDROID_LOG_DEBUG;
        case RETRO_LOG_INFO: return ANDROID_LOG_INFO;
        case RETRO_LOG_WARN: return ANDROID_LOG_WARN;
        case RETRO_LOG_ERROR: return ANDROID_LOG_ERROR;
        default: return ANDROID_LOG_INFO;
    }
}

GLuint compilePresenterShader(GLenum type, const char* source, std::string& error) {
    const GLuint shader = glCreateShader(type);
    if (shader == 0) {
        error = "glCreateShader retornou zero";
        return 0;
    }
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint compiled = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (compiled != GL_TRUE) {
        char log[1024]{};
        GLsizei length = 0;
        glGetShaderInfoLog(shader, static_cast<GLsizei>(sizeof(log)), &length, log);
        error = length > 0 ? std::string(log, static_cast<std::size_t>(length))
                           : "erro de compilação sem log";
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

}  // namespace

void logLifecycle(const char* event, std::uint64_t generation, bool ok) {
    __android_log_print(ANDROID_LOG_INFO, "OmniCore-PSP",
                        "lifecycle %s gen=%llu ok=%d", event,
                        static_cast<unsigned long long>(generation), ok ? 1 : 0);
}

LibretroHost* LibretroHost::active_ = nullptr;

LibretroHost& LibretroHost::instance() {
    static LibretroHost host;
    return host;
}

LibretroHost::~LibretroHost() {
    stop();
}

bool LibretroHost::hasCore() {
    void* handle = dlopen(kCoreSoname, RTLD_NOW | RTLD_LOCAL);
    if (!handle) return false;
    const bool valid =
        requiredSymbol(handle, "retro_api_version") &&
        requiredSymbol(handle, "retro_set_environment") &&
        requiredSymbol(handle, "retro_init") &&
        requiredSymbol(handle, "retro_load_game") &&
        requiredSymbol(handle, "retro_run");
    dlclose(handle);
    return valid;
}

bool LibretroHost::isCurrentSession(std::uint64_t generation) const {
    return generation == 0 ||
        generation == sessionGeneration_.load(std::memory_order_acquire);
}

std::uint64_t LibretroHost::start(ANativeWindow* window, RuntimeConfig config,
                                  std::uint64_t initialSurfaceGeneration) {
    // One lifecycle transition at a time, across Activities: the old
    // code let a previous Activity's async stop() join thread_ while a
    // new Activity's start() assigned it, which is undefined behaviour
    // and left re-entered games on a black screen until the app died.
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMutex_);
    stopLocked();
    setMessage("");
    if (!window || config.romPath.empty() || config.systemDir.empty() || config.saveDir.empty()) {
        setMessage("PSP: argumentos de inicialização inválidos.");
        return 0;
    }

    const std::uint64_t generation =
        sessionGeneration_.fetch_add(1, std::memory_order_acq_rel) + 1;
    ANativeWindow_acquire(window);
    window_ = window;
    config_ = std::move(config);
    stopRequested_.store(false, std::memory_order_release);
    paused_.store(false, std::memory_order_release);
    running_.store(false, std::memory_order_release);
    gameLoaded_.store(false, std::memory_order_release);
    surfaceAttached_.store(false, std::memory_order_release);
    firstSwapConfirmed_ = false;
    buttons_.store(0, std::memory_order_release);
    analogX_.store(0, std::memory_order_release);
    analogY_.store(0, std::memory_order_release);
    audioRead_.store(0, std::memory_order_release);
    audioWrite_.store(0, std::memory_order_release);
    targetFps_.store(59.94, std::memory_order_release);
    hwRender_ = {};
    hwContextInitialized_ = false;
    {
        std::lock_guard<std::mutex> lock(surfaceMutex_);
        if (pendingWindow_) ANativeWindow_release(pendingWindow_);
        pendingWindow_ = nullptr;
        pendingSurfaceGeneration_ = 0;
        detachPending_ = false;
        pendingDetachSurfaceGeneration_ = 0;
        initialSurfaceGeneration_ = initialSurfaceGeneration;
        lastSurfaceGeneration_ = initialSurfaceGeneration;
        attachState_ = AttachState::Pending;
        attachResultSurfaceGeneration_ = initialSurfaceGeneration;
        lastAttachEglError_ = EGL_SUCCESS;
        lastAttachError_.clear();
    }
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        pendingState_.reset();
        pendingCheats_.reset();
    }
    {
        std::lock_guard<std::mutex> lock(optionMutex_);
        options_.clear();
        optionsUpdated_.store(false, std::memory_order_release);
    }
    resetPerfWindow();
    {
        std::lock_guard<std::mutex> lock(startupMutex_);
        startupComplete_ = false;
        startupSuccess_ = false;
    }

    setMessage("Carregando PPSSPP...");
    thread_ = std::thread(&LibretroHost::run, this);

    bool completed = false;
    bool success = false;
    {
        std::unique_lock<std::mutex> lock(startupMutex_);
        completed = startupCondition_.wait_for(
            lock, std::chrono::seconds(25), [this] { return startupComplete_; });
        success = completed && startupSuccess_;
    }
    if (!success) {
        if (!completed) {
            setMessage("PSP: tempo esgotado ao inicializar o PPSSPP.");
        } else {
            const std::string current = lastMessage();
            if (current.empty() || current == "Carregando PPSSPP...") {
                setMessage("PSP: falha ao inicializar o PPSSPP.");
            }
        }
        stopRequested_.store(true, std::memory_order_release);
        startupCondition_.notify_all();
        stopLocked();
        return 0;
    }
    return generation;
}

void LibretroHost::stop(std::uint64_t generation) {
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMutex_);
    if (!isCurrentSession(generation)) return;  // stale Activity: not ours to kill
    stopLocked();
    setMessage("");
}

void LibretroHost::stopLocked() {
    stopRequested_.store(true, std::memory_order_release);
    startupCondition_.notify_all();
    stateCondition_.notify_all();
    if (thread_.joinable() && thread_.get_id() != std::this_thread::get_id()) {
        thread_.join();
    }
    running_.store(false, std::memory_order_release);
    gameLoaded_.store(false, std::memory_order_release);
    surfaceAttached_.store(false, std::memory_order_release);
    firstSwapConfirmed_ = false;
    {
        std::lock_guard<std::mutex> lock(surfaceMutex_);
        if (pendingWindow_) ANativeWindow_release(pendingWindow_);
        pendingWindow_ = nullptr;
        pendingSurfaceGeneration_ = 0;
        detachPending_ = false;
        pendingDetachSurfaceGeneration_ = 0;
        initialSurfaceGeneration_ = 0;
        lastSurfaceGeneration_ = 0;
        attachState_ = AttachState::Idle;
        attachResultSurfaceGeneration_ = 0;
        lastAttachEglError_ = EGL_SUCCESS;
        lastAttachError_.clear();
    }
}

bool LibretroHost::attachSurface(ANativeWindow* window, std::uint64_t generation,
                                 std::uint64_t surfaceGeneration) {
    if (!window || !isCurrentSession(generation) ||
        stopRequested_.load(std::memory_order_acquire)) {
        return false;
    }
    ANativeWindow_acquire(window);
    std::lock_guard<std::mutex> lock(surfaceMutex_);
    if (surfaceGeneration != 0 && surfaceGeneration < lastSurfaceGeneration_) {
        ANativeWindow_release(window);
        return false;
    }
    if (pendingWindow_) ANativeWindow_release(pendingWindow_);
    pendingWindow_ = window;
    pendingSurfaceGeneration_ = surfaceGeneration;
    detachPending_ = false;
    pendingDetachSurfaceGeneration_ = 0;
    if (surfaceGeneration >= lastSurfaceGeneration_) {
        lastSurfaceGeneration_ = surfaceGeneration;
    }
    attachState_ = AttachState::Pending;
    attachResultSurfaceGeneration_ = surfaceGeneration;
    lastAttachEglError_ = EGL_SUCCESS;
    lastAttachError_.clear();
    return true;
}

void LibretroHost::detachSurface(std::uint64_t generation,
                                 std::uint64_t surfaceGeneration) {
    if (!isCurrentSession(generation)) return;
    std::lock_guard<std::mutex> lock(surfaceMutex_);
    if (surfaceGeneration != 0 && surfaceGeneration < lastSurfaceGeneration_) {
        return;
    }
    if (surfaceGeneration == 0 && pendingWindow_ != nullptr) {
        return;
    }
    if (pendingWindow_) ANativeWindow_release(pendingWindow_);
    pendingWindow_ = nullptr;
    pendingSurfaceGeneration_ = 0;
    detachPending_ = true;
    pendingDetachSurfaceGeneration_ = surfaceGeneration;
    if (surfaceGeneration >= lastSurfaceGeneration_) {
        lastSurfaceGeneration_ = surfaceGeneration;
        attachResultSurfaceGeneration_ = surfaceGeneration;
    }
}

std::string LibretroHost::attachStatus(std::uint64_t generation) const {
    if (!isCurrentSession(generation)) {
        return "0|0|0|";
    }
    std::lock_guard<std::mutex> lock(surfaceMutex_);
    char errHex[16]{};
    std::snprintf(errHex, sizeof(errHex), "%x", static_cast<unsigned>(lastAttachEglError_));
    return std::to_string(static_cast<int>(attachState_)) + "|" +
        std::to_string(static_cast<unsigned long long>(attachResultSurfaceGeneration_)) + "|" +
        errHex + "|" + lastAttachError_;
}

// Runs only on the emulation thread, between frames. The EGL context is
// never destroyed here: detaching swaps the window surface for a 1x1
// pbuffer, so the core's GL objects (and the game itself) survive the
// cheat.db file picker, minimizing, or any screen over the game. No
// context_reset, no shader recompile, no game reload.
void LibretroHost::processSurfaceRequests() {
    ANativeWindow* attachWindow = nullptr;
    std::uint64_t requestSurfaceGen = 0;
    std::uint64_t requestDetachGen = 0;
    bool detach = false;
    {
        std::lock_guard<std::mutex> lock(surfaceMutex_);
        attachWindow = pendingWindow_;
        requestSurfaceGen = pendingSurfaceGeneration_;
        pendingWindow_ = nullptr;
        pendingSurfaceGeneration_ = 0;
        detach = detachPending_;
        requestDetachGen = pendingDetachSurfaceGeneration_;
        detachPending_ = false;
        pendingDetachSurfaceGeneration_ = 0;
    }
    if (!attachWindow && !detach) return;
    auto isStaleAttach = [this, requestSurfaceGen]() {
        std::lock_guard<std::mutex> lock(surfaceMutex_);
        return pendingWindow_ != nullptr || detachPending_ ||
            requestSurfaceGen < lastSurfaceGeneration_;
    };
    if (display_ == EGL_NO_DISPLAY || eglContext_ == EGL_NO_CONTEXT) {
        bool shouldPause = !attachWindow;
        if (attachWindow) {
            ANativeWindow_release(attachWindow);
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                requestSurfaceGen >= lastSurfaceGeneration_) {
                attachState_ = AttachState::Failed;
                attachResultSurfaceGeneration_ = requestSurfaceGen;
                lastAttachEglError_ = EGL_NOT_INITIALIZED;
                lastAttachError_ = "Contexto EGL indisponível.";
                shouldPause = true;
            }
        }
        if (shouldPause) paused_.store(true, std::memory_order_release);
        return;
    }

    if (detach && !attachWindow) {
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ != nullptr ||
                (requestDetachGen != 0 && requestDetachGen < lastSurfaceGeneration_)) {
                return;
            }
        }
        if (!surfaceAttached_.load(std::memory_order_acquire) &&
            eglSurface_ == EGL_NO_SURFACE) {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                (requestDetachGen == 0 || requestDetachGen >= lastSurfaceGeneration_)) {
                attachState_ = AttachState::Detached;
                if (requestDetachGen != 0) attachResultSurfaceGeneration_ = requestDetachGen;
            }
            return;
        }
        if (pbufferSurface_ == EGL_NO_SURFACE && eglConfig_ != nullptr) {
            const EGLint pbufferAttributes[] = {
                EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE
            };
            pbufferSurface_ = eglCreatePbufferSurface(
                display_, eglConfig_, pbufferAttributes);
        }
        if (pbufferSurface_ != EGL_NO_SURFACE) {
            eglMakeCurrent(display_, pbufferSurface_, pbufferSurface_, eglContext_);
        } else {
            eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
        if (eglSurface_ != EGL_NO_SURFACE) {
            eglDestroySurface(display_, eglSurface_);
            eglSurface_ = EGL_NO_SURFACE;
        }
        // Alpha 8: keep the pbuffer (it is the current surface) and
        // eglConfig_ alive while detached. Destroying the current
        // pbuffer and nulling the config made every reattach fail
        // with EGL_BAD_CONFIG: black screen with the game alive
        // underneath. The pbuffer dies after a successful attach or
        // in destroyEgl(); the config belongs to the session.
        surfaceAttached_.store(false, std::memory_order_release);
        firstSwapConfirmed_ = false;
        if (window_) {
            ANativeWindow_release(window_);
            window_ = nullptr;
        }
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                (requestDetachGen == 0 || requestDetachGen >= lastSurfaceGeneration_)) {
                attachState_ = AttachState::Detached;
                if (requestDetachGen != 0) attachResultSurfaceGeneration_ = requestDetachGen;
                lastAttachEglError_ = EGL_SUCCESS;
                lastAttachError_.clear();
            }
        }
        logLifecycle("detach", sessionGeneration_.load(std::memory_order_acquire), true);
        return;
    }

    // Attach (possibly replacing a previous window surface).
    if (isStaleAttach()) {
        ANativeWindow_release(attachWindow);
        return;
    }
    if (attachWindow == window_ &&
        surfaceAttached_.load(std::memory_order_acquire) &&
        eglSurface_ != EGL_NO_SURFACE) {
        if (!firstSwapConfirmed_) {
            presentFrame();
            if (eglSwapBuffers(display_, eglSurface_) != EGL_TRUE) {
                const EGLint swapErr = eglGetError();
                if (isStaleAttach()) {
                    ANativeWindow_release(attachWindow);
                    return;
                }
                if (pbufferSurface_ == EGL_NO_SURFACE && eglConfig_ != nullptr) {
                    const EGLint pbufferAttributes[] = {
                        EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE
                    };
                    pbufferSurface_ = eglCreatePbufferSurface(
                        display_, eglConfig_, pbufferAttributes);
                }
                if (pbufferSurface_ != EGL_NO_SURFACE) {
                    eglMakeCurrent(display_, pbufferSurface_, pbufferSurface_, eglContext_);
                } else {
                    eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
                }
                eglDestroySurface(display_, eglSurface_);
                eglSurface_ = EGL_NO_SURFACE;
                if (window_) {
                    ANativeWindow_release(window_);
                    window_ = nullptr;
                }
                surfaceAttached_.store(false, std::memory_order_release);
                firstSwapConfirmed_ = false;
                ANativeWindow_release(attachWindow);
                bool isCurrent = false;
                {
                    std::lock_guard<std::mutex> lock(surfaceMutex_);
                    if (pendingWindow_ == nullptr && !detachPending_ &&
                        requestSurfaceGen >= lastSurfaceGeneration_) {
                        isCurrent = true;
                        attachState_ = AttachState::Failed;
                        attachResultSurfaceGeneration_ = requestSurfaceGen;
                        lastAttachEglError_ = swapErr;
                        lastAttachError_ = "Falha ao apresentar primeiro frame (eglSwapBuffers).";
                    }
                }
                if (isCurrent) paused_.store(true, std::memory_order_release);
                __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
                    "lifecycle attach same-window swapBuffers failed gen=%llu sgen=%llu err=0x%x",
                    static_cast<unsigned long long>(sessionGeneration_.load(std::memory_order_acquire)),
                    static_cast<unsigned long long>(requestSurfaceGen),
                    static_cast<unsigned>(swapErr));
                logLifecycle("attach", sessionGeneration_.load(std::memory_order_acquire), false);
                return;
            }
            firstSwapConfirmed_ = true;
        }
        ANativeWindow_release(attachWindow);
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                requestSurfaceGen >= lastSurfaceGeneration_) {
                attachState_ = AttachState::Attached;
                attachResultSurfaceGeneration_ = requestSurfaceGen;
                lastAttachEglError_ = EGL_SUCCESS;
                lastAttachError_.clear();
            }
        }
        return;
    }
    if (eglConfig_ == nullptr) {
        // Defensive: a config must exist for the whole session; if a
        // previous teardown path lost it, choose one again instead of
        // failing every attach forever.
        const EGLint configAttributes[] = {
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 0,
            EGL_NONE
        };
        EGLConfig config = nullptr;
        EGLint count = 0;
        if (eglChooseConfig(display_, configAttributes, &config, 1, &count) == EGL_TRUE &&
            count >= 1) {
            eglConfig_ = config;
        } else {
            const EGLint windowOnlyAttributes[] = {
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
                EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 0,
                EGL_NONE
            };
            if (eglChooseConfig(display_, windowOnlyAttributes, &config, 1, &count) == EGL_TRUE &&
                count >= 1) {
                eglConfig_ = config;
            }
        }
    }
    if (eglConfig_ == nullptr) {
        const EGLint err = eglGetError();
        ANativeWindow_release(attachWindow);
        bool isCurrent = false;
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                requestSurfaceGen >= lastSurfaceGeneration_) {
                isCurrent = true;
                attachState_ = AttachState::Failed;
                attachResultSurfaceGeneration_ = requestSurfaceGen;
                lastAttachEglError_ = err;
                lastAttachError_ = "Falha ao escolher configuração EGL ES2.";
            }
        }
        if (isCurrent) paused_.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
            "lifecycle attach config failed gen=%llu sgen=%llu err=0x%x",
            static_cast<unsigned long long>(sessionGeneration_.load(std::memory_order_acquire)),
            static_cast<unsigned long long>(requestSurfaceGen),
            static_cast<unsigned>(err));
        logLifecycle("attach", sessionGeneration_.load(std::memory_order_acquire), false);
        return;
    }
    EGLint nativeFormat = 0;
    if (eglGetConfigAttrib(display_, eglConfig_, EGL_NATIVE_VISUAL_ID, &nativeFormat) == EGL_TRUE &&
        nativeFormat != 0) {
        ANativeWindow_setBuffersGeometry(attachWindow, 0, 0, nativeFormat);
    } else if (nativeFormat == 0) {
        const EGLint attrErr = eglGetError();
        if (attrErr != EGL_SUCCESS) {
            __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
                "lifecycle attach getConfigAttrib err=0x%x", static_cast<unsigned>(attrErr));
        }
    }
    EGLSurface newSurface =
        eglCreateWindowSurface(display_, eglConfig_, attachWindow, nullptr);
    if (newSurface == EGL_NO_SURFACE) {
        const EGLint err = eglGetError();
        ANativeWindow_release(attachWindow);
        bool isCurrent = false;
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                requestSurfaceGen >= lastSurfaceGeneration_) {
                isCurrent = true;
                attachState_ = AttachState::Failed;
                attachResultSurfaceGeneration_ = requestSurfaceGen;
                lastAttachEglError_ = err;
                lastAttachError_ = "Falha ao recriar a superfície EGL.";
            }
        }
        if (isCurrent) paused_.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
            "lifecycle attach createWindowSurface failed gen=%llu sgen=%llu err=0x%x",
            static_cast<unsigned long long>(sessionGeneration_.load(std::memory_order_acquire)),
            static_cast<unsigned long long>(requestSurfaceGen),
            static_cast<unsigned>(err));
        logLifecycle("attach", sessionGeneration_.load(std::memory_order_acquire), false);
        return;
    }
    if (eglMakeCurrent(display_, newSurface, newSurface, eglContext_) != EGL_TRUE) {
        const EGLint err = eglGetError();
        eglDestroySurface(display_, newSurface);
        ANativeWindow_release(attachWindow);
        bool isCurrent = false;
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                requestSurfaceGen >= lastSurfaceGeneration_) {
                isCurrent = true;
                attachState_ = AttachState::Failed;
                attachResultSurfaceGeneration_ = requestSurfaceGen;
                lastAttachEglError_ = err;
                lastAttachError_ = "Falha ao ativar a superfície EGL.";
            }
        }
        if (isCurrent) paused_.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
            "lifecycle attach makeCurrent failed gen=%llu sgen=%llu err=0x%x",
            static_cast<unsigned long long>(sessionGeneration_.load(std::memory_order_acquire)),
            static_cast<unsigned long long>(requestSurfaceGen),
            static_cast<unsigned>(err));
        logLifecycle("attach", sessionGeneration_.load(std::memory_order_acquire), false);
        return;
    }
    eglSwapInterval(display_, 0);
    if (isStaleAttach()) {
        const bool restoredOld =
            eglSurface_ != EGL_NO_SURFACE &&
            eglMakeCurrent(display_, eglSurface_, eglSurface_, eglContext_) == EGL_TRUE;
        if (!restoredOld) {
            if (pbufferSurface_ == EGL_NO_SURFACE && eglConfig_ != nullptr) {
                const EGLint pbufferAttributes[] = {
                    EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE
                };
                pbufferSurface_ = eglCreatePbufferSurface(
                    display_, eglConfig_, pbufferAttributes);
            }
            if (pbufferSurface_ != EGL_NO_SURFACE) {
                eglMakeCurrent(display_, pbufferSurface_, pbufferSurface_, eglContext_);
            } else {
                eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            if (eglSurface_ != EGL_NO_SURFACE) {
                eglDestroySurface(display_, eglSurface_);
                eglSurface_ = EGL_NO_SURFACE;
            }
            if (window_) {
                ANativeWindow_release(window_);
                window_ = nullptr;
            }
            surfaceAttached_.store(false, std::memory_order_release);
            firstSwapConfirmed_ = false;
        }
        eglDestroySurface(display_, newSurface);
        ANativeWindow_release(attachWindow);
        return;
    }
    EGLSurface oldSurface = eglSurface_;
    ANativeWindow* oldWindow = window_;
    // Show the last rendered frame and confirm the first swap before
    // committing eglSurface_/window_, releasing the pbuffer, or publishing
    // AttachState::Attached.
    presentFrame(newSurface);
    if (eglSwapBuffers(display_, newSurface) != EGL_TRUE) {
        const EGLint swapErr = eglGetError();
        if (isStaleAttach()) {
            const bool restoredOld =
                oldSurface != EGL_NO_SURFACE &&
                eglMakeCurrent(display_, oldSurface, oldSurface, eglContext_) == EGL_TRUE;
            if (!restoredOld) {
                if (pbufferSurface_ == EGL_NO_SURFACE && eglConfig_ != nullptr) {
                    const EGLint pbufferAttributes[] = {
                        EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE
                    };
                    pbufferSurface_ = eglCreatePbufferSurface(
                        display_, eglConfig_, pbufferAttributes);
                }
                if (pbufferSurface_ != EGL_NO_SURFACE) {
                    eglMakeCurrent(display_, pbufferSurface_, pbufferSurface_, eglContext_);
                } else {
                    eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
                }
                if (oldSurface != EGL_NO_SURFACE) {
                    eglDestroySurface(display_, oldSurface);
                    eglSurface_ = EGL_NO_SURFACE;
                }
                if (oldWindow) {
                    ANativeWindow_release(oldWindow);
                    window_ = nullptr;
                }
                surfaceAttached_.store(false, std::memory_order_release);
                firstSwapConfirmed_ = false;
            }
            eglDestroySurface(display_, newSurface);
            ANativeWindow_release(attachWindow);
            return;
        }
        if (pbufferSurface_ == EGL_NO_SURFACE && eglConfig_ != nullptr) {
            const EGLint pbufferAttributes[] = {
                EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE
            };
            pbufferSurface_ = eglCreatePbufferSurface(
                display_, eglConfig_, pbufferAttributes);
        }
        if (pbufferSurface_ != EGL_NO_SURFACE) {
            eglMakeCurrent(display_, pbufferSurface_, pbufferSurface_, eglContext_);
        } else {
            eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
        eglDestroySurface(display_, newSurface);
        if (oldSurface != EGL_NO_SURFACE) eglDestroySurface(display_, oldSurface);
        if (oldWindow) ANativeWindow_release(oldWindow);
        ANativeWindow_release(attachWindow);
        eglSurface_ = EGL_NO_SURFACE;
        window_ = nullptr;
        surfaceAttached_.store(false, std::memory_order_release);
        firstSwapConfirmed_ = false;
        bool isCurrent = false;
        {
            std::lock_guard<std::mutex> lock(surfaceMutex_);
            if (pendingWindow_ == nullptr && !detachPending_ &&
                requestSurfaceGen >= lastSurfaceGeneration_) {
                isCurrent = true;
                attachState_ = AttachState::Failed;
                attachResultSurfaceGeneration_ = requestSurfaceGen;
                lastAttachEglError_ = swapErr;
                lastAttachError_ = "Falha ao apresentar primeiro frame (eglSwapBuffers).";
            }
        }
        if (isCurrent) paused_.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
            "lifecycle attach first swapBuffers failed gen=%llu sgen=%llu err=0x%x",
            static_cast<unsigned long long>(sessionGeneration_.load(std::memory_order_acquire)),
            static_cast<unsigned long long>(requestSurfaceGen),
            static_cast<unsigned>(swapErr));
        logLifecycle("attach", sessionGeneration_.load(std::memory_order_acquire), false);
        return;
    }
    bool committed = false;
    {
        std::lock_guard<std::mutex> lock(surfaceMutex_);
        if (pendingWindow_ == nullptr && !detachPending_ &&
            requestSurfaceGen >= lastSurfaceGeneration_) {
            committed = true;
            attachState_ = AttachState::Attached;
            attachResultSurfaceGeneration_ = requestSurfaceGen;
            lastAttachEglError_ = EGL_SUCCESS;
            lastAttachError_.clear();
        }
    }
    if (!committed) {
        const bool restoredOld =
            oldSurface != EGL_NO_SURFACE &&
            eglMakeCurrent(display_, oldSurface, oldSurface, eglContext_) == EGL_TRUE;
        if (!restoredOld) {
            if (pbufferSurface_ == EGL_NO_SURFACE && eglConfig_ != nullptr) {
                const EGLint pbufferAttributes[] = {
                    EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE
                };
                pbufferSurface_ = eglCreatePbufferSurface(
                    display_, eglConfig_, pbufferAttributes);
            }
            if (pbufferSurface_ != EGL_NO_SURFACE) {
                eglMakeCurrent(display_, pbufferSurface_, pbufferSurface_, eglContext_);
            } else {
                eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            if (oldSurface != EGL_NO_SURFACE) {
                eglDestroySurface(display_, oldSurface);
                eglSurface_ = EGL_NO_SURFACE;
            }
            if (oldWindow) {
                ANativeWindow_release(oldWindow);
                window_ = nullptr;
            }
            surfaceAttached_.store(false, std::memory_order_release);
            firstSwapConfirmed_ = false;
        }
        eglDestroySurface(display_, newSurface);
        ANativeWindow_release(attachWindow);
        return;
    }
    eglSurface_ = newSurface;
    window_ = attachWindow;
    firstSwapConfirmed_ = true;
    if (pbufferSurface_ != EGL_NO_SURFACE) {
        // The window surface is current now; the detach pbuffer can go.
        eglDestroySurface(display_, pbufferSurface_);
        pbufferSurface_ = EGL_NO_SURFACE;
    }
    if (oldSurface != EGL_NO_SURFACE) eglDestroySurface(display_, oldSurface);
    if (oldWindow) ANativeWindow_release(oldWindow);
    surfaceAttached_.store(true, std::memory_order_release);
    resetPerfWindow();
    logLifecycle("attach", sessionGeneration_.load(std::memory_order_acquire), true);
}

void LibretroHost::resetPerfWindow() {
    perfFrames_.store(0, std::memory_order_relaxed);
    perfWorkUs_.store(0, std::memory_order_relaxed);
    perfWorstUs_.store(0, std::memory_order_relaxed);
    perfLateFrames_.store(0, std::memory_order_relaxed);
    audioUnderrunFrames_.store(0, std::memory_order_relaxed);
    audioDroppedFrames_.store(0, std::memory_order_relaxed);
    perfSkipWorst_.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(perfMutex_);
    perfWindowStart_ = {};
}

void LibretroHost::setPaused(bool paused, std::uint64_t generation) {
    if (!isCurrentSession(generation)) return;
    const bool wasPaused = paused_.exchange(paused, std::memory_order_acq_rel);
    // Resuming starts a fresh measurement window: the pause/import gap
    // must not pollute worst-frame or drop counters.
    if (wasPaused && !paused) resetPerfWindow();
}

void LibretroHost::setButton(unsigned retroPadId, bool pressed) {
    if (retroPadId >= 16) return;
    const auto bit = static_cast<std::uint16_t>(1u << retroPadId);
    if (pressed) {
        buttons_.fetch_or(bit, std::memory_order_acq_rel);
    } else {
        buttons_.fetch_and(static_cast<std::uint16_t>(~bit), std::memory_order_acq_rel);
    }
}

void LibretroHost::setAnalog(float x, float y) {
    const auto sx = static_cast<std::int16_t>(std::lround(std::clamp(x, -1.0f, 1.0f) * 32767.0f));
    const auto sy = static_cast<std::int16_t>(std::lround(std::clamp(y, -1.0f, 1.0f) * 32767.0f));
    analogX_.store(sx, std::memory_order_release);
    analogY_.store(sy, std::memory_order_release);
}

bool LibretroHost::saveState(const std::string& path, std::uint64_t generation) {
    if (!isCurrentSession(generation)) return false;
    return requestState(true, path);
}

bool LibretroHost::loadState(const std::string& path, std::uint64_t generation) {
    if (!isCurrentSession(generation)) return false;
    return requestState(false, path);
}

bool LibretroHost::requestState(bool save, const std::string& path) {
    if (path.empty()) {
        setMessage("PSP: caminho do estado inválido.");
        return false;
    }
    if (!running_.load(std::memory_order_acquire) ||
        !gameLoaded_.load(std::memory_order_acquire)) {
        setMessage("PSP: o jogo ainda não está rodando para salvar/carregar estado.");
        return false;
    }
    auto request = std::make_shared<StateRequest>();
    request->save = save;
    request->path = path;
    std::unique_lock<std::mutex> lock(stateMutex_);
    if (pendingState_ != nullptr) {
        setMessage("PSP: já existe uma operação de estado em andamento.");
        return false;
    }
    pendingState_ = request;
    const bool completed = stateCondition_.wait_for(
        lock, std::chrono::seconds(20), [&] {
            return request->done || stopRequested_.load(std::memory_order_acquire);
        });
    if (pendingState_ == request) pendingState_.reset();
    if (!completed || !request->done) {
        setMessage("PSP: a operação de estado não concluiu a tempo.");
        return false;
    }
    return request->success;
}

// Runs only on the emulation thread, between retro_run calls (also while
// paused), so serialize/unserialize never race the core.
void LibretroHost::processStateRequests() {
    std::shared_ptr<StateRequest> request;
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        request = pendingState_;
        pendingState_.reset();
    }
    if (!request) return;
    bool success = false;
    if (!gameLoaded_.load(std::memory_order_acquire)) {
        setMessage("PSP: nenhum jogo carregado para salvar/carregar estado.");
    } else if (request->save) {
        success = writeStateFile(request->path);
    } else {
        success = readStateFile(request->path);
    }
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        request->success = success;
        request->done = true;
    }
    stateCondition_.notify_all();
}

bool LibretroHost::applyCheats(
    const std::vector<std::pair<bool, std::string>>& cheats,
    std::uint64_t generation) {
    if (!isCurrentSession(generation)) return false;
    if (!running_.load(std::memory_order_acquire) ||
        !gameLoaded_.load(std::memory_order_acquire)) {
        setMessage("PSP: o jogo ainda não está rodando para aplicar cheats.");
        return false;
    }
    auto request = std::make_shared<CheatRequest>();
    request->cheats = cheats;
    std::unique_lock<std::mutex> lock(stateMutex_);
    if (pendingCheats_ != nullptr) {
        setMessage("PSP: já existe uma aplicação de cheats em andamento.");
        return false;
    }
    pendingCheats_ = request;
    const bool completed = stateCondition_.wait_for(
        lock, std::chrono::seconds(15), [&] {
            return request->done || stopRequested_.load(std::memory_order_acquire);
        });
    if (pendingCheats_ == request) pendingCheats_.reset();
    if (!completed || !request->done) {
        setMessage("PSP: a aplicação de cheats não concluiu a tempo.");
        return false;
    }
    return request->success;
}

// Runs only on the emulation thread, between retro_run calls (also while
// paused). PPSSPP's libretro cheat API rewrites its own per-game cheat
// file and re-runs its CWCheat engine; the app keeps the named master
// list separately so cheat names are never lost.
void LibretroHost::processCheatRequests() {
    std::shared_ptr<CheatRequest> request;
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        request = pendingCheats_;
        pendingCheats_.reset();
    }
    if (!request) return;
    bool success = false;
    if (!gameLoaded_.load(std::memory_order_acquire)) {
        setMessage("PSP: nenhum jogo carregado para aplicar cheats.");
    } else if (!api_.cheatReset || !api_.cheatSet) {
        setMessage("PSP: este core não expõe a API de cheats (retro_cheat_set ausente).");
    } else {
        api_.cheatReset();
        unsigned index = 0;
        for (const auto& [enabled, code] : request->cheats) {
            if (!code.empty()) {
                api_.cheatSet(index, enabled, code.c_str());
            }
            ++index;
        }
        success = true;
        setMessage("Cheats aplicados.");
    }
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        request->success = success;
        request->done = true;
    }
    stateCondition_.notify_all();
}

bool LibretroHost::writeStateFile(const std::string& path) {
    if (!api_.serializeSize || !api_.serialize) {
        setMessage("PSP: este core não expõe savestate (retro_serialize ausente).");
        return false;
    }
    const std::size_t size = api_.serializeSize();
    if (size == 0 || size > 512u * 1024u * 1024u) {
        setMessage("PSP: o core reportou um tamanho de estado inválido.");
        return false;
    }
    std::vector<std::uint8_t> buffer(size);
    if (!api_.serialize(buffer.data(), buffer.size())) {
        setMessage("PSP: o core recusou salvar o estado agora.");
        return false;
    }
    // Atomic publish: write a sibling temp file, flush it to storage, then
    // rename over the slot. A crash mid-write never corrupts the old state.
    const std::string tempPath = path + ".tmp";
    std::FILE* file = std::fopen(tempPath.c_str(), "wb");
    if (!file) {
        setMessage("PSP: não foi possível criar o arquivo de estado.");
        return false;
    }
    const std::size_t written = std::fwrite(buffer.data(), 1, buffer.size(), file);
    bool ok = written == buffer.size();
    if (ok && std::fflush(file) != 0) ok = false;
    if (ok && ::fsync(::fileno(file)) != 0) ok = false;
    if (std::fclose(file) != 0) ok = false;
    if (!ok) {
        std::remove(tempPath.c_str());
        setMessage("PSP: falha ao gravar o estado (armazenamento).");
        return false;
    }
    if (std::rename(tempPath.c_str(), path.c_str()) != 0) {
        std::remove(tempPath.c_str());
        setMessage("PSP: falha ao finalizar o arquivo de estado.");
        return false;
    }
    setMessage("Estado salvo.");
    return true;
}

bool LibretroHost::readStateFile(const std::string& path) {
    if (!api_.unserialize) {
        setMessage("PSP: este core não expõe savestate (retro_unserialize ausente).");
        return false;
    }
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (!file) {
        setMessage("PSP: slot de estado vazio ou ilegível.");
        return false;
    }
    std::vector<std::uint8_t> buffer;
    std::uint8_t chunk[64 * 1024];
    std::size_t read = 0;
    while ((read = std::fread(chunk, 1, sizeof(chunk), file)) > 0) {
        buffer.insert(buffer.end(), chunk, chunk + read);
        if (buffer.size() > 512u * 1024u * 1024u) break;
    }
    const bool readError = std::ferror(file) != 0;
    std::fclose(file);
    if (readError || buffer.empty() || buffer.size() > 512u * 1024u * 1024u) {
        setMessage("PSP: arquivo de estado inválido ou grande demais.");
        return false;
    }
    if (!api_.unserialize(buffer.data(), buffer.size())) {
        setMessage("PSP: o core recusou este estado (incompatível ou corrompido).");
        return false;
    }
    setMessage("Estado carregado.");
    return true;
}

std::string LibretroHost::lastMessage() const {
    std::lock_guard<std::mutex> lock(messageMutex_);
    return message_;
}

void LibretroHost::setMessage(const std::string& message) {
    std::lock_guard<std::mutex> lock(messageMutex_);
    message_ = message;
}

bool LibretroHost::loadApi() {
    api_.handle = dlopen(kCoreSoname, RTLD_NOW | RTLD_LOCAL);
    if (!api_.handle) {
        const char* error = dlerror();
        setMessage(std::string("PPSSPP não carregou: ") + (error ? error : "biblioteca ausente"));
        return false;
    }

#define OMNI_LOAD_REQUIRED(field, symbol) \
    api_.field = reinterpret_cast<decltype(api_.field)>(dlsym(api_.handle, symbol)); \
    if (!api_.field) { setMessage(std::string("Símbolo PPSSPP ausente: ") + symbol); resetApi(); return false; }

    OMNI_LOAD_REQUIRED(apiVersion, "retro_api_version")
    OMNI_LOAD_REQUIRED(setEnvironment, "retro_set_environment")
    OMNI_LOAD_REQUIRED(setVideoRefresh, "retro_set_video_refresh")
    OMNI_LOAD_REQUIRED(setAudioSample, "retro_set_audio_sample")
    OMNI_LOAD_REQUIRED(setAudioSampleBatch, "retro_set_audio_sample_batch")
    OMNI_LOAD_REQUIRED(setInputPoll, "retro_set_input_poll")
    OMNI_LOAD_REQUIRED(setInputState, "retro_set_input_state")
    OMNI_LOAD_REQUIRED(init, "retro_init")
    OMNI_LOAD_REQUIRED(deinit, "retro_deinit")
    OMNI_LOAD_REQUIRED(getSystemInfo, "retro_get_system_info")
    OMNI_LOAD_REQUIRED(getSystemAvInfo, "retro_get_system_av_info")
    OMNI_LOAD_REQUIRED(loadGame, "retro_load_game")
    OMNI_LOAD_REQUIRED(unloadGame, "retro_unload_game")
    OMNI_LOAD_REQUIRED(run, "retro_run")
#undef OMNI_LOAD_REQUIRED

    api_.setControllerPortDevice =
        reinterpret_cast<decltype(api_.setControllerPortDevice)>(
            dlsym(api_.handle, "retro_set_controller_port_device"));
    api_.serializeSize = reinterpret_cast<decltype(api_.serializeSize)>(
        dlsym(api_.handle, "retro_serialize_size"));
    api_.serialize = reinterpret_cast<decltype(api_.serialize)>(
        dlsym(api_.handle, "retro_serialize"));
    api_.unserialize = reinterpret_cast<decltype(api_.unserialize)>(
        dlsym(api_.handle, "retro_unserialize"));
    api_.cheatReset = reinterpret_cast<decltype(api_.cheatReset)>(
        dlsym(api_.handle, "retro_cheat_reset"));
    api_.cheatSet = reinterpret_cast<decltype(api_.cheatSet)>(
        dlsym(api_.handle, "retro_cheat_set"));
    if (api_.apiVersion() != 1) {
        setMessage("Versão da ABI libretro do PPSSPP incompatível.");
        resetApi();
        return false;
    }
    return true;
}

void LibretroHost::resetApi() {
    if (api_.handle) dlclose(api_.handle);
    api_ = {};
}

bool LibretroHost::initEgl() {
    if (!window_) {
        setMessage("PSP: janela gráfica ausente para inicializar EGL.");
        return false;
    }
    display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display_ == EGL_NO_DISPLAY) {
        setMessage("PSP: eglGetDisplay falhou.");
        return false;
    }
    EGLint major = 0;
    EGLint minor = 0;
    if (eglInitialize(display_, &major, &minor) != EGL_TRUE) {
        setMessage("PSP: eglInitialize falhou.");
        display_ = EGL_NO_DISPLAY;
        return false;
    }

    const EGLint configAttributes[] = {
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24,
        EGL_STENCIL_SIZE, 0,
        EGL_NONE
    };
    EGLConfig config = nullptr;
    EGLint count = 0;
    if (eglChooseConfig(display_, configAttributes, &config, 1, &count) != EGL_TRUE || count < 1) {
        // Some drivers refuse the combined window+pbuffer request; the
        // window surface is the one that must work, detach then falls
        // back to releasing the context current-ness.
        const EGLint windowOnlyAttributes[] = {
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 0,
            EGL_NONE
        };
        if (eglChooseConfig(display_, windowOnlyAttributes, &config, 1, &count) != EGL_TRUE ||
            count < 1) {
        setMessage("PSP: não foi possível escolher uma configuração EGL ES2.");
        destroyEgl();
        return false;
        }
    }
    eglConfig_ = config;

    EGLint nativeFormat = 0;
    eglGetConfigAttrib(display_, config, EGL_NATIVE_VISUAL_ID, &nativeFormat);
    if (nativeFormat != 0) {
        ANativeWindow_setBuffersGeometry(window_, 0, 0, nativeFormat);
    }
    eglSurface_ = eglCreateWindowSurface(display_, config, window_, nullptr);
    if (eglSurface_ == EGL_NO_SURFACE) {
        setMessage("PSP: eglCreateWindowSurface falhou.");
        destroyEgl();
        return false;
    }

    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
    eglContext_ = eglCreateContext(display_, config, EGL_NO_CONTEXT, contextAttributes);
    if (eglContext_ == EGL_NO_CONTEXT) {
        setMessage("PSP: eglCreateContext ES2 falhou.");
        destroyEgl();
        return false;
    }
    if (eglMakeCurrent(display_, eglSurface_, eglSurface_, eglContext_) != EGL_TRUE) {
        setMessage("PSP: eglMakeCurrent falhou.");
        destroyEgl();
        return false;
    }
    eglSwapInterval(display_, 0);
    surfaceAttached_.store(true, std::memory_order_release);
    firstSwapConfirmed_ = false;
    return true;
}

bool LibretroHost::initPresenter() {
    if (display_ == EGL_NO_DISPLAY || eglContext_ == EGL_NO_CONTEXT) {
        setMessage("PSP: contexto EGL ausente para inicializar o apresentador.");
        return false;
    }

    const unsigned scale = std::clamp(config_.internalResolution, 1u, 2u);
    framebufferWidth_ = 480u * scale;
    framebufferHeight_ = 272u * scale;

    static constexpr char vertexSource[] =
        "attribute vec2 aPosition;\n"
        "attribute vec2 aTexCoord;\n"
        "varying vec2 vTexCoord;\n"
        "void main() { gl_Position = vec4(aPosition, 0.0, 1.0); vTexCoord = aTexCoord; }\n";
    static constexpr char fragmentSource[] =
        "precision mediump float;\n"
        "uniform sampler2D uFrame;\n"
        "varying vec2 vTexCoord;\n"
        "void main() { gl_FragColor = texture2D(uFrame, vTexCoord); }\n";

    std::string shaderError;
    const GLuint vertexShader = compilePresenterShader(GL_VERTEX_SHADER, vertexSource, shaderError);
    if (vertexShader == 0) {
        setMessage("PSP: falha no shader de apresentação: " + shaderError);
        return false;
    }
    const GLuint fragmentShader = compilePresenterShader(GL_FRAGMENT_SHADER, fragmentSource, shaderError);
    if (fragmentShader == 0) {
        glDeleteShader(vertexShader);
        setMessage("PSP: falha no shader de imagem: " + shaderError);
        return false;
    }

    presenterProgram_ = glCreateProgram();
    if (presenterProgram_ == 0) {
        glDeleteShader(vertexShader);
        glDeleteShader(fragmentShader);
        setMessage("PSP: não foi possível criar o programa de apresentação.");
        return false;
    }
    glAttachShader(presenterProgram_, vertexShader);
    glAttachShader(presenterProgram_, fragmentShader);
    glBindAttribLocation(presenterProgram_, 0, "aPosition");
    glBindAttribLocation(presenterProgram_, 1, "aTexCoord");
    glLinkProgram(presenterProgram_);
    glDeleteShader(vertexShader);
    glDeleteShader(fragmentShader);

    GLint linked = GL_FALSE;
    glGetProgramiv(presenterProgram_, GL_LINK_STATUS, &linked);
    if (linked != GL_TRUE) {
        char log[1024]{};
        GLsizei length = 0;
        glGetProgramInfoLog(presenterProgram_, static_cast<GLsizei>(sizeof(log)), &length, log);
        setMessage("PSP: falha ao vincular shader de apresentação: " +
            (length > 0 ? std::string(log, static_cast<std::size_t>(length)) : std::string("sem log")));
        destroyPresenter();
        return false;
    }

    presenterPosition_ = glGetAttribLocation(presenterProgram_, "aPosition");
    presenterTexCoord_ = glGetAttribLocation(presenterProgram_, "aTexCoord");
    presenterSampler_ = glGetUniformLocation(presenterProgram_, "uFrame");
    if (presenterPosition_ < 0 || presenterTexCoord_ < 0 || presenterSampler_ < 0) {
        setMessage("PSP: o shader de apresentação não expôs os atributos esperados.");
        destroyPresenter();
        return false;
    }

    glGenTextures(1, &coreTexture_);
    glBindTexture(GL_TEXTURE_2D, coreTexture_);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(
        GL_TEXTURE_2D, 0, GL_RGBA,
        static_cast<GLsizei>(framebufferWidth_),
        static_cast<GLsizei>(framebufferHeight_),
        0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);

    glGenFramebuffers(1, &coreFramebuffer_);
    glBindFramebuffer(GL_FRAMEBUFFER, coreFramebuffer_);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, coreTexture_, 0);
    const GLenum framebufferStatus = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindTexture(GL_TEXTURE_2D, 0);
    glUseProgram(0);

    if (coreFramebuffer_ == 0 || coreTexture_ == 0 || framebufferStatus != GL_FRAMEBUFFER_COMPLETE) {
        setMessage("PSP: framebuffer de apresentação incompleto (status " +
            std::to_string(framebufferStatus) + ").");
        destroyPresenter();
        return false;
    }
    return true;
}

void LibretroHost::presentFrame(EGLSurface targetSurface) {
    const EGLSurface surface =
        targetSurface != EGL_NO_SURFACE ? targetSurface : eglSurface_;
    if (presenterProgram_ == 0 || coreFramebuffer_ == 0 || coreTexture_ == 0 ||
        display_ == EGL_NO_DISPLAY || surface == EGL_NO_SURFACE) {
        return;
    }

    EGLint surfaceWidth = 0;
    EGLint surfaceHeight = 0;
    if (eglQuerySurface(display_, surface, EGL_WIDTH, &surfaceWidth) != EGL_TRUE ||
        eglQuerySurface(display_, surface, EGL_HEIGHT, &surfaceHeight) != EGL_TRUE ||
        surfaceWidth <= 0 || surfaceHeight <= 0) {
        return;
    }

    // PPSSPP caches GL state between frames. The presenter must hand the
    // context back exactly as it found it; leaving depth/stencil/blend/cull
    // disabled behind the core's back can silently break 3D depth on the
    // next retro_run even though the presented image itself looks fine.
    const GLboolean savedDepthTest = glIsEnabled(GL_DEPTH_TEST);
    const GLboolean savedStencilTest = glIsEnabled(GL_STENCIL_TEST);
    const GLboolean savedCullFace = glIsEnabled(GL_CULL_FACE);
    const GLboolean savedBlend = glIsEnabled(GL_BLEND);
    const GLboolean savedScissorTest = glIsEnabled(GL_SCISSOR_TEST);
    GLboolean savedColorMask[4] = {GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE};
    glGetBooleanv(GL_COLOR_WRITEMASK, savedColorMask);
    GLfloat savedClearColor[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    glGetFloatv(GL_COLOR_CLEAR_VALUE, savedClearColor);
    GLint savedProgram = 0;
    glGetIntegerv(GL_CURRENT_PROGRAM, &savedProgram);
    GLint savedActiveTexture = GL_TEXTURE0;
    glGetIntegerv(GL_ACTIVE_TEXTURE, &savedActiveTexture);
    glActiveTexture(GL_TEXTURE0);
    GLint savedTexture0 = 0;
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &savedTexture0);
    GLint savedArrayBuffer = 0;
    glGetIntegerv(GL_ARRAY_BUFFER_BINDING, &savedArrayBuffer);
    GLint savedScissorBox[4] = {0, 0, 0, 0};
    glGetIntegerv(GL_SCISSOR_BOX, savedScissorBox);
    // Save the full per-attribute vertex state, not just the enable
    // flags: the presenter overwrites the attribute pointers with a
    // stack array, and the core caches vertex state between frames.
    // Restoring only the enables left the core pointing at dead
    // stack memory (Alpha 12 stability fix).
    struct SavedAttrib {
        GLint enabled = GL_FALSE;
        GLint buffer = 0;
        GLint size = 4;
        GLint type = GL_FLOAT;
        GLint normalized = GL_FALSE;
        GLint stride = 0;
        void* pointer = nullptr;
    };
    const auto saveAttrib = [](GLint location) {
        SavedAttrib saved;
        const GLuint index = static_cast<GLuint>(location);
        glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_ENABLED, &saved.enabled);
        glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING, &saved.buffer);
        glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_SIZE, &saved.size);
        glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_TYPE, &saved.type);
        glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_NORMALIZED, &saved.normalized);
        glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_STRIDE, &saved.stride);
        glGetVertexAttribPointerv(index, GL_VERTEX_ATTRIB_ARRAY_POINTER, &saved.pointer);
        return saved;
    };
    const SavedAttrib savedPositionAttrib = saveAttrib(presenterPosition_);
    const SavedAttrib savedTexCoordAttrib = saveAttrib(presenterTexCoord_);

    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glViewport(0, 0, surfaceWidth, surfaceHeight);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_BLEND);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glClearColor(0.0f, 0.0f, 0.0f, 1.0f);

    const float sourceAspect =
        static_cast<float>(framebufferWidth_) / static_cast<float>(framebufferHeight_);
    const float surfaceAspect = static_cast<float>(surfaceWidth) / static_cast<float>(surfaceHeight);
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    if (surfaceAspect > sourceAspect) {
        scaleX = sourceAspect / surfaceAspect;
    } else {
        scaleY = surfaceAspect / sourceAspect;
    }

    // Clear only the letterbox bars. Clearing the whole surface and then
    // drawing the game quad over the center writes most pixels twice per
    // frame, which is pure fill-rate cost on a phone GPU.
    if (scaleX < 1.0f || scaleY < 1.0f) {
        glEnable(GL_SCISSOR_TEST);
        if (scaleX < 1.0f) {
            // Ceil so rounding never leaves a 1px stale strip uncleared.
            const GLsizei bar = static_cast<GLsizei>(std::ceil(
                (1.0f - scaleX) * 0.5f * static_cast<float>(surfaceWidth)));
            if (bar > 0) {
                glScissor(0, 0, bar, surfaceHeight);
                glClear(GL_COLOR_BUFFER_BIT);
                glScissor(surfaceWidth - bar, 0, bar, surfaceHeight);
                glClear(GL_COLOR_BUFFER_BIT);
            }
        } else {
            const GLsizei bar = static_cast<GLsizei>(std::ceil(
                (1.0f - scaleY) * 0.5f * static_cast<float>(surfaceHeight)));
            if (bar > 0) {
                glScissor(0, 0, surfaceWidth, bar);
                glClear(GL_COLOR_BUFFER_BIT);
                glScissor(0, surfaceHeight - bar, surfaceWidth, bar);
                glClear(GL_COLOR_BUFFER_BIT);
            }
        }
        glDisable(GL_SCISSOR_TEST);
    }

    const GLfloat vertices[] = {
        -scaleX, -scaleY, 0.0f, 0.0f,
         scaleX, -scaleY, 1.0f, 0.0f,
        -scaleX,  scaleY, 0.0f, 1.0f,
         scaleX,  scaleY, 1.0f, 1.0f
    };
    glUseProgram(presenterProgram_);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, coreTexture_);
    glUniform1i(presenterSampler_, 0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glEnableVertexAttribArray(static_cast<GLuint>(presenterPosition_));
    glEnableVertexAttribArray(static_cast<GLuint>(presenterTexCoord_));
    glVertexAttribPointer(
        static_cast<GLuint>(presenterPosition_), 2, GL_FLOAT, GL_FALSE,
        4 * static_cast<GLsizei>(sizeof(GLfloat)), vertices);
    glVertexAttribPointer(
        static_cast<GLuint>(presenterTexCoord_), 2, GL_FLOAT, GL_FALSE,
        4 * static_cast<GLsizei>(sizeof(GLfloat)), vertices + 2);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    const auto restoreAttrib = [](GLint location, const SavedAttrib& saved) {
        const GLuint index = static_cast<GLuint>(location);
        glBindBuffer(GL_ARRAY_BUFFER, static_cast<GLuint>(saved.buffer));
        glVertexAttribPointer(
            index, saved.size, static_cast<GLenum>(saved.type),
            static_cast<GLboolean>(saved.normalized), saved.stride,
            saved.pointer);
        if (saved.enabled == GL_TRUE) {
            glEnableVertexAttribArray(index);
        } else {
            glDisableVertexAttribArray(index);
        }
    };
    restoreAttrib(presenterPosition_, savedPositionAttrib);
    restoreAttrib(presenterTexCoord_, savedTexCoordAttrib);
    glBindBuffer(GL_ARRAY_BUFFER, static_cast<GLuint>(savedArrayBuffer));
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(savedTexture0));
    glActiveTexture(static_cast<GLenum>(savedActiveTexture));
    glUseProgram(static_cast<GLuint>(savedProgram));
    glColorMask(savedColorMask[0], savedColorMask[1], savedColorMask[2], savedColorMask[3]);
    glClearColor(savedClearColor[0], savedClearColor[1], savedClearColor[2], savedClearColor[3]);
    const auto restoreEnable = [](GLenum capability, GLboolean enabled) {
        if (enabled == GL_TRUE) glEnable(capability); else glDisable(capability);
    };
    glScissor(
        savedScissorBox[0], savedScissorBox[1],
        savedScissorBox[2], savedScissorBox[3]);
    restoreEnable(GL_DEPTH_TEST, savedDepthTest);
    restoreEnable(GL_STENCIL_TEST, savedStencilTest);
    restoreEnable(GL_CULL_FACE, savedCullFace);
    restoreEnable(GL_BLEND, savedBlend);
    restoreEnable(GL_SCISSOR_TEST, savedScissorTest);

    // The core renders into an OmniCore-owned off-screen framebuffer on the
    // next retro_run; only the final scaled quad touches the Android surface.
    glBindFramebuffer(GL_FRAMEBUFFER, coreFramebuffer_);
    glViewport(0, 0, static_cast<GLsizei>(framebufferWidth_),
        static_cast<GLsizei>(framebufferHeight_));
}

bool LibretroHost::configureCoreFramebuffer(bool depth, bool stencil) {
    if (coreFramebuffer_ == 0) return false;
    glBindFramebuffer(GL_FRAMEBUFFER, coreFramebuffer_);

    if (!depth) {
        if (coreDepthBuffer_ != 0) {
            glDeleteRenderbuffers(1, &coreDepthBuffer_);
            coreDepthBuffer_ = 0;
        }
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, 0);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
    } else {
        if (coreDepthBuffer_ == 0) glGenRenderbuffers(1, &coreDepthBuffer_);
        if (coreDepthBuffer_ == 0) {
            setMessage("PSP: não foi possível alocar o buffer de profundidade.");
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            return false;
        }
        glBindRenderbuffer(GL_RENDERBUFFER, coreDepthBuffer_);
        // 16-bit depth can z-fight in 3D scenes; prefer 24-bit when the
        // driver exposes it and only fall back if the FBO rejects it below.
        GLenum storageFormat = GL_DEPTH_COMPONENT16;
        if (!stencil) {
#ifdef GL_DEPTH_COMPONENT24_OES
            const char* extensions = reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS));
            if (extensions && std::strstr(extensions, "GL_OES_depth24")) {
                storageFormat = GL_DEPTH_COMPONENT24_OES;
            }
#endif
        }
        if (stencil) {
#ifdef GL_DEPTH24_STENCIL8_OES
            const char* extensions = reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS));
            const bool packedDepthStencil =
                extensions && std::strstr(extensions, "GL_OES_packed_depth_stencil");
            if (!packedDepthStencil) {
                setMessage("PSP: PPSSPP solicitou depth/stencil, mas o driver não oferece depth-stencil empacotado.");
                glBindRenderbuffer(GL_RENDERBUFFER, 0);
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                return false;
            }
            storageFormat = GL_DEPTH24_STENCIL8_OES;
#else
            setMessage("PSP: este build não expõe suporte a depth-stencil empacotado.");
            glBindRenderbuffer(GL_RENDERBUFFER, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            return false;
#endif
        }
        glRenderbufferStorage(
            GL_RENDERBUFFER, storageFormat,
            static_cast<GLsizei>(framebufferWidth_),
            static_cast<GLsizei>(framebufferHeight_));
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, coreDepthBuffer_);
        if (stencil) {
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, coreDepthBuffer_);
        } else {
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
        }
        glBindRenderbuffer(GL_RENDERBUFFER, 0);
    }

    GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE && depth && !stencil &&
        coreDepthBuffer_ != 0) {
        // The preferred depth format was rejected by this driver; retry with
        // the universally supported 16-bit depth before giving up.
        glBindRenderbuffer(GL_RENDERBUFFER, coreDepthBuffer_);
        glRenderbufferStorage(
            GL_RENDERBUFFER, GL_DEPTH_COMPONENT16,
            static_cast<GLsizei>(framebufferWidth_),
            static_cast<GLsizei>(framebufferHeight_));
        glFramebufferRenderbuffer(
            GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, coreDepthBuffer_);
        glBindRenderbuffer(GL_RENDERBUFFER, 0);
        status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    }
    glViewport(0, 0, static_cast<GLsizei>(framebufferWidth_),
        static_cast<GLsizei>(framebufferHeight_));
    if (status != GL_FRAMEBUFFER_COMPLETE) {
        setMessage("PSP: framebuffer PPSSPP incompleto após configurar depth/stencil (status " +
            std::to_string(status) + ").");
    }
    return status == GL_FRAMEBUFFER_COMPLETE;
}

void LibretroHost::destroyPresenter() {
    if (presenterProgram_ != 0) glDeleteProgram(presenterProgram_);
    if (coreFramebuffer_ != 0) glDeleteFramebuffers(1, &coreFramebuffer_);
    if (coreTexture_ != 0) glDeleteTextures(1, &coreTexture_);
    if (coreDepthBuffer_ != 0) glDeleteRenderbuffers(1, &coreDepthBuffer_);
    presenterProgram_ = 0;
    coreFramebuffer_ = 0;
    coreTexture_ = 0;
    coreDepthBuffer_ = 0;
    presenterPosition_ = -1;
    presenterTexCoord_ = -1;
    presenterSampler_ = -1;
}

void LibretroHost::destroyEgl() {
    destroyPresenter();
    if (display_ != EGL_NO_DISPLAY) {
        eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (eglSurface_ != EGL_NO_SURFACE) {
            eglDestroySurface(display_, eglSurface_);
            eglSurface_ = EGL_NO_SURFACE;
        }
        if (pbufferSurface_ != EGL_NO_SURFACE) {
            eglDestroySurface(display_, pbufferSurface_);
            pbufferSurface_ = EGL_NO_SURFACE;
        }
        if (eglContext_ != EGL_NO_CONTEXT) {
            eglDestroyContext(display_, eglContext_);
            eglContext_ = EGL_NO_CONTEXT;
        }
        eglTerminate(display_);
        display_ = EGL_NO_DISPLAY;
        // Release this thread's EGL resources so a later session in
        // the same process starts from a clean EGL state.
        eglReleaseThread();
    }
    eglConfig_ = nullptr;
    surfaceAttached_.store(false, std::memory_order_release);
    if (window_) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
}

void LibretroHost::startAudio() {
    AAudioStreamBuilder* builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) {
        setMessage("PPSSPP ativo; saída de áudio indisponível.");
        return;
    }
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setSampleRate(builder, 44100);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    // Keep the platform defaults here: these setters were added in API 28,
    // while OmniCore still supports API 26. The defaults are media/music and
    // avoid raising the minimum native API level for the PSP-only runtime.
    AAudioStreamBuilder_setDataCallback(builder, &LibretroHost::audioDataCallback, this);

    const aaudio_result_t opened = AAudioStreamBuilder_openStream(builder, &audioStream_);
    AAudioStreamBuilder_delete(builder);
    if (opened != AAUDIO_OK || !audioStream_) {
        audioStream_ = nullptr;
        setMessage("PPSSPP ativo; não foi possível abrir a saída de áudio.");
        return;
    }
    const aaudio_result_t started = AAudioStream_requestStart(audioStream_);
    if (started != AAUDIO_OK) {
        AAudioStream_close(audioStream_);
        audioStream_ = nullptr;
        setMessage("PPSSPP ativo; a saída de áudio não iniciou.");
    }
}

void LibretroHost::stopAudio() {
    if (!audioStream_) return;
    AAudioStream_requestStop(audioStream_);
    AAudioStream_close(audioStream_);
    audioStream_ = nullptr;
}

void LibretroHost::mixAudio(std::int16_t* destination, int32_t frames) {
    if (!destination || frames <= 0) return;
    auto read = audioRead_.load(std::memory_order_relaxed);
    const auto write = audioWrite_.load(std::memory_order_acquire);
    std::uint32_t available = write - read;
    // Drift bound: if the core produced audio faster than the device
    // consumes it, stale samples would otherwise add up to ~0.7s of
    // latency in this ring. The consumer owns the read cursor, so it
    // can safely skip ahead to the newest ~93ms.
    constexpr std::uint32_t kMaxBufferedFrames = 12288;
    constexpr std::uint32_t kKeepFrames = 4096;
    if (available > kMaxBufferedFrames) {
        const std::uint32_t skipped = available - kKeepFrames;
        audioDroppedFrames_.fetch_add(skipped, std::memory_order_relaxed);
        read += skipped;
        available = kKeepFrames;
    }
    const std::size_t wanted = static_cast<std::size_t>(frames);
    const std::size_t copied = std::min<std::size_t>(wanted, available);
    // Chunked copies (at most two spans) instead of a per-frame loop in
    // the real-time AAudio callback.
    std::size_t done = 0;
    while (done < copied) {
        const std::size_t index =
            static_cast<std::size_t>(read & (kAudioCapacityFrames - 1));
        const std::size_t span =
            std::min(copied - done, kAudioCapacityFrames - index);
        std::memcpy(
            destination + done * 2, &audioRing_[index * 2],
            span * 2 * sizeof(std::int16_t));
        read += static_cast<std::uint32_t>(span);
        done += span;
    }
    if (copied < wanted) {
        std::memset(
            destination + copied * 2, 0,
            (wanted - copied) * 2 * sizeof(std::int16_t));
        if (!paused_.load(std::memory_order_relaxed) &&
            surfaceAttached_.load(std::memory_order_relaxed)) {
            audioUnderrunFrames_.fetch_add(wanted - copied, std::memory_order_relaxed);
        }
    }
    audioRead_.store(read, std::memory_order_release);
}

std::size_t LibretroHost::pushAudio(const std::int16_t* samples, std::size_t frames) {
    if (!samples || frames == 0) return 0;
    auto write = audioWrite_.load(std::memory_order_relaxed);
    const auto read = audioRead_.load(std::memory_order_acquire);
    const std::uint32_t used = write - read;
    const std::size_t space =
        used >= kAudioCapacityFrames ? 0 : kAudioCapacityFrames - used;
    const std::size_t accepted = std::min(frames, space);
    if (accepted < frames) {
        audioDroppedFrames_.fetch_add(frames - accepted, std::memory_order_relaxed);
    }
    std::size_t done = 0;
    while (done < accepted) {
        const std::size_t index =
            static_cast<std::size_t>(write & (kAudioCapacityFrames - 1));
        const std::size_t span =
            std::min(accepted - done, kAudioCapacityFrames - index);
        std::memcpy(
            &audioRing_[index * 2], samples + done * 2,
            span * 2 * sizeof(std::int16_t));
        write += static_cast<std::uint32_t>(span);
        done += span;
    }
    audioWrite_.store(write, std::memory_order_release);
    return accepted;
}

void LibretroHost::markStartup(bool success, const std::string& message) {
    if (!message.empty()) setMessage(message);
    {
        std::lock_guard<std::mutex> lock(startupMutex_);
        if (startupComplete_) return;
        startupSuccess_ = success;
        startupComplete_ = true;
    }
    startupCondition_.notify_all();
}

void LibretroHost::registerOptions(const retro_variable* variables) {
    if (!variables) return;
    std::lock_guard<std::mutex> lock(optionMutex_);
    for (std::size_t i = 0; variables[i].key && i < 512; ++i) {
        const char* rawValue = variables[i].value;
        if (!rawValue) continue;
        std::string declaration(rawValue);
        const auto delimiter = declaration.find(';');
        if (delimiter == std::string::npos) continue;
        std::string choices = trim(declaration.substr(delimiter + 1));
        const auto separator = choices.find('|');
        std::string selected = trim(choices.substr(0, separator));
        if (!selected.empty()) options_[variables[i].key] = selected;
    }
    // User graphics/performance configuration (Phase 3 presets/Custom)
    // overrides the core defaults registered above. Only options the
    // core itself declared are accepted, so a stale or unknown key can
    // never reach PPSSPP.
    for (const auto& [key, value] : config_.coreOptions) {
        if (options_.find(key) != options_.end() && !value.empty()) {
            options_[key] = value;
        }
    }
    const unsigned scale = std::clamp(config_.internalResolution, 1u, 2u);
    // Safety options always win over user configuration: this host is
    // OpenGL ES only, frame skip must never inflate FPS, and the
    // presenter owns the final aspect-correct image.
    options_["ppsspp_backend"] = "opengl";
    options_["ppsspp_cpu_core"] = "JIT";
    options_["ppsspp_internal_resolution"] =
        std::to_string(480u * scale) + "x" + std::to_string(272u * scale);
    options_["ppsspp_software_rendering"] = "disabled";
    options_["ppsspp_frameskip"] = "disabled";
    options_["ppsspp_auto_frameskip"] = "disabled";
    options_["ppsspp_cropto16x9"] = "disabled";
    // CWCheat engine on: the app drives it through retro_cheat_set.
    // Without this the core option default ("disabled") would silently
    // ignore every cheat, and toggling it live is not a proven PPSSPP
    // libretro path, so it stays on; with no enabled cheats the engine
    // only walks an empty/disabled list once per frame.
    options_["ppsspp_cheats"] = "enabled";
    // PPSSPP 2.0 removed the ppsspp_lazy_texture_caching and
    // ppsspp_gpu_hardware_transform libretro options; do not set them.
}

void LibretroHost::updateCoreOptions(
    const std::unordered_map<std::string, std::string>& options,
    std::uint64_t generation) {
    if (!isCurrentSession(generation)) return;
    // Options that only make sense at startup (the host framebuffer is
    // sized by the internal resolution) or that are safety-critical are
    // never applied live; the UI tells the user they need a restart.
    static constexpr const char* kRestartOnly[] = {
        "ppsspp_backend", "ppsspp_cpu_core", "ppsspp_internal_resolution",
        "ppsspp_software_rendering", "ppsspp_frameskip",
        "ppsspp_auto_frameskip", "ppsspp_cropto16x9",
        "ppsspp_inflight_frames", "ppsspp_cache_iso", "ppsspp_fast_memory",
        "ppsspp_io_timing_method", "ppsspp_cheats",
    };
    bool changed = false;
    {
        std::lock_guard<std::mutex> lock(optionMutex_);
        for (const auto& [key, value] : options) {
            if (value.empty() || options_.find(key) == options_.end()) continue;
            bool restartOnly = false;
            for (const char* blocked : kRestartOnly) {
                if (key == blocked) { restartOnly = true; break; }
            }
            if (restartOnly || options_[key] == value) continue;
            options_[key] = value;
            changed = true;
        }
    }
    if (changed) optionsUpdated_.store(true, std::memory_order_release);
}

std::string LibretroHost::perfStats() {
    const auto now = std::chrono::steady_clock::now();
    double elapsedSeconds = 0.0;
    {
        std::lock_guard<std::mutex> lock(perfMutex_);
        if (perfWindowStart_.time_since_epoch().count() != 0) {
            elapsedSeconds =
                std::chrono::duration<double>(now - perfWindowStart_).count();
        }
        perfWindowStart_ = now;
    }
    const std::uint64_t frames = perfFrames_.exchange(0, std::memory_order_relaxed);
    const std::uint64_t workUs = perfWorkUs_.exchange(0, std::memory_order_relaxed);
    const std::uint64_t worstUs = perfWorstUs_.exchange(0, std::memory_order_relaxed);
    const std::uint64_t late = perfLateFrames_.exchange(0, std::memory_order_relaxed);
    const std::uint64_t underrun =
        audioUnderrunFrames_.exchange(0, std::memory_order_relaxed);
    const std::uint64_t dropped =
        audioDroppedFrames_.exchange(0, std::memory_order_relaxed);
    if (frames == 0 || elapsedSeconds <= 0.0) return "medindo…";
    char buffer[192]{};
    std::snprintf(
        buffer, sizeof(buffer),
        "%.1f FPS • frame %.1fms (pior %.1f) • quedas %llu • áudio -%llu/+%llu",
        static_cast<double>(frames) / elapsedSeconds,
        static_cast<double>(workUs) / static_cast<double>(frames) / 1000.0,
        static_cast<double>(worstUs) / 1000.0,
        static_cast<unsigned long long>(late),
        static_cast<unsigned long long>(underrun),
        static_cast<unsigned long long>(dropped));
    return buffer;
}

const char* LibretroHost::optionValue(const char* key) {
    if (!key) return nullptr;
    // Copy under the lock into thread-local storage: returning the map
    // value's c_str() would dangle as soon as updateCoreOptions (UI
    // thread) assigns a new value while the core reads the pointer.
    thread_local std::string valueCopy;
    std::lock_guard<std::mutex> lock(optionMutex_);
    auto found = options_.find(key);
    if (found == options_.end()) return nullptr;
    valueCopy = found->second;
    return valueCopy.c_str();
}

bool LibretroHost::environment(unsigned cmd, void* data) {
    switch (cmd) {
        case kGetSystemDirectoryCommand:
        case kGetContentDirectoryCommand:
            if (!data) return false;
            *static_cast<const char**>(data) = config_.systemDir.c_str();
            return true;
        case kGetSaveDirectoryCommand:
            if (!data) return false;
            *static_cast<const char**>(data) = config_.saveDir.c_str();
            return true;
        case kGetVariableCommand: {
            if (!data) return false;
            auto* variable = static_cast<retro_variable*>(data);
            const char* value = optionValue(variable->key);
            variable->value = value;
            return value != nullptr;
        }
        case kSetVariablesCommand:
            registerOptions(static_cast<const retro_variable*>(data));
            return data != nullptr;
        case kSetPixelFormatCommand:
            return data && *static_cast<retro_pixel_format*>(data) == RETRO_PIXEL_FORMAT_XRGB8888;
        case kGetPreferredHwRenderCommand:
            if (!data) return false;
            *static_cast<abi::retro_hw_context_type*>(data) = abi::RETRO_HW_CONTEXT_OPENGLES2;
            return true;
        case abi::RETRO_ENVIRONMENT_SET_HW_RENDER: {
            if (!data || display_ == EGL_NO_DISPLAY || eglContext_ == EGL_NO_CONTEXT) return false;
            auto* callback = static_cast<abi::retro_hw_render_callback*>(data);
            if (callback->context_type != abi::RETRO_HW_CONTEXT_OPENGLES2 &&
                callback->context_type != abi::RETRO_HW_CONTEXT_OPENGLES3) {
                setMessage("PPSSPP solicitou um contexto gráfico incompatível com este host.");
                return false;
            }
            // The libretro frontend contract requires writing these callbacks
            // into the exact structure supplied by the core. PPSSPP reads them
            // back immediately after RETRO_ENVIRONMENT_SET_HW_RENDER returns.
            callback->get_current_framebuffer = &LibretroHost::currentFramebufferCallback;
            callback->get_proc_address = &LibretroHost::procAddressCallback;
            hwRender_ = *callback;
            if (!configureCoreFramebuffer(callback->depth, callback->stencil)) {
                return false;
            }
            // PPSSPP's reset callback dereferences its global graphics context.
            // That pointer is assigned only after retro_load_game returns.
            return true;
        }
        case kGetLogInterfaceCommand:
            if (!data) return false;
            static_cast<retro_log_callback*>(data)->log = &LibretroHost::logCallback;
            return true;
        case kGetCanDupeCommand:
            if (!data) return false;
            *static_cast<bool*>(data) = true;
            return true;
        case kGetCoreOptionsVersionCommand:
            if (!data) return false;
            *static_cast<unsigned*>(data) = 0;
            return true;
        case kGetVariableUpdateCommand:
            if (!data) return false;
            // PPSSPP re-reads its core options in retro_run when this
            // reports true once, which is how graphics settings apply
            // live without restarting the game.
            *static_cast<bool*>(data) =
                optionsUpdated_.exchange(false, std::memory_order_acq_rel);
            return true;
        case kGetLanguageCommand:
            if (!data) return false;
            *static_cast<unsigned*>(data) = RETRO_LANGUAGE_ENGLISH;
            return true;
        case abi::RETRO_ENVIRONMENT_GET_USERNAME:
            if (!data) return false;
            *static_cast<const char**>(data) = "OmniCore";
            return true;
        case kGetMessageInterfaceVersionCommand:
            if (!data) return false;
            *static_cast<unsigned*>(data) = 0;
            return true;
        case kGetInputMaxUsersCommand:
            if (!data) return false;
            *static_cast<unsigned*>(data) = 1;
            return true;
        case kGetInputBitmasksCommand:
            return false;
        case kGetTargetRefreshRateCommand:
            if (!data) return false;
            *static_cast<float*>(data) = 60.0f;
            return true;
        case kGetFastForwardingCommand:
            if (!data) return false;
            *static_cast<bool*>(data) = false;
            return true;
        case kGetAudioVideoEnableCommand:
            if (!data) return false;
            *static_cast<unsigned*>(data) = RETRO_AV_ENABLE_VIDEO | RETRO_AV_ENABLE_AUDIO;
            return true;
        case kSetSystemAvInfoCommand: {
            if (!data) return false;
            const auto* info = static_cast<const retro_system_av_info*>(data);
            if (info->timing.fps >= 20.0 && info->timing.fps <= 240.0) {
                targetFps_.store(info->timing.fps, std::memory_order_release);
            }
            return true;
        }
        case kSetGeometryCommand:
        case kSetInputDescriptorsCommand:
        case kSetControllerInfoCommand:
        case kSetPerformanceLevelCommand:
        case kSetCoreOptionsDisplayCommand:
        case kSetAudioBufferStatusCommand:
        case kSetMinimumAudioLatencyCommand:
            return true;
        case kSetMessageCommand: {
            if (!data) return false;
            const auto* message = static_cast<const retro_message*>(data);
            if (message->msg) setMessage(message->msg);
            return true;
        }
        case RETRO_ENVIRONMENT_SHUTDOWN:
            setMessage("PPSSPP solicitou o encerramento do jogo.");
            stopRequested_.store(true, std::memory_order_release);
            return true;
        case kSetCoreOptionsCommand:
        case kSetCoreOptionsIntlCommand:
        case kSetCoreOptionsV2Command:
        case kSetCoreOptionsV2IntlCommand:
        case kSetCoreOptionsUpdateDisplayCommand:
            return false;
        default:
            return false;
    }
}

void LibretroHost::run() {
    active_ = this;
    bool coreInitialized = false;
    bool gameLoaded = false;
    try {
        if (!initEgl()) {
            logLifecycle("initEgl", sessionGeneration_.load(std::memory_order_acquire), false);
            const std::string error = lastMessage();
            markStartup(false, error.empty() ? "PSP: falha ao inicializar EGL." : error);
            goto cleanup;
        }
        logLifecycle("initEgl", sessionGeneration_.load(std::memory_order_acquire), true);
        if (!initPresenter()) {
            const std::string error = lastMessage();
            markStartup(false, error.empty() ? "PSP: falha ao inicializar o apresentador gráfico." : error);
            goto cleanup;
        }
        if (!loadApi()) {
            const std::string error = lastMessage();
            markStartup(false, error.empty() ? "PSP: falha ao carregar o PPSSPP." : error);
            goto cleanup;
        }

        api_.setEnvironment(&LibretroHost::environmentCallback);
        api_.setVideoRefresh(&LibretroHost::videoRefreshCallback);
        api_.setAudioSample(&LibretroHost::audioSampleCallback);
        api_.setAudioSampleBatch(&LibretroHost::audioBatchCallback);
        api_.setInputPoll(&LibretroHost::inputPollCallback);
        api_.setInputState(&LibretroHost::inputStateCallback);
        api_.init();
        coreInitialized = true;

        {
            retro_system_info systemInfo{};
            api_.getSystemInfo(&systemInfo);
            if (systemInfo.library_name && std::strcmp(systemInfo.library_name, "PPSSPP") != 0) {
                setMessage("O core carregado não é o PPSSPP esperado.");
                markStartup(false, lastMessage());
                goto cleanup;
            }
        }

        {
            retro_game_info gameInfo{};
            gameInfo.path = config_.romPath.c_str();
            gameInfo.data = nullptr;
            gameInfo.size = 0;
            gameInfo.meta = nullptr;
            if (!api_.loadGame(&gameInfo)) {
                logLifecycle("loadGame", sessionGeneration_.load(std::memory_order_acquire), false);
                markStartup(false, "PPSSPP recusou a imagem. Confira se ISO/CSO/PBP está íntegro.");
                goto cleanup;
            }
            logLifecycle("loadGame", sessionGeneration_.load(std::memory_order_acquire), true);
            gameLoaded = true;
            gameLoaded_.store(true, std::memory_order_release);
        }

        if (hwRender_.context_reset) {
            hwRender_.context_reset();
            hwContextInitialized_ = true;
        }

        if (api_.setControllerPortDevice) {
            api_.setControllerPortDevice(0, RETRO_DEVICE_JOYPAD);
        }
        {
            retro_system_av_info avInfo{};
            api_.getSystemAvInfo(&avInfo);
            if (avInfo.timing.fps >= 20.0 && avInfo.timing.fps <= 240.0) {
                targetFps_.store(avInfo.timing.fps, std::memory_order_release);
            }
        }

        startAudio();
        running_.store(true, std::memory_order_release);
        markStartup(true, "PPSSPP carregado • iniciando o jogo");
        {
            auto nextFrame = std::chrono::steady_clock::now();
            auto previousFrameStart = nextFrame;
            bool havePreviousFrame = false;
            while (!stopRequested_.load(std::memory_order_acquire)) {
                processSurfaceRequests();
                processStateRequests();
                processCheatRequests();
                // Detached (file picker/minimized) behaves like paused:
                // the game does not advance invisibly and no frame is
                // presented to a dead surface. The session stays alive.
                if (paused_.load(std::memory_order_acquire) ||
                    !surfaceAttached_.load(std::memory_order_acquire)) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(8));
                    nextFrame = std::chrono::steady_clock::now();
                    havePreviousFrame = false;
                    continue;
                }
                const auto frameStart = std::chrono::steady_clock::now();
                glBindFramebuffer(GL_FRAMEBUFFER, coreFramebuffer_);
                glViewport(0, 0, static_cast<GLsizei>(framebufferWidth_),
                    static_cast<GLsizei>(framebufferHeight_));
                api_.run();
                if (stopRequested_.load(std::memory_order_acquire)) break;
                // A detach may have been queued while retro_run ran;
                // honour it before presenting to the dying surface.
                processSurfaceRequests();
                if (surfaceAttached_.load(std::memory_order_acquire) &&
                    display_ != EGL_NO_DISPLAY && eglSurface_ != EGL_NO_SURFACE) {
                    presentFrame();
                    if (eglSwapBuffers(display_, eglSurface_) != EGL_TRUE) {
                        const EGLint swapErr = eglGetError();
                        __android_log_print(ANDROID_LOG_WARN, "OmniCore-PSP",
                            "lifecycle swapBuffers failed gen=%llu err=0x%x",
                            static_cast<unsigned long long>(sessionGeneration_.load(std::memory_order_acquire)),
                            static_cast<unsigned>(swapErr));
                        // Surface lost under us (picker/minimize race):
                        // detach and wait for reattach instead of killing
                        // the session and forcing a game reload.
                        // Preserve any newer pending attach already queued.
                        bool queuedDetach = false;
                        {
                            std::lock_guard<std::mutex> lock(surfaceMutex_);
                            if (pendingWindow_ == nullptr) {
                                detachPending_ = true;
                                queuedDetach = true;
                            }
                        }
                        processSurfaceRequests();
                        if (queuedDetach) {
                            std::lock_guard<std::mutex> lock(surfaceMutex_);
                            if (pendingWindow_ == nullptr &&
                                !surfaceAttached_.load(std::memory_order_acquire) &&
                                attachState_ == AttachState::Detached) {
                                lastAttachEglError_ = swapErr;
                                lastAttachError_ = "Falha ao apresentar frame (eglSwapBuffers).";
                            }
                        }
                        havePreviousFrame = false;
                        continue;
                    }
                    if (!firstSwapConfirmed_) {
                        firstSwapConfirmed_ = true;
                        std::lock_guard<std::mutex> lock(surfaceMutex_);
                        if (pendingWindow_ == nullptr && !detachPending_ &&
                            initialSurfaceGeneration_ == lastSurfaceGeneration_ &&
                            attachState_ == AttachState::Pending) {
                            attachState_ = AttachState::Attached;
                            attachResultSurfaceGeneration_ = initialSurfaceGeneration_;
                            lastAttachEglError_ = EGL_SUCCESS;
                            lastAttachError_.clear();
                        }
                    }
                } else {
                    havePreviousFrame = false;
                    continue;
                }
                {
                    // Perf meter: real presented frames and the work time
                    // (retro_run + present + swap). Relaxed atomics only,
                    // no allocation or locking in the frame path.
                    const auto workEnd = std::chrono::steady_clock::now();
                    const std::uint64_t workUs = static_cast<std::uint64_t>(
                        std::chrono::duration_cast<std::chrono::microseconds>(
                            workEnd - frameStart).count());
                    perfFrames_.fetch_add(1, std::memory_order_relaxed);
                    perfWorkUs_.fetch_add(workUs, std::memory_order_relaxed);
                    // First frame after start/attach/resume carries
                    // one-off costs; it must not become the "worst"
                    // frame or a phantom drop.
                    const bool skipWorst =
                        perfSkipWorst_.exchange(false, std::memory_order_relaxed);
                    if (!skipWorst) {
                        std::uint64_t worst =
                            perfWorstUs_.load(std::memory_order_relaxed);
                        while (workUs > worst &&
                               !perfWorstUs_.compare_exchange_weak(
                                   worst, workUs, std::memory_order_relaxed)) {
                        }
                    }
                    if (havePreviousFrame && !skipWorst) {
                        const double intervalMs =
                            std::chrono::duration<double, std::milli>(
                                frameStart - previousFrameStart).count();
                        const double periodMs =
                            1000.0 / std::clamp(
                                targetFps_.load(std::memory_order_acquire),
                                20.0, 240.0);
                        if (intervalMs > periodMs * 1.5) {
                            perfLateFrames_.fetch_add(
                                1, std::memory_order_relaxed);
                        }
                    }
                    previousFrameStart = frameStart;
                    havePreviousFrame = true;
                }
                const double fps = std::clamp(targetFps_.load(std::memory_order_acquire), 20.0, 240.0);
                const auto period = std::chrono::duration_cast<std::chrono::steady_clock::duration>(
                    std::chrono::duration<double>(1.0 / fps));
                nextFrame += period;
                const auto now = std::chrono::steady_clock::now();
                if (nextFrame > now) {
                    std::this_thread::sleep_until(nextFrame);
                } else if (now - nextFrame > period * 2) {
                    nextFrame = now;
                }
            }
        }
    } catch (const std::exception& error) {
        markStartup(false, std::string("Falha no runtime PSP: ") + error.what());
    } catch (...) {
        markStartup(false, "Falha inesperada no runtime PSP.");
    }

cleanup:
    logLifecycle("stop", sessionGeneration_.load(std::memory_order_acquire), true);
    gameLoaded_.store(false, std::memory_order_release);
    running_.store(false, std::memory_order_release);
    stateCondition_.notify_all();
    // Destroy the graphics context before retro_unload_game deletes it.
    if (hwContextInitialized_ && hwRender_.context_destroy && display_ != EGL_NO_DISPLAY) {
        hwRender_.context_destroy();
        hwContextInitialized_ = false;
    }
    if (gameLoaded && api_.unloadGame) {
        api_.unloadGame();
    }
    if (coreInitialized && api_.deinit) {
        api_.deinit();
    }
    stopAudio();
    destroyEgl();
    resetApi();
    active_ = nullptr;
    const std::string finalMessage = lastMessage();
    markStartup(
        false,
        finalMessage.empty() || finalMessage == "Carregando PPSSPP..."
            ? "PSP: falha ao inicializar o PPSSPP."
            : finalMessage);
}

bool LibretroHost::environmentCallback(unsigned cmd, void* data) {
    return active_ && active_->environment(cmd, data);
}

void LibretroHost::videoRefreshCallback(const void* data, unsigned, unsigned, std::size_t) {
    // PPSSPP is pinned to its OpenGL ES libretro backend. Its video callback
    // announces the hardware framebuffer; the PSP host swaps the EGL surface
    // after retro_run rather than uploading a software frame.
    if (!active_ || data == abi::RETRO_HW_FRAME_BUFFER_VALID || data == nullptr) return;
    active_->setMessage("PPSSPP enviou um frame de software inesperado; verifique o backend OpenGL.");
}

void LibretroHost::audioSampleCallback(std::int16_t left, std::int16_t right) {
    const std::int16_t sample[2] = {left, right};
    if (active_) active_->pushAudio(sample, 1);
}

std::size_t LibretroHost::audioBatchCallback(const std::int16_t* data, std::size_t frames) {
    if (!active_) return 0;
    return active_->pushAudio(data, frames);
}

void LibretroHost::inputPollCallback() {}

std::int16_t LibretroHost::inputStateCallback(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (!active_ || port != 0) return 0;
    if ((device & 0xFFu) == RETRO_DEVICE_JOYPAD) {
        if (id >= 16) return 0;
        return (active_->buttons_.load(std::memory_order_acquire) & (1u << id)) ? 1 : 0;
    }
    if ((device & 0xFFu) == RETRO_DEVICE_ANALOG) {
        if (index != RETRO_DEVICE_INDEX_ANALOG_LEFT) return 0;
        if (id == RETRO_DEVICE_ID_ANALOG_X) return active_->analogX_.load(std::memory_order_acquire);
        if (id == RETRO_DEVICE_ID_ANALOG_Y) return active_->analogY_.load(std::memory_order_acquire);
    }
    return 0;
}

std::uintptr_t LibretroHost::currentFramebufferCallback() {
    return active_ ? static_cast<std::uintptr_t>(active_->coreFramebuffer_) : 0;
}

abi::retro_proc_address_t LibretroHost::procAddressCallback(const char* symbol) {
    if (!symbol) return nullptr;
    return reinterpret_cast<abi::retro_proc_address_t>(eglGetProcAddress(symbol));
}

void LibretroHost::logCallback(enum retro_log_level level, const char* format, ...) {
    // Debug lines can arrive many times per frame; formatting and
    // writing them to logcat is measurable CPU/battery cost with no
    // user value in a release build. Warnings and errors still pass.
    if (!format || level == RETRO_LOG_DEBUG) return;
    char buffer[2048]{};
    va_list args;
    va_start(args, format);
    std::vsnprintf(buffer, sizeof(buffer), format, args);
    va_end(args);
    __android_log_write(androidPriority(level), "OmniCore-PPSSPP", buffer);
}

aaudio_data_callback_result_t LibretroHost::audioDataCallback(
    AAudioStream*, void* userData, void* audioData, int32_t numFrames) {
    auto* host = static_cast<LibretroHost*>(userData);
    if (host) host->mixAudio(static_cast<std::int16_t*>(audioData), numFrames);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

}  // namespace omnicore::psp
