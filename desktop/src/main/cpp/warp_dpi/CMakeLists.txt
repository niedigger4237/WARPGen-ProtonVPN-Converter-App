cmake_minimum_required(VERSION 3.22)
project(warp_dpi_windows C)
if(NOT WIN32 OR NOT CMAKE_SIZEOF_VOID_P EQUAL 8)
    message(FATAL_ERROR "Windows x64 MinGW toolchain required")
endif()
if(NOT EXISTS "${JAVA_HOME}/include/jni.h" OR NOT EXISTS "${JAVA_HOME}/include/win32/jni_md.h")
    message(FATAL_ERROR "Set JAVA_HOME to a Windows JDK")
endif()
set(JNI_INCLUDE_DIRS "${JAVA_HOME}/include" "${JAVA_HOME}/include/win32")
get_filename_component(SHARED_NATIVE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../shared/native" ABSOLUTE)
set(ENGINE_SOURCES windows_engine.c
    "${SHARED_NATIVE}/warp_dpi_arguments.c"
    "${SHARED_NATIVE}/byedpi/main.c" "${SHARED_NATIVE}/byedpi/proxy.c"
    "${SHARED_NATIVE}/byedpi/conev.c" "${SHARED_NATIVE}/byedpi/desync.c"
    "${SHARED_NATIVE}/byedpi/extend.c" "${SHARED_NATIVE}/byedpi/mpool.c"
    "${SHARED_NATIVE}/byedpi/packets.c")
add_library(warp_dpi_windows SHARED windows_jni.c ${ENGINE_SOURCES})
target_include_directories(warp_dpi_windows PRIVATE "${SHARED_NATIVE}" ${JNI_INCLUDE_DIRS})
target_compile_features(warp_dpi_windows PRIVATE c_std_11)
target_compile_definitions(warp_dpi_windows PRIVATE _WIN32_WINNT=0x0602 WIN32_LEAN_AND_MEAN)
target_link_libraries(warp_dpi_windows PRIVATE ws2_32 mswsock)
target_link_options(warp_dpi_windows PRIVATE -static-libgcc)
set_target_properties(warp_dpi_windows PROPERTIES PREFIX "")

enable_testing()
add_executable(warp_dpi_windows_test windows_transport_test.c ${ENGINE_SOURCES})
target_include_directories(warp_dpi_windows_test PRIVATE "${SHARED_NATIVE}")
target_compile_features(warp_dpi_windows_test PRIVATE c_std_11)
target_compile_definitions(warp_dpi_windows_test PRIVATE _WIN32_WINNT=0x0602 WIN32_LEAN_AND_MEAN WARP_DPI_SELFTEST)
target_link_libraries(warp_dpi_windows_test PRIVATE ws2_32 mswsock)
target_link_options(warp_dpi_windows_test PRIVATE -static-libgcc)
add_test(NAME windows_transport COMMAND warp_dpi_windows_test)
set_tests_properties(windows_transport PROPERTIES TIMEOUT 30)
