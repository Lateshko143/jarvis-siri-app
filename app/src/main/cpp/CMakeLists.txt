cmake_minimum_required(VERSION 3.22.1)
project("jarvis_llama")

# llama.cpp source GitHub Actions par clone hoga
set(LLAMA_DIR "${CMAKE_SOURCE_DIR}/llama.cpp")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_DIR} llama_build)

add_library(jarvis_llama SHARED native-lib.cpp)

find_library(log-lib log)

target_include_directories(jarvis_llama PRIVATE ${LLAMA_DIR}/include ${LLAMA_DIR}/ggml/include)
target_link_libraries(jarvis_llama llama ${log-lib})
