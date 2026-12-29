// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "counted_heap.h"

#include <array>
#include <atomic>
#include <cerrno>
#include <cstdlib>
#include <new>
#ifdef _WIN32
#include <malloc.h>
#endif

// AddressSanitizer and ThreadSanitizer have a malloc of their own, which is not to be replaced.
#if defined(__SANITIZE_ADDRESS__) || defined(__SANITIZE_THREAD__)
#define HEAP_IS_THE_SANITIZERS 1
#elif defined(__has_feature)
#if __has_feature(address_sanitizer) || __has_feature(thread_sanitizer)
#define HEAP_IS_THE_SANITIZERS 1
#endif
#endif

namespace {

std::array<std::atomic<uint64_t>, THREAD_ROLE_COUNT> taken{};

void count() noexcept { taken[static_cast<size_t>(currentThreadRole())].fetch_add(1); }

} // namespace

uint64_t counted_heap::takenBy(const ThreadRole role) {
    return taken[static_cast<size_t>(role)].load();
}

// Intercepting C malloc via __libc_* symbols is glibc-specific; under sanitizers or on non-glibc
// hosts (such as Windows MinGW), count C++ operator new allocations directly instead.
#if defined(HEAP_IS_THE_SANITIZERS) || !defined(__GLIBC__)

bool counted_heap::seesMalloc() { return false; }

namespace {

void* allocate(const size_t size) noexcept {
    count();
    return std::malloc(size == 0 ? 1 : size);
}
void* allocate(const size_t size, const std::align_val_t alignment) noexcept {
    count();
    const auto to = static_cast<size_t>(alignment);
    const size_t padded = (size + to - 1) / to * to;
#ifdef _WIN32
    return _aligned_malloc(padded == 0 ? to : padded, to);
#else
    return std::aligned_alloc(to, padded == 0 ? to : padded);
#endif
}
void freeAligned(void* const at) noexcept {
#ifdef _WIN32
    _aligned_free(at);
#else
    std::free(at);
#endif
}
void* orThrow(void* const at) {
    if (at == nullptr) throw std::bad_alloc();
    return at;
}

} // namespace

void* operator new(const size_t size) { return orThrow(allocate(size)); }
void* operator new[](const size_t size) { return orThrow(allocate(size)); }
void* operator new(const size_t size, const std::nothrow_t&) noexcept { return allocate(size); }
void* operator new[](const size_t size, const std::nothrow_t&) noexcept { return allocate(size); }
void* operator new(const size_t size, const std::align_val_t to) {
    return orThrow(allocate(size, to));
}
void* operator new[](const size_t size, const std::align_val_t to) {
    return orThrow(allocate(size, to));
}
void* operator new(const size_t size, const std::align_val_t to, const std::nothrow_t&) noexcept {
    return allocate(size, to);
}
void* operator new[](const size_t size, const std::align_val_t to, const std::nothrow_t&) noexcept {
    return allocate(size, to);
}
void operator delete(void* at) noexcept { std::free(at); }
void operator delete[](void* at) noexcept { std::free(at); }
void operator delete(void* at, size_t) noexcept { std::free(at); }
void operator delete[](void* at, size_t) noexcept { std::free(at); }
void operator delete(void* at, const std::nothrow_t&) noexcept { std::free(at); }
void operator delete[](void* at, const std::nothrow_t&) noexcept { std::free(at); }
void operator delete(void* at, std::align_val_t) noexcept { freeAligned(at); }
void operator delete[](void* at, std::align_val_t) noexcept { freeAligned(at); }
void operator delete(void* at, size_t, std::align_val_t) noexcept { freeAligned(at); }
void operator delete[](void* at, size_t, std::align_val_t) noexcept { freeAligned(at); }
void operator delete(void* at, std::align_val_t, const std::nothrow_t&) noexcept {
    freeAligned(at);
}
void operator delete[](void* at, std::align_val_t, const std::nothrow_t&) noexcept {
    freeAligned(at);
}

#else

bool counted_heap::seesMalloc() { return true; }

// Every operator new and every C library, Opus among them, ends in one of these.
extern "C" {
void* __libc_malloc(size_t);
void* __libc_calloc(size_t, size_t);
void* __libc_realloc(void*, size_t);
void* __libc_memalign(size_t, size_t);

void* malloc(const size_t size) {
    count();
    return __libc_malloc(size);
}
void* calloc(const size_t n, const size_t size) {
    count();
    return __libc_calloc(n, size);
}
void* realloc(void* at, const size_t size) {
    count();
    return __libc_realloc(at, size);
}
void* aligned_alloc(const size_t alignment, const size_t size) {
    count();
    return __libc_memalign(alignment, size);
}
int posix_memalign(void** out, const size_t alignment, const size_t size) {
    count();
    *out = __libc_memalign(alignment, size);
    return *out == nullptr ? ENOMEM : 0;
}
}

#endif
