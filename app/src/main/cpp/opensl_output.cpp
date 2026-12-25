// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "opensl_output.h"

#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <dlfcn.h>

#include <array>

#include "log_port.h"
#include "queue_output.h"

namespace dish_screen {

namespace {

// Opened rather than linked, so a device that plays through AAudio never loads it.
struct OpenSl {
    decltype(&slCreateEngine) createEngine = nullptr;
    SLInterfaceID engine = nullptr;
    SLInterfaceID play = nullptr;
    SLInterfaceID queue = nullptr;
    SLInterfaceID configuration = nullptr;
    bool isWhole = false;
};

SLInterfaceID idNamed(void* library, const char* name) {
    const auto* const id = static_cast<const SLInterfaceID*>(dlsym(library, name));
    return id == nullptr ? nullptr : *id;
}

OpenSl load() {
    OpenSl sl;
    void* const library = dlopen("libOpenSLES.so", RTLD_NOW | RTLD_LOCAL);
    if (library == nullptr) return sl;
    sl.createEngine = reinterpret_cast<decltype(&slCreateEngine)>(dlsym(library, "slCreateEngine"));
    sl.engine = idNamed(library, "SL_IID_ENGINE");
    sl.play = idNamed(library, "SL_IID_PLAY");
    sl.queue = idNamed(library, "SL_IID_ANDROIDSIMPLEBUFFERQUEUE");
    sl.configuration = idNamed(library, "SL_IID_ANDROIDCONFIGURATION");
    sl.isWhole = sl.createEngine != nullptr && sl.engine != nullptr && sl.play != nullptr &&
                 sl.queue != nullptr && sl.configuration != nullptr;
    return sl;
}

const OpenSl& openSl() {
    static const OpenSl loaded = load();
    return loaded;
}

bool isFine(const SLresult result) { return result == SL_RESULT_SUCCESS; }

// Destroyed with what is made from it still alive, an object of OpenSL ES is undefined, so the
// members of a queue are declared in the order they are made.
class Object {
  public:
    Object() = default;
    ~Object() { destroy(); }
    Object(const Object&) = delete;
    Object& operator=(const Object&) = delete;

    SLObjectItf* into() { return &object_; }
    SLObjectItf get() const { return object_; }
    bool realize() { return isFine((*object_)->Realize(object_, SL_BOOLEAN_FALSE)); }
    template <typename Interface> bool find(const SLInterfaceID id, Interface& interface) {
        return isFine((*object_)->GetInterface(object_, id, static_cast<void*>(&interface)));
    }
    void destroy() {
        if (object_ != nullptr) (*object_)->Destroy(object_);
        object_ = nullptr;
    }

  private:
    SLObjectItf object_ = nullptr;
};

class OpenSlQueue final : public BurstQueue {
  public:
    ~OpenSlQueue() override { close(); }

    bool open(const uint32_t bursts, BurstCallbacks& callbacks) override {
        return makeEngine() && makePlayer(bursts) &&
               isFine((*queue_)->RegisterCallback(queue_, &onPlayed, &callbacks));
    }

    bool add(const int16_t* samples, const size_t bytes) override {
        return isFine((*queue_)->Enqueue(queue_, samples, static_cast<SLuint32>(bytes)));
    }

    bool play() override { return isFine((*play_)->SetPlayState(play_, SL_PLAYSTATE_PLAYING)); }

    void close() override {
        if (play_ != nullptr) (*play_)->SetPlayState(play_, SL_PLAYSTATE_STOPPED);
        play_ = nullptr;
        player_.destroy();
        queue_ = nullptr;
        mix_.destroy();
        engine_.destroy();
    }

  private:
    // Given what is never freed, and not this queue.
    static void onPlayed(SLAndroidSimpleBufferQueueItf, void* callbacks) {
        static_cast<BurstCallbacks*>(callbacks)->onTurn();
    }

    // The engine is made for each opening: while there is one, the system keeps a thread that wakes
    // ten times a second.
    bool makeEngine() {
        const OpenSl& sl = openSl();
        SLEngineItf engine = nullptr;
        const bool isMade =
            isFine(sl.createEngine(engine_.into(), 0, nullptr, 0, nullptr, nullptr)) &&
            engine_.realize() && engine_.find(sl.engine, engine) &&
            isFine((*engine)->CreateOutputMix(engine, mix_.into(), 0, nullptr, nullptr)) &&
            mix_.realize();
        engineCalls_ = engine;
        return isMade;
    }

    bool makePlayer(const uint32_t bursts) {
        const OpenSl& sl = openSl();
        SLDataLocator_AndroidSimpleBufferQueue from = {SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,
                                                       bursts};
        SLDataFormat_PCM pcm = {
            SL_DATAFORMAT_PCM,           static_cast<SLuint32>(SOUND_CHANNELS),
            SL_SAMPLINGRATE_48,          SL_PCMSAMPLEFORMAT_FIXED_16,
            SL_PCMSAMPLEFORMAT_FIXED_16, SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT,
            SL_BYTEORDER_LITTLEENDIAN};
        SLDataSource source = {&from, &pcm};
        SLDataLocator_OutputMix to = {SL_DATALOCATOR_OUTPUTMIX, mix_.get()};
        SLDataSink sink = {&to, nullptr};
        // An effect or a volume asked for here would keep the player off the fast path.
        const std::array<SLInterfaceID, 2> wanted = {sl.queue, sl.configuration};
        const std::array<SLboolean, 2> isNeeded = {SL_BOOLEAN_TRUE, SL_BOOLEAN_FALSE};
        if (!isFine((*engineCalls_)
                        ->CreateAudioPlayer(engineCalls_, player_.into(), &source, &sink,
                                            static_cast<SLuint32>(wanted.size()), wanted.data(),
                                            isNeeded.data()))) {
            return false;
        }
        askForTheFastPath();
        return player_.realize() && player_.find(sl.play, play_) && player_.find(sl.queue, queue_);
    }

    // Android 7.1 added the key. Before it a player at the device's own rate is put on the fast
    // path without being asked for it, and the call is refused without harm.
    void askForTheFastPath() {
        SLAndroidConfigurationItf configuration = nullptr;
        if (!player_.find(openSl().configuration, configuration)) return;
        const SLuint32 mode = SL_ANDROID_PERFORMANCE_LATENCY;
        (*configuration)
            ->SetConfiguration(configuration, SL_ANDROID_KEY_PERFORMANCE_MODE, &mode, sizeof(mode));
    }

    Object engine_;
    Object mix_;
    Object player_;
    SLEngineItf engineCalls_ = nullptr;
    SLPlayItf play_ = nullptr;
    SLAndroidSimpleBufferQueueItf queue_ = nullptr;
};

} // namespace

std::unique_ptr<SoundOutput> makeOpenSlOutput(const uint32_t deviceBurst) {
    if (!openSl().isWhole) return nullptr;
    return std::make_unique<QueueOutput>(std::make_unique<OpenSlQueue>(), deviceBurst);
}

} // namespace dish_screen
