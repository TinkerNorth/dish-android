// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "counted_heap.h"

#include <array>
#include <atomic>
#include <cstdlib>
#include <new>

namespace {

std::array<std::atomic<uint64_t>, THREAD_ROLE_COUNT> taken{};

void* allocate(const size_t size) noexcept {
    taken[static_cast<size_t>(currentThreadRole())].fetch_add(1);
    return std::malloc(size == 0 ? 1 : size);
}

void* take(const size_t size) {
    void* const at = allocate(size);
    if (at == nullptr) throw std::bad_alloc();
    return at;
}

} // namespace

uint64_t counted_heap::takenBy(const ThreadRole role) {
    return taken[static_cast<size_t>(role)].load();
}

void* operator new(const size_t size) { return take(size); }
void* operator new[](const size_t size) { return take(size); }
void* operator new(const size_t size, const std::nothrow_t&) noexcept {
    return allocate(size);
}
void* operator new[](const size_t size, const std::nothrow_t&) noexcept {
    return allocate(size);
}
void operator delete(void* at) noexcept { std::free(at); }
void operator delete[](void* at) noexcept { std::free(at); }
void operator delete(void* at, size_t) noexcept { std::free(at); }
void operator delete[](void* at, size_t) noexcept { std::free(at); }
void operator delete(void* at, const std::nothrow_t&) noexcept { std::free(at); }
void operator delete[](void* at, const std::nothrow_t&) noexcept { std::free(at); }
