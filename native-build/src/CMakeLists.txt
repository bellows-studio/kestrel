cmake_minimum_required(VERSION 3.22)
project(kestrel_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# LLAMA_DIR is passed in by the workflow (path to a llama.cpp checkout)
if(NOT LLAMA_DIR)
  message(FATAL_ERROR "Pass -DLLAMA_DIR=<path to llama.cpp>")
endif()

set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
add_subdirectory(${LLAMA_DIR} llama.cpp)

# mtmd = llama.cpp's multimodal (vision) library. It lives in tools/, which the workflow
# switches off, so add just that one folder if the main build did not already.
if(NOT TARGET mtmd)
  add_subdirectory(${LLAMA_DIR}/tools/mtmd mtmd)
endif()

add_library(kestrel_jni SHARED kestrel_jni.cpp)
target_include_directories(kestrel_jni PRIVATE
  ${LLAMA_DIR}/include ${LLAMA_DIR}/ggml/include ${LLAMA_DIR}/tools/mtmd)
target_link_libraries(kestrel_jni PRIVATE llama mtmd log)
