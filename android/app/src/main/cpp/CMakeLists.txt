cmake_minimum_required(VERSION 3.22)
project(tunnl CXX C)

# Sources come from native/deps.sh (pinned OpenVPN 3 core, asio, fmt, lz4, OpenSSL).
set(TP ${CMAKE_CURRENT_LIST_DIR}/../../../../../native/third_party)
get_filename_component(TP ${TP} ABSOLUTE)
if (NOT EXISTS ${TP}/openssl-arm64/lib/libcrypto.a)
    message(FATAL_ERROR "Native deps missing: run `make deps` (native/deps.sh) first.")
endif ()
if (NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "tunnl builds the engine for arm64-v8a only, not ${ANDROID_ABI}.")
endif ()

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(ssl STATIC IMPORTED)
set_target_properties(ssl PROPERTIES IMPORTED_LOCATION ${TP}/openssl-arm64/lib/libssl.a)
add_library(crypto STATIC IMPORTED)
set_target_properties(crypto PROPERTIES IMPORTED_LOCATION ${TP}/openssl-arm64/lib/libcrypto.a)

add_library(tunnl SHARED
        tunnl_jni.cpp
        ${TP}/openvpn3/client/ovpncli.cpp
        ${TP}/openvpn3/openvpn/crypto/data_epoch.cpp
        ${TP}/lz4/lib/lz4.c)

target_include_directories(tunnl PRIVATE
        ${TP}/asio/asio/include
        ${TP}/openvpn3
        ${TP}/openvpn3/client
        ${TP}/fmt/include
        ${TP}/lz4/lib
        ${TP}/openssl-arm64/include)

target_compile_definitions(tunnl PRIVATE
        ASIO_STANDALONE
        USE_ASIO
        USE_OPENSSL
        HAVE_LZ4
        FMT_HEADER_ONLY
        OPENVPN_CORE_API_VISIBILITY_HIDDEN
        OPENVPN_ALLOW_INSECURE_CERTPROFILE
        OPENSSL_SUPPRESS_DEPRECATED
        $<$<CONFIG:Release>:NDEBUG>)

# Speed: -O2 everywhere (asio and the data channel are hot), thin LTO, no exceptions turned off
# (the core uses them). Size: hidden symbols, gc-sections and identical-code folding.
target_compile_options(tunnl PRIVATE
        -O2 -fvisibility=hidden -fvisibility-inlines-hidden
        -ffunction-sections -fdata-sections
        -Wno-deprecated-declarations -Wno-unused-function -Wno-unused-variable
        -Wno-unused-private-field -Wno-sign-compare)

target_link_options(tunnl PRIVATE
        -Wl,--gc-sections -Wl,--icf=safe -Wl,--version-script=${CMAKE_CURRENT_LIST_DIR}/exports.map -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--pack-dyn-relocs=android
        $<$<CONFIG:Release>:-s>)

if (CMAKE_BUILD_TYPE STREQUAL "Release" OR CMAKE_BUILD_TYPE STREQUAL "RelWithDebInfo")
    set_property(TARGET tunnl PROPERTY INTERPROCEDURAL_OPTIMIZATION TRUE)
endif ()

target_link_libraries(tunnl PRIVATE ssl crypto log)
