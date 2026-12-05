cmake_minimum_required(VERSION 3.22)
project(dpks_llama LANGUAGES C CXX)
if(NOT ANDROID OR NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "Experimental DPKS generation requires Android arm64-v8a")
endif()
if(NOT IS_DIRECTORY "${LLAMA_SOURCE}/include")
    message(FATAL_ERROR "Supply the pinned llama.cpp checkout")
endif()
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach(flag LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES
        LLAMA_BUILD_SERVER LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_OPENSSL
        GGML_NATIVE GGML_OPENMP GGML_LLAMAFILE GGML_BACKEND_DL GGML_CPU_KLEIDIAI
        GGML_CPU_ALL_VARIANTS GGML_OPENMP_FETCH
        GGML_CUDA GGML_VULKAN GGML_RPC GGML_BLAS)
    set(${flag} OFF CACHE BOOL "" FORCE)
endforeach()
set(GGML_CPU_ARM_ARCH "armv8-a" CACHE STRING "Portable ARM64 baseline" FORCE)
add_subdirectory("${LLAMA_SOURCE}" llama-build EXCLUDE_FROM_ALL)
add_library(dpks_llama SHARED generation.cpp)
target_compile_features(dpks_llama PRIVATE cxx_std_17)
target_link_libraries(dpks_llama PRIVATE llama)

target_link_options(dpks_llama PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384" "-Wl,--no-undefined")
