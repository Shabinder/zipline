cmake_minimum_required(VERSION 3.4.1)

set(CMAKE_C_STANDARD 99)
set(CMAKE_CXX_STANDARD 11)

file(GLOB_RECURSE sources "../../native/*.c" "../../native/*.cpp")

add_library(quickjs SHARED ${sources})

# Compile the QuickJS interpreter loop and SIMD JNI string bridge at -O2 in release builds
# (JS_CallInternal is ~56% of CPU) while keeping Unicode/RegExp tables and C++ glue at -Os.
if(NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
  set_source_files_properties(
    "${CMAKE_CURRENT_SOURCE_DIR}/../../native/quickjs/quickjs.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/../../native/jni_string_util.c"
    PROPERTIES COMPILE_OPTIONS "-O2"
  )
endif()

target_link_libraries(quickjs)

target_link_options(quickjs PRIVATE "-Wl,-z,max-page-size=16384")
