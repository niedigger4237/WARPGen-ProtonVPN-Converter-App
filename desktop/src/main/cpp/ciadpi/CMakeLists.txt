cmake_minimum_required(VERSION 3.22)
project(ciadpi_embedded C)
if(NOT WIN32 OR NOT MINGW)
    message(FATAL_ERROR "The embedded upstream build requires MinGW Windows")
endif()
get_filename_component(SHARED_NATIVE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../shared/native" ABSOLUTE)
set(CIADPI_UPSTREAM "${SHARED_NATIVE}/byedpi-windows")
if(NOT EXISTS "${CIADPI_UPSTREAM}/main.c")
    message(FATAL_ERROR "Missing vendored Windows ByeDPI source")
endif()
# Keep the upstream forwarding loop. Generate a DLL-only source overlay
# for TransmitFile ownership; the vendored source stays untouched.
# proxy.c is included by the lifecycle wrapper to access static on_accept.
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
    "${CIADPI_UPSTREAM}/desync.c" "${CIADPI_UPSTREAM}/conev.c")
include("${CMAKE_CURRENT_SOURCE_DIR}/fake_overlay.cmake")
if(NOT EXISTS "${JAVA_HOME}/include/jni.h" OR NOT EXISTS "${JAVA_HOME}/include/win32/jni_md.h")
    message(FATAL_ERROR "Set JAVA_HOME to a Windows JDK")
endif()
add_library(ciadpi SHARED embedded.c ciadpi_jni.c "${SHARED_NATIVE}/warp_dpi_arguments.c"
    "${CIADPI_UPSTREAM}/main.c"
    "${CIADPI_UPSTREAM}/win_service.c"
    "${CIADPI_UPSTREAM}/packets.c"
    "${CMAKE_CURRENT_BINARY_DIR}/conev_embedded.c"
    "${CMAKE_CURRENT_BINARY_DIR}/desync_embedded.c"
    "${CIADPI_UPSTREAM}/mpool.c"
    "${CIADPI_UPSTREAM}/extend.c")
target_include_directories(ciadpi PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}" "${SHARED_NATIVE}" "${CIADPI_UPSTREAM}" "${JAVA_HOME}/include" "${JAVA_HOME}/include/win32")
target_compile_definitions(ciadpi PRIVATE CIADPI_BUILD _WIN32_WINNT=0x0602 _DEFAULT_SOURCE main=ciadpi_upstream_main)
set_target_properties(ciadpi PROPERTIES PREFIX "" C_STANDARD 99 C_STANDARD_REQUIRED YES)
target_link_libraries(ciadpi PRIVATE ws2_32 mswsock)
target_link_options(ciadpi PRIVATE -static-libgcc)
add_executable(ciadpi_lifecycle_test lifecycle_test.c "${CIADPI_UPSTREAM}/packets.c")
target_include_directories(ciadpi_lifecycle_test PRIVATE "${CIADPI_UPSTREAM}")
target_link_libraries(ciadpi_lifecycle_test PRIVATE ciadpi ws2_32 psapi)
enable_testing()
add_test(NAME original_ciadpi_dll_lifecycle COMMAND ciadpi_lifecycle_test)
add_test(NAME original_ciadpi_dll_overlapped COMMAND ciadpi_lifecycle_test overlapped)
add_test(NAME original_ciadpi_dll_resources COMMAND ciadpi_lifecycle_test resources)
set_tests_properties(original_ciadpi_dll_lifecycle original_ciadpi_dll_overlapped PROPERTIES TIMEOUT 60)
set_tests_properties(original_ciadpi_dll_resources PROPERTIES TIMEOUT 180)
