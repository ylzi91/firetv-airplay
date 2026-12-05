cmake_minimum_required(VERSION 3.22)
project(airplayrx C)

set(UXPLAY ${CMAKE_CURRENT_SOURCE_DIR}/uxplay/lib)
set(PLIST ${CMAKE_CURRENT_SOURCE_DIR}/libplist)
set(OPENSSL ${CMAKE_CURRENT_SOURCE_DIR}/third_party/openssl/${ANDROID_ABI})

if(NOT EXISTS ${OPENSSL}/lib/libcrypto.a)
    message(FATAL_ERROR "Manca libcrypto per ${ANDROID_ABI}: esegui native-deps/build-openssl.sh")
endif()

add_compile_options(-ffunction-sections -fdata-sections)

add_library(crypto STATIC IMPORTED)
set_target_properties(crypto PROPERTIES
    IMPORTED_LOCATION ${OPENSSL}/lib/libcrypto.a
    INTERFACE_INCLUDE_DIRECTORIES ${OPENSSL}/include)

# libplist
file(GLOB PLIST_SOURCES ${PLIST}/src/*.c ${PLIST}/libcnary/*.c)
add_library(plist STATIC ${PLIST_SOURCES})
target_include_directories(plist
    PUBLIC ${PLIST}/include
    PRIVATE ${PLIST}/src ${PLIST}/libcnary/include ${CMAKE_CURRENT_SOURCE_DIR}/libplist-config)
target_compile_definitions(plist PUBLIC LIBPLIST_STATIC PRIVATE HAVE_CONFIG_H)

# UxPlay (cartella lib, non modificata). Il backend mDNS è in jni/dnssd_android.c.
file(GLOB UXPLAY_SOURCES
    ${UXPLAY}/*.c
    ${UXPLAY}/llhttp/*.c
    ${UXPLAY}/playfair/*.c
    ${UXPLAY}/fairplay_v2/*.c)
add_library(uxplay STATIC ${UXPLAY_SOURCES})
target_include_directories(uxplay PUBLIC ${UXPLAY} ${UXPLAY}/llhttp ${UXPLAY}/playfair ${UXPLAY}/fairplay_v2)
# stesse definizioni di lib/CMakeLists.txt di UxPlay
target_compile_definitions(uxplay PUBLIC
    STANDALONE __STDC_CONSTANT_MACROS __STDC_LIMIT_MACROS TARGET_POSIX _LINUX _REENTRANT
    _LARGEFILE64_SOURCE _FILE_OFFSET_BITS=64 NOHOLD PLIST_210 PLIST_230
    OPENSSL_API_COMPAT=0x10101000L)
target_link_libraries(uxplay PUBLIC plist crypto)

add_library(airplayrx SHARED jni/airplay_jni.c jni/dnssd_android.c)
target_link_libraries(airplayrx PRIVATE uxplay log)
target_link_options(airplayrx PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined)
