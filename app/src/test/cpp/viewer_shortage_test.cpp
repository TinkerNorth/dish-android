// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// A viewer on a device that runs out: whichever allocation or thread fails while a stream opens,
// the answer is false, nothing is left behind and the next stream opens.

#include <gtest/gtest.h>
#include <sodium.h>

#include <cstdint>
#include <cstdlib>
#include <memory>
#include <new>
#include <utility>

#include "screen_host.h"
#include "screen_viewer.h"
#include "screen_viewer_rig.h"
#include "viewer_stand_ins.h"

#if defined(__SANITIZE_ADDRESS__) || defined(__SANITIZE_THREAD__)
#define THREADS_ARE_THE_SANITIZERS 1
#elif defined(__has_feature)
#if __has_feature(address_sanitizer) || __has_feature(thread_sanitizer)
#define THREADS_ARE_THE_SANITIZERS 1
#endif
#endif

#ifndef THREADS_ARE_THE_SANITIZERS
#include <dlfcn.h>
#include <pthread.h>
#endif

namespace {

constexpr int64_t PLENTY = INT64_MAX;

// What this thread may still have.
thread_local int64_t allocationsLeft = PLENTY;

bool mayHave(int64_t& left) noexcept {
    if (left == PLENTY) return true;
    if (left == 0) return false;
    --left;
    return true;
}

void* take(const size_t size) noexcept {
    return mayHave(allocationsLeft) ? std::malloc(size == 0 ? 1 : size) : nullptr;
}
void* take(const size_t size, const std::align_val_t alignment) noexcept {
    const auto to = static_cast<size_t>(alignment);
    return mayHave(allocationsLeft) ? std::aligned_alloc(to, (size + to - 1) / to * to) : nullptr;
}
void* orThrow(void* const at) {
    if (at == nullptr) throw std::bad_alloc();
    return at;
}

} // namespace

// Keep every replacement operator new/delete out-of-line so the optimizer never inlines only one
// side of a new/delete pair into a caller and triggers -Wmismatched-new-delete against malloc/free.
[[gnu::noinline]] void* operator new(const size_t size) { return orThrow(take(size)); }
[[gnu::noinline]] void* operator new[](const size_t size) { return orThrow(take(size)); }
[[gnu::noinline]] void* operator new(const size_t size, const std::nothrow_t&) noexcept {
    return take(size);
}
[[gnu::noinline]] void* operator new[](const size_t size, const std::nothrow_t&) noexcept {
    return take(size);
}
[[gnu::noinline]] void* operator new(const size_t size, const std::align_val_t to) {
    return orThrow(take(size, to));
}
[[gnu::noinline]] void* operator new[](const size_t size, const std::align_val_t to) {
    return orThrow(take(size, to));
}
[[gnu::noinline]] void* operator new(const size_t size, const std::align_val_t to,
                                     const std::nothrow_t&) noexcept {
    return take(size, to);
}
[[gnu::noinline]] void* operator new[](const size_t size, const std::align_val_t to,
                                       const std::nothrow_t&) noexcept {
    return take(size, to);
}
[[gnu::noinline]] void operator delete(void* at) noexcept { std::free(at); }
[[gnu::noinline]] void operator delete[](void* at) noexcept { std::free(at); }
void operator delete(void* at, size_t) noexcept { ::operator delete(at); }
void operator delete[](void* at, size_t) noexcept { ::operator delete[](at); }
void operator delete(void* at, const std::nothrow_t&) noexcept { ::operator delete(at); }
void operator delete[](void* at, const std::nothrow_t&) noexcept { ::operator delete[](at); }
[[gnu::noinline]] void operator delete(void* at, std::align_val_t) noexcept { std::free(at); }
[[gnu::noinline]] void operator delete[](void* at, std::align_val_t) noexcept { std::free(at); }
void operator delete(void* at, size_t, std::align_val_t to) noexcept { ::operator delete(at, to); }
void operator delete[](void* at, size_t, std::align_val_t to) noexcept {
    ::operator delete[](at, to);
}
void operator delete(void* at, std::align_val_t to, const std::nothrow_t&) noexcept {
    ::operator delete(at, to);
}
void operator delete[](void* at, std::align_val_t to, const std::nothrow_t&) noexcept {
    ::operator delete[](at, to);
}

#ifndef THREADS_ARE_THE_SANITIZERS
namespace {
thread_local int64_t threadsLeft = PLENTY;
}

extern "C" int pthread_create(pthread_t* thread, const pthread_attr_t* attr, void* (*body)(void*),
                              void* argument) {
    using Create = int (*)(pthread_t*, const pthread_attr_t*, void* (*)(void*), void*);
    static const auto real = reinterpret_cast<Create>(dlsym(RTLD_NEXT, "pthread_create"));
    return mayHave(threadsLeft) ? real(thread, attr, body, argument) : EAGAIN;
}
#endif

namespace {

using namespace dish_screen;
using namespace std::chrono_literals;

class Shortage : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    stand_ins::Seen seen;
    std::unique_ptr<ScreenViewer> viewer = ScreenViewer::bind([](ANativeWindow*) {});
    uint32_t streams = 0;

    bool openWith(int64_t& left, const int64_t allowed) {
        const screen_rig::Stream stream(++streams, viewer->salt());
        const StreamOffer offer = stream.offer(400000, 1);
        ViewerParts parts{std::make_unique<stand_ins::InstantDecoder>(seen),
                          std::make_unique<stand_ins::NoSound>(seen)};
        sockaddr_in host{};
        host.sin_family = AF_INET;
        host.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        host.sin_port = htons(9);
        left = allowed;
        const bool isOpen = viewer->open(offer, host, std::move(parts));
        left = PLENTY;
        return isOpen;
    }

    // Fails the first thing asked for, then the second, until a stream needs no more. How many it
    // needed.
    int64_t failEach(int64_t& left) {
        viewer->setWindow(stand_ins::windowAt(1));
        for (int64_t allowed = 0; allowed < 200; ++allowed) {
            if (openWith(left, allowed)) return allowed;
            EXPECT_EQ(viewer->read().phase, ViewerPhase::Opening);
            EXPECT_EQ(seen.window.load(), nullptr);
            // Nothing reads the window now, so taking it away has nothing to wait for.
            const auto before = std::chrono::steady_clock::now();
            viewer->setWindow(nullptr);
            EXPECT_LT(std::chrono::steady_clock::now() - before, 500ms);
            viewer->setWindow(stand_ins::windowAt(1));
        }
        return -1;
    }
};

} // namespace

TEST_F(Shortage, AStreamThatFindsNoMemoryIsNotOpenedAndTheNextOneIs) {
    // FrameStore::ParityPool pools 3 parity buffers instead of 16 per-slot buffers (-13 heap
    // allocations on cold open, bringing total open allocations from ~40 down to 27). failEach
    // still exercises OOM recovery across every single allocation site during ScreenViewer::open.
    EXPECT_GT(failEach(allocationsLeft), 20);
    EXPECT_TRUE(
        screen_rig::eventually([&] { return seen.window.load() == stand_ins::windowAt(1); }));
}

#ifndef THREADS_ARE_THE_SANITIZERS
TEST_F(Shortage, AStreamThatFindsNoThreadIsNotOpenedAndTheNextOneIs) {
    // The receiver's and the picture's. A stream without a thread for its sound is a silent one.
    EXPECT_GE(failEach(threadsLeft), 2);
    EXPECT_TRUE(
        screen_rig::eventually([&] { return seen.window.load() == stand_ins::windowAt(1); }));
}
#endif
