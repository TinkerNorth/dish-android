# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
#
# libsodium's AES-256-GCM, for the media lane (satellite docs/contract.md, "The media lane"). It has
# no software form: libsodium runs it on the processor's AES instructions or answers that it cannot,
# so these are the defines its own configure sets where the compiler has the instructions, plus the
# ones its processor check needs. armeabi-v7a gets none and reports it as unavailable, and a stream
# there is sealed with ChaCha20-Poly1305.
function(dish_enable_sodium_aes target)
    if(ANDROID_ABI)
        set(processor "${ANDROID_ABI}")
    else()
        set(processor "${CMAKE_SYSTEM_PROCESSOR}")
    endif()
    if(processor MATCHES "^(arm64-v8a|aarch64|arm64)$")
        target_compile_definitions(${target} PRIVATE
            HAVE_ARMCRYPTO=1)
        # How Linux and Android say what the processor can do. A Mac has no such header.
        if(NOT APPLE)
            target_compile_definitions(${target} PRIVATE HAVE_SYS_AUXV_H=1 HAVE_GETAUXVAL=1)
        endif()
    elseif(processor MATCHES "^(x86_64|AMD64)$" AND NOT WIN32)
        target_compile_definitions(${target} PRIVATE
            HAVE_CPUID=1
            HAVE_MMINTRIN_H=1
            HAVE_EMMINTRIN_H=1
            HAVE_PMMINTRIN_H=1
            HAVE_TMMINTRIN_H=1
            HAVE_SMMINTRIN_H=1
            HAVE_AVXINTRIN_H=1
            HAVE_WMMINTRIN_H=1)
        # The processor check reads XGETBV through inline assembly under this name. For that one file
        # only: elsewhere it switches curve25519 to assembly this build does not list.
        set_property(SOURCE "${SODIUM_SRC}/sodium/runtime.c" APPEND PROPERTY
            COMPILE_DEFINITIONS HAVE_AVX_ASM=1)
    endif()
endfunction()
