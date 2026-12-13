cmake_minimum_required(VERSION 3.22.1)

project(meilox_native LANGUAGES C CXX ASM)

find_package(oboe REQUIRED CONFIG)
add_library(native_audio_output SHARED native_audio_output.cpp)
target_compile_features(native_audio_output PRIVATE cxx_std_17)
target_compile_options(native_audio_output PRIVATE -O3 -fvisibility=hidden)
target_link_libraries(native_audio_output oboe::oboe)

add_library(beatnet_native SHARED beatnet_native.cpp beatnet_weights.S jni_bridge.cpp)
set_property(SOURCE beatnet_weights.S PROPERTY OBJECT_DEPENDS
    ${CMAKE_CURRENT_SOURCE_DIR}/beatnet_weights.bin)
target_compile_features(beatnet_native PRIVATE cxx_std_17)
target_compile_options(beatnet_native PRIVATE
    -O3 -ffast-math -fvisibility=hidden -fdata-sections -ffunction-sections)
target_include_directories(beatnet_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_link_options(beatnet_native PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
set_target_properties(beatnet_native PROPERTIES
    CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
add_custom_command(TARGET beatnet_native POST_BUILD
    COMMAND ${CMAKE_STRIP} --strip-unneeded $<TARGET_FILE:beatnet_native>)

# Band-SCNet streaming STFT front/back end (ported from sing-for-android, GPL-3.0).
# The model runs in ONNX Runtime on the Kotlin side; this library only owns the
# deterministic 48 kHz STFT / overlap-add contract around it.
add_library(bandscnet_dsp SHARED
    sing/bandscnet_dsp.cpp
    sing/mask_dsp.cpp
    sing/bandscnet_jni.cpp
    sing/kissfft/kiss_fft.c
    sing/kissfft/kiss_fftr.c)
target_include_directories(bandscnet_dsp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/sing
    ${CMAKE_CURRENT_SOURCE_DIR}/sing/kissfft)
target_compile_features(bandscnet_dsp PRIVATE cxx_std_17)
target_compile_options(bandscnet_dsp PRIVATE
    -O3 -ffast-math -fvisibility=hidden -fdata-sections -ffunction-sections)
target_link_options(bandscnet_dsp PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
set_target_properties(bandscnet_dsp PROPERTIES
    CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
add_custom_command(TARGET bandscnet_dsp POST_BUILD
    COMMAND ${CMAKE_STRIP} --strip-unneeded $<TARGET_FILE:bandscnet_dsp>)
