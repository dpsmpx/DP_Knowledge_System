cmake_minimum_required(VERSION 3.22)
project(dpks_m5_reference LANGUAGES C CXX)

find_package(Git REQUIRED)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)
set(LLAMA_SOURCE "" CACHE PATH "Clean local llama.cpp checkout")
if(NOT EXISTS "${LLAMA_SOURCE}/include/llama.h")
    message(FATAL_ERROR "Pass -DLLAMA_SOURCE=/path/to/llama.cpp")
endif()
execute_process(COMMAND "${GIT_EXECUTABLE}" rev-parse HEAD WORKING_DIRECTORY "${LLAMA_SOURCE}"
    OUTPUT_VARIABLE revision OUTPUT_STRIP_TRAILING_WHITESPACE COMMAND_ERROR_IS_FATAL ANY)
execute_process(COMMAND "${GIT_EXECUTABLE}" status --porcelain --untracked-files=all
    WORKING_DIRECTORY "${LLAMA_SOURCE}" OUTPUT_VARIABLE dirty COMMAND_ERROR_IS_FATAL ANY)
if(NOT revision STREQUAL "d3146f2b56c2db4711ac8391871c9e529d1946d7" OR dirty)
    message(FATAL_ERROR "Expected a clean checkout at the Android llama.cpp revision")
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach(flag LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES
        LLAMA_BUILD_SERVER LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_OPENSSL
        GGML_NATIVE GGML_OPENMP GGML_LLAMAFILE GGML_BACKEND_DL GGML_CPU_KLEIDIAI
        GGML_CPU_ALL_VARIANTS GGML_OPENMP_FETCH GGML_CUDA GGML_VULKAN GGML_RPC GGML_BLAS
        GGML_METAL GGML_ACCELERATE)
    set(${flag} OFF CACHE BOOL "" FORCE)
endforeach()
add_subdirectory("${LLAMA_SOURCE}" llama-build EXCLUDE_FROM_ALL)
add_executable(dpks-m5-reference main.cpp)
target_compile_features(dpks-m5-reference PRIVATE cxx_std_17)
target_link_libraries(dpks-m5-reference PRIVATE llama OpenSSL::Crypto)
