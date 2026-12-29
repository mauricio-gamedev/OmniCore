#pragma once

#include "psp_libretro_abi.h"

#include <aaudio/AAudio.h>
#include <android/native_window.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>

#include <array>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <chrono>
#include <thread>
#include <memory>
#include <unordered_map>
#include <utility>
#include <vector>

namespace omnicore::psp {

struct RuntimeConfig {
    std::string romPath;
    std::string systemDir;
    std::string saveDir;
    unsigned internalResolution = 1;
    // User-selected PPSSPP libretro core options ("key=value" pairs),
    // applied over the core defaults at registration time. Safety options
    // (OpenGL backend, JIT, frame skip off) always win over this map.
    std::unordered_map<std::string, std::string> coreOptions;
};

class LibretroHost final {
public:
    enum class AttachState : int {
        Idle = 0,
        Pending = 1,
        Attached = 2,
        Failed = 3,
        Detached = 4
    };

    static LibretroHost& instance();

    bool hasCore();
    // Starts a session and returns its generation (>0), or 0 on failure.
    // Every later call for this session carries the generation, so a late
    // stop/pause/request from a previous Activity can never kill or
    // disturb a newer session in the same :psp process.
    std::uint64_t start(ANativeWindow* window, RuntimeConfig config,
                        std::uint64_t initialSurfaceGeneration = 0);
    // generation == 0 forces a stop (destructor/internal use only).
    void stop(std::uint64_t generation = 0);
    // Surface detach/reattach: opening the cheat.db file picker (or any
    // screen over the game) destroys the Android surface. The session,
    // core and EGL context survive; only the EGL window surface is
    // swapped, on the emulation thread between frames. Neither call
    // blocks waiting for the emulation thread.
    bool attachSurface(ANativeWindow* window, std::uint64_t generation,
                       std::uint64_t surfaceGeneration = 0);
    void detachSurface(std::uint64_t generation, std::uint64_t surfaceGeneration = 0);
    // Returns "state|surfaceGeneration|eglError|detail" for the current session.
    std::string attachStatus(std::uint64_t generation) const;
    void setPaused(bool paused, std::uint64_t generation = 0);
    void setButton(unsigned retroPadId, bool pressed);
    void setAnalog(float x, float y);
    // Blocking savestate requests, executed on the emulation thread between
    // frames (never concurrently with retro_run). Safe to call while paused.
    bool saveState(const std::string& path, std::uint64_t generation = 0);
    bool loadState(const std::string& path, std::uint64_t generation = 0);
    // Blocking CWCheat application through the core's real libretro
    // cheat API (retro_cheat_reset + retro_cheat_set), executed on the
    // emulation thread between frames. Each entry is (enabled, code)
    // where code is space-separated "_L 0xADDR 0xVALUE" lines.
    bool applyCheats(const std::vector<std::pair<bool, std::string>>& cheats,
                    std::uint64_t generation = 0);

    bool running() const { return running_.load(std::memory_order_acquire); }
    std::string lastMessage() const;
    // Merges live core options and flags them for the core to re-read on
    // the next retro_run (RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE).
    // Restart-only and safety options are ignored here.
    void updateCoreOptions(const std::unordered_map<std::string, std::string>& options,
                           std::uint64_t generation = 0);
    // Real presented-FPS / frame-time summary since the previous call.
    // Reading it resets the measurement window; cost is a few atomic
    // exchanges, so polling it twice a second is effectively free.
    std::string perfStats();

private:
    struct Api {
        void* handle = nullptr;
        unsigned (*apiVersion)() = nullptr;
        void (*setEnvironment)(retro_environment_t) = nullptr;
        void (*setVideoRefresh)(retro_video_refresh_t) = nullptr;
        void (*setAudioSample)(retro_audio_sample_t) = nullptr;
        void (*setAudioSampleBatch)(retro_audio_sample_batch_t) = nullptr;
        void (*setInputPoll)(retro_input_poll_t) = nullptr;
        void (*setInputState)(retro_input_state_t) = nullptr;
        void (*setControllerPortDevice)(unsigned, unsigned) = nullptr;
        void (*init)() = nullptr;
        void (*deinit)() = nullptr;
        void (*getSystemInfo)(retro_system_info*) = nullptr;
        void (*getSystemAvInfo)(retro_system_av_info*) = nullptr;
        bool (*loadGame)(const retro_game_info*) = nullptr;
        void (*unloadGame)() = nullptr;
        void (*run)() = nullptr;
        std::size_t (*serializeSize)() = nullptr;
        bool (*serialize)(void*, std::size_t) = nullptr;
        bool (*unserialize)(const void*, std::size_t) = nullptr;
        void (*cheatReset)() = nullptr;
        void (*cheatSet)(unsigned, bool, const char*) = nullptr;
    };

    static constexpr std::size_t kAudioCapacityFrames = 32768;

    LibretroHost() = default;
    ~LibretroHost();
    LibretroHost(const LibretroHost&) = delete;
    LibretroHost& operator=(const LibretroHost&) = delete;

