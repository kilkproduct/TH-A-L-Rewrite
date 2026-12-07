cmake_minimum_required(VERSION 3.22.1)
project(touhou_native LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
add_library(th06_validation SHARED jni_bridge.cpp th06_android_crash.cpp)
# The JNI bridge calls into the TH06 engine's storage adapter; archive/PE/font
# validation runs in libtouhou_rust.so (rust/launcher-core).

target_compile_options(th06_validation PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion)
target_link_options(th06_validation PRIVATE -Wl,-z,max-page-size=16384)

if(NOT TOUHOU_TOOLS_BIN)
    message(FATAL_ERROR
        "TOUHOU_TOOLS_BIN must point to the host touhou-tools binary "
        "(built from rust/Cargo.toml via buildHostTouhouTools in build.gradle).")
endif()

include(${CMAKE_CURRENT_SOURCE_DIR}/th07_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th06_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th09_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th10_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th11_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th12_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th13_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th14_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th15_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th16_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th17_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th18_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th19_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th20_engine.cmake)

# Cross-library reference: jni_bridge.cpp (libth06_validation.so) calls
# th06_android_storage_set_paths(), which lives in libmain.so.
target_link_libraries(th06_validation PRIVATE th06main)

include(CTest)
if(BUILD_TESTING AND NOT ANDROID)
    add_executable(pbg4_validator_test pbg4_validator.cpp pbg4_validator_test.cpp)
    target_include_directories(pbg4_validator_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_features(pbg4_validator_test PRIVATE cxx_std_17)
    target_compile_options(pbg4_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion)
    add_test(NAME pbg4_validator COMMAND pbg4_validator_test)
endif()
