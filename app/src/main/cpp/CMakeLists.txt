cmake_minimum_required(VERSION 3.22.1)
project(utaloom_dac LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
include(FetchContent)

# Pinned upstream sources, built for the same ABI and page size as the JNI transports.
set(OBOE_DISABLE_CONVERSION ON CACHE BOOL "" FORCE)
FetchContent_Declare(oboe
    URL https://github.com/google/oboe/archive/refs/tags/1.11.0.tar.gz
    URL_HASH SHA256=0ccf2110640a2b4489f1c93a404f2978656b434d8c5dc9cb6258f9cc95c79b15)
FetchContent_Declare(libusb
    URL https://github.com/libusb/libusb/releases/download/v1.0.27/libusb-1.0.27.tar.bz2
    URL_HASH SHA256=ffaa41d741a8a3bee244ac8e54a72ea05bf2879663c098c82fc5757853441575)
FetchContent_MakeAvailable(oboe libusb)

# libusb's android/jni/libusb.mk source list and Android config.h.
add_library(usb_android STATIC
    ${libusb_SOURCE_DIR}/libusb/core.c
    ${libusb_SOURCE_DIR}/libusb/descriptor.c
    ${libusb_SOURCE_DIR}/libusb/hotplug.c
    ${libusb_SOURCE_DIR}/libusb/io.c
    ${libusb_SOURCE_DIR}/libusb/sync.c
    ${libusb_SOURCE_DIR}/libusb/strerror.c
    ${libusb_SOURCE_DIR}/libusb/os/linux_usbfs.c
    ${libusb_SOURCE_DIR}/libusb/os/events_posix.c
    ${libusb_SOURCE_DIR}/libusb/os/threads_posix.c
    ${libusb_SOURCE_DIR}/libusb/os/linux_netlink.c)
target_include_directories(usb_android
    PRIVATE ${libusb_SOURCE_DIR}/android ${libusb_SOURCE_DIR}/libusb/os
    PUBLIC ${libusb_SOURCE_DIR}/libusb)
target_compile_options(usb_android PRIVATE -O2 -fvisibility=hidden -pthread)
set_target_properties(usb_android PROPERTIES POSITION_INDEPENDENT_CODE ON)

add_library(utaloom_dac SHARED bitperfect/usb_transport.cpp bitperfect/exclusive_output.cpp)
target_compile_options(utaloom_dac PRIVATE -O2 -Wall -Wextra -fvisibility=hidden)
target_link_libraries(utaloom_dac PRIVATE usb_android oboe log)
set(exports "${CMAKE_CURRENT_SOURCE_DIR}/bitperfect/exports.map")
target_link_options(utaloom_dac PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--version-script,${exports}")
set_property(TARGET utaloom_dac APPEND PROPERTY LINK_DEPENDS "${exports}")