    void stopLocked();
    bool isCurrentSession(std::uint64_t generation) const;
    void processSurfaceRequests();
    void resetPerfWindow();
    bool loadApi();
    void resetApi();
    bool initEgl();
    bool initPresenter();
    void presentFrame(EGLSurface targetSurface = EGL_NO_SURFACE);
    bool configureCoreFramebuffer(bool depth, bool stencil);
    void destroyPresenter();
    void destroyEgl();
    void startAudio();
    void stopAudio();
    void mixAudio(std::int16_t* destination, int32_t frames);
    std::size_t pushAudio(const std::int16_t* samples, std::size_t frames);
    void run();
    struct StateRequest {
        bool save = true;
        std::string path;
        bool done = false;
        bool success = false;
    };
    bool requestState(bool save, const std::string& path);
    void processStateRequests();
    struct CheatRequest {
        std::vector<std::pair<bool, std::string>> cheats;
        bool done = false;
        bool success = false;
    };
    void processCheatRequests();
    bool writeStateFile(const std::string& path);
    bool readStateFile(const std::string& path);
    void markStartup(bool success, const std::string& message);
    void setMessage(const std::string& message);
    bool environment(unsigned cmd, void* data);
    void registerOptions(const retro_variable* variables);
    const char* optionValue(const char* key);

    static bool environmentCallback(unsigned cmd, void* data);
    static void videoRefreshCallback(const void* data, unsigned width, unsigned height, std::size_t pitch);
    static void audioSampleCallback(std::int16_t left, std::int16_t right);
    static std::size_t audioBatchCallback(const std::int16_t* data, std::size_t frames);
    static void inputPollCallback();
    static std::int16_t inputStateCallback(unsigned port, unsigned device, unsigned index, unsigned id);
    static std::uintptr_t currentFramebufferCallback();
    static abi::retro_proc_address_t procAddressCallback(const char* symbol);
    static void logCallback(enum retro_log_level level, const char* format, ...);
    static aaudio_data_callback_result_t audioDataCallback(
        AAudioStream* stream, void* userData, void* audioData, int32_t numFrames);

    Api api_;
    RuntimeConfig config_;
    ANativeWindow* window_ = nullptr;
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLConfig eglConfig_ = nullptr;
    EGLSurface eglSurface_ = EGL_NO_SURFACE;
    // 1x1 pbuffer kept current while the window surface is detached, so
    // the EGL context (and every GL object the core created) stays alive
    // without an Android surface.
    EGLSurface pbufferSurface_ = EGL_NO_SURFACE;
    EGLContext eglContext_ = EGL_NO_CONTEXT;
    std::atomic<bool> surfaceAttached_{false};
    bool firstSwapConfirmed_ = false;
    mutable std::mutex surfaceMutex_;
    ANativeWindow* pendingWindow_ = nullptr;
    std::uint64_t pendingSurfaceGeneration_ = 0;
    bool detachPending_ = false;
    std::uint64_t pendingDetachSurfaceGeneration_ = 0;
    std::uint64_t initialSurfaceGeneration_ = 0;
    std::uint64_t lastSurfaceGeneration_ = 0;
    AttachState attachState_ = AttachState::Idle;
    std::uint64_t attachResultSurfaceGeneration_ = 0;
    EGLint lastAttachEglError_ = EGL_SUCCESS;
    std::string lastAttachError_;
    GLuint coreFramebuffer_ = 0;
    GLuint coreTexture_ = 0;
    GLuint coreDepthBuffer_ = 0;
    GLuint presenterProgram_ = 0;
    GLint presenterPosition_ = -1;
    GLint presenterTexCoord_ = -1;
    GLint presenterSampler_ = -1;
    unsigned framebufferWidth_ = 480;
    unsigned framebufferHeight_ = 272;
    abi::retro_hw_render_callback hwRender_{};
    bool hwContextInitialized_ = false;

    // Serializes start/stop across Activities in the :psp process: a new
    // session can never assign thread_ while a previous stop() is still
    // joining it (the old exit/re-enter black screen).
    std::mutex lifecycleMutex_;
    std::atomic<std::uint64_t> sessionGeneration_{0};
    std::thread thread_;
    std::atomic<bool> stopRequested_{false};
    std::atomic<bool> paused_{false};
    std::atomic<bool> running_{false};
    std::atomic<std::uint16_t> buttons_{0};
    std::atomic<std::int16_t> analogX_{0};
    std::atomic<std::int16_t> analogY_{0};
    std::atomic<double> targetFps_{59.94};

    AAudioStream* audioStream_ = nullptr;
    std::array<std::int16_t, kAudioCapacityFrames * 2> audioRing_{};
    std::atomic<std::uint32_t> audioRead_{0};
    std::atomic<std::uint32_t> audioWrite_{0};

    mutable std::mutex messageMutex_;
    std::string message_ = "OmniCore PSP runtime parado";
    std::mutex startupMutex_;
    std::condition_variable startupCondition_;
    bool startupComplete_ = false;
    bool startupSuccess_ = false;
    std::atomic<bool> gameLoaded_{false};
    std::mutex stateMutex_;
    std::condition_variable stateCondition_;
    // Shared ownership: if a blocking request times out, the emulation
    // thread may still hold the request; it must never dangle.
    std::shared_ptr<StateRequest> pendingState_;
    std::shared_ptr<CheatRequest> pendingCheats_;
    std::mutex optionMutex_;
    std::unordered_map<std::string, std::string> options_;
    std::atomic<bool> optionsUpdated_{false};

    // Perf meter counters, written only by the emulation/audio threads
    // with relaxed atomics (no allocation, no lock in the frame path).
    std::atomic<std::uint64_t> perfFrames_{0};
    std::atomic<std::uint64_t> perfWorkUs_{0};
    std::atomic<std::uint64_t> perfWorstUs_{0};
    std::atomic<std::uint64_t> perfLateFrames_{0};
    std::atomic<std::uint64_t> audioUnderrunFrames_{0};
    std::atomic<std::uint64_t> audioDroppedFrames_{0};
    std::atomic<bool> perfSkipWorst_{true};
    std::mutex perfMutex_;
    std::chrono::steady_clock::time_point perfWindowStart_{};

    static LibretroHost* active_;
};

}  // namespace omnicore::psp
