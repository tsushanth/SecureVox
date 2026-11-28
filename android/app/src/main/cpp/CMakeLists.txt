cmake_minimum_required(VERSION 3.22.1)
project(securevox_whisper)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Optimization flags (avoid -ffast-math as ggml needs non-finite math)
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -DNDEBUG")

# 16 KB page size support (required by Google Play)
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

# whisper.cpp source directory
set(WHISPER_CPP_DIR ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp)

# Check if whisper.cpp exists
if(NOT EXISTS ${WHISPER_CPP_DIR}/src/whisper.cpp)
    message(FATAL_ERROR "whisper.cpp not found! Run ./setup_whisper.sh first.")
endif()

# ggml sources - adapted for newer whisper.cpp structure
set(GGML_SOURCES
    ${WHISPER_CPP_DIR}/ggml/src/ggml.c
    ${WHISPER_CPP_DIR}/ggml/src/ggml-alloc.c
    ${WHISPER_CPP_DIR}/ggml/src/ggml-backend.cpp
    ${WHISPER_CPP_DIR}/ggml/src/ggml-quants.c
    ${WHISPER_CPP_DIR}/ggml/src/ggml-aarch64.c
    ${WHISPER_CPP_DIR}/ggml/src/ggml-cpu.c
)

# One complete copy of the speech library (ggml + whisper + JNI bridge) per CPU feature level.
#
#   whisper_jni          plain ARMv8.0 NEON / ARMv7 NEON: runs on every phone. Always built.
#   whisper_jni_dotprod  arm64 only, -march=armv8.2-a+fp16+dotprod. ~25-30% faster on Cortex-A55 and newer. The compiler
#                        may emit dot-product / half-precision instructions anywhere in this copy, so it would die with
#                        SIGILL on a phone without them. It is NEVER loaded unless speed/NativeVariant.kt has proof
#                        (kernel hwcap and /proc/cpuinfo for every core), and a crash-loop guard switches it off for
#                        good if a run did not finish. The suffix keeps both copies' targets and output names distinct.
function(add_whisper_variant SUFFIX ARCH_FLAGS)
    add_library(ggml${SUFFIX} STATIC ${GGML_SOURCES})
    target_include_directories(ggml${SUFFIX} PUBLIC
        ${WHISPER_CPP_DIR}/ggml/include
        ${WHISPER_CPP_DIR}/ggml/src
    )
    target_compile_definitions(ggml${SUFFIX} PUBLIC
        GGML_USE_CPU
        _GNU_SOURCE
    )

    add_library(whisper${SUFFIX} STATIC ${WHISPER_CPP_DIR}/src/whisper.cpp)
    target_include_directories(whisper${SUFFIX} PUBLIC
        ${WHISPER_CPP_DIR}/include
        ${WHISPER_CPP_DIR}/src
        ${WHISPER_CPP_DIR}/ggml/include
        ${WHISPER_CPP_DIR}/ggml/src
    )
    target_link_libraries(whisper${SUFFIX} ggml${SUFFIX})

    add_library(whisper_jni${SUFFIX} SHARED whisper_jni.cpp)
    target_include_directories(whisper_jni${SUFFIX} PRIVATE
        ${WHISPER_CPP_DIR}/include
        ${WHISPER_CPP_DIR}/ggml/include
    )
    # 16 KB page size support (required by Google Play)
    target_link_options(whisper_jni${SUFFIX} PRIVATE "-Wl,-z,max-page-size=16384")
    target_link_libraries(whisper_jni${SUFFIX} whisper${SUFFIX} ggml${SUFFIX} android log)

    if(NOT "${ARCH_FLAGS}" STREQUAL "")
        foreach(t ggml${SUFFIX} whisper${SUFFIX} whisper_jni${SUFFIX})
            target_compile_options(${t} PRIVATE ${ARCH_FLAGS})
        endforeach()
    endif()
endfunction()

if(${ANDROID_ABI} STREQUAL "arm64-v8a")
    # ARM NEON support (baseline, every arm64 phone)
    add_whisper_variant("" "-march=armv8-a+fp+simd")
    # Dot-product build, selected at run time (see above)
    add_whisper_variant("_dotprod" "-march=armv8.2-a+fp16+dotprod")
elseif(${ANDROID_ABI} STREQUAL "armeabi-v7a")
    add_whisper_variant("" "-mfpu=neon;-mfloat-abi=softfp")
else()
    add_whisper_variant("" "")
endif()
