# The engine behind the offline conversation: llama.cpp (MIT licence), one exact version, plus the small bridge in talk.cpp.
cmake_minimum_required(VERSION 3.22)
project(spartantalk C CXX)
set(CMAKE_CXX_STANDARD 17)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
if(ANDROID)
    # TalkNet.supported() checks that the phone has these before the library is loaded
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

include(FetchContent)
FetchContent_Declare(llama URL https://github.com/ggml-org/llama.cpp/archive/7b923e60af99239b876f33c192b736623ab573cf.tar.gz)
FetchContent_MakeAvailable(llama)

add_library(spartantalk SHARED talk.cpp)
target_link_libraries(spartantalk PRIVATE llama)
if(ANDROID)
    # nothing of it is visible to the app's other native libraries
    target_link_options(spartantalk PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)
endif()
