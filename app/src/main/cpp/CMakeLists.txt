cmake_minimum_required(VERSION 3.22.1)
project(mp3_studio_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)
find_library(Z_LIB z)

# Optional prebuilt locations (populated by GitHub Actions NDK build or local prebuilt setup)
if(NOT FFMPEG_CORE_DIR AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/ffmpeg-6.1.2")
    set(FFMPEG_CORE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/ffmpeg-6.1.2")
endif()

if(NOT FFMPEG_CONV_DIR AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/ffmpeg-6.1.0")
    set(FFMPEG_CONV_DIR "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/ffmpeg-6.1.0")
endif()

if(NOT LAME_DIR AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/lame")
    set(LAME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/lame")
endif()

set(COMMON_CXX_FLAGS
    -O3
    -fPIC
    -fvisibility=hidden
    -Wall
    -Wextra
    -Wno-unused-parameter
)

set(COMMON_LINK_OPTIONS
    -Wl,-z,max-page-size=16384
    -Wl,--exclude-libs,ALL
    -Wl,--gc-sections
)

# ------------------------------------------------------------------------------
# 1. Core Native Library: libffmpeg.so (FFmpeg 6.1.2 + LAME) -> Cut, Merge, Split
# ------------------------------------------------------------------------------
add_library(ffmpeg SHARED
    ffmpeglib.cpp
)

target_compile_options(ffmpeg PRIVATE ${COMMON_CXX_FLAGS})
target_link_options(ffmpeg PRIVATE ${COMMON_LINK_OPTIONS})

if(FFMPEG_CORE_DIR AND EXISTS "${FFMPEG_CORE_DIR}/include/libavformat/avformat.h")
    message(STATUS "Linking libffmpeg.so against FFmpeg 6.1.2 at ${FFMPEG_CORE_DIR}")
    target_compile_definitions(ffmpeg PRIVATE HAVE_FFMPEG=1)
    target_include_directories(ffmpeg PRIVATE "${FFMPEG_CORE_DIR}/include")
    if(LAME_DIR AND EXISTS "${LAME_DIR}/include")
        target_include_directories(ffmpeg PRIVATE "${LAME_DIR}/include")
    endif()

    set(CORE_LIBS "")
    foreach(lib_name avfilter avformat avcodec swresample avutil)
        if(EXISTS "${FFMPEG_CORE_DIR}/lib/lib${lib_name}.a")
            list(APPEND CORE_LIBS "${FFMPEG_CORE_DIR}/lib/lib${lib_name}.a")
        endif()
    endforeach()
    if(LAME_DIR AND EXISTS "${LAME_DIR}/lib/libmp3lame.a")
        list(APPEND CORE_LIBS "${LAME_DIR}/lib/libmp3lame.a")
    endif()

    target_link_libraries(ffmpeg PRIVATE
        ${CORE_LIBS}
        ${Z_LIB}
        m
        ${LOG_LIB}
        ${ANDROID_LIB}
    )
else()
    message(WARNING "FFMPEG_CORE_DIR not found; building libffmpeg.so in stub-safe mode.")
    target_link_libraries(ffmpeg PRIVATE
        m
        ${LOG_LIB}
        ${ANDROID_LIB}
    )
endif()

# ------------------------------------------------------------------------------
# 2. Converter Native Library: libabrconverter.so (FFmpeg 6.1.0 + LAME) -> MP3 Transcode
# ------------------------------------------------------------------------------
add_library(abrconverter SHARED
    ffmpeglib_converter.cpp
)

target_compile_options(abrconverter PRIVATE ${COMMON_CXX_FLAGS})
target_link_options(abrconverter PRIVATE ${COMMON_LINK_OPTIONS})

if(FFMPEG_CONV_DIR AND EXISTS "${FFMPEG_CONV_DIR}/include/libavformat/avformat.h")
    message(STATUS "Linking libabrconverter.so against FFmpeg 6.1.0 at ${FFMPEG_CONV_DIR}")
    target_compile_definitions(abrconverter PRIVATE HAVE_FFMPEG=1)
    target_include_directories(abrconverter PRIVATE "${FFMPEG_CONV_DIR}/include")
    if(LAME_DIR AND EXISTS "${LAME_DIR}/include")
        target_include_directories(abrconverter PRIVATE "${LAME_DIR}/include")
    endif()

    set(CONV_LIBS "")
    foreach(lib_name avformat avcodec swresample avutil)
        if(EXISTS "${FFMPEG_CONV_DIR}/lib/lib${lib_name}.a")
            list(APPEND CONV_LIBS "${FFMPEG_CONV_DIR}/lib/lib${lib_name}.a")
        endif()
    endforeach()
    if(LAME_DIR AND EXISTS "${LAME_DIR}/lib/libmp3lame.a")
        list(APPEND CONV_LIBS "${LAME_DIR}/lib/libmp3lame.a")
    endif()

    target_link_libraries(abrconverter PRIVATE
        ${CONV_LIBS}
        ${Z_LIB}
        m
        ${LOG_LIB}
        ${ANDROID_LIB}
    )
else()
    message(WARNING "FFMPEG_CONV_DIR not found; building libabrconverter.so in stub-safe mode.")
    target_link_libraries(abrconverter PRIVATE
        m
        ${LOG_LIB}
        ${ANDROID_LIB}
    )
endif()
