cmake_minimum_required(VERSION 3.22)
project(suffered_call_audio LANGUAGES C CXX ASM)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_compile_options(-O2 -ffunction-sections -fdata-sections -Wno-nullability-completeness)

set(work "${CALL_AUDIO_WORK}")
set(inputs "${CALL_AUDIO_INPUTS}")
set(android_jni "${inputs}/TMessagesProj/jni")
set(rtc "${work}/webrtc")
set(tgcalls "${work}/tgcalls/tgcalls")
set(srtp "${work}/libsrtp")
set(sframe "${work}/sframe")
set(extra "${android_jni}/voip/third_party")

set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(ABSL_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(ABSL_ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(CAN_COMPILE_SME FALSE CACHE INTERNAL "")
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
# WebRTC's Opus encoder always calls OPUS_SET_DRED_DURATION (with 0 when DRED is off) and aborts
# unless Opus is built with DRED. The model weights are not compiled in (USE_WEIGHTS_FILE): WebRTC
# passes weights at run time if it has any and otherwise leaves DRED off, so the library stays small.
set(OPUS_DRED ON CACHE BOOL "" FORCE)
add_subdirectory("${work}/absl" absl EXCLUDE_FROM_ALL)
add_subdirectory("${work}/boringssl" boringssl EXCLUDE_FROM_ALL)
add_subdirectory("${work}/libyuv" libyuv EXCLUDE_FROM_ALL)
add_subdirectory("${work}/opus" opus EXCLUDE_FROM_ALL)
target_compile_definitions(opus PRIVATE USE_WEIGHTS_FILE)

set(shims "${CMAKE_CURRENT_BINARY_DIR}/include")
function(shim path source)
    cmake_path(GET path PARENT_PATH parent)
    file(MAKE_DIRECTORY "${shims}/third_party/${parent}")
    file(CREATE_LINK "${source}" "${shims}/third_party/${path}" SYMBOLIC)
endfunction()
shim("opus/src" "${work}/opus")
shim("libyuv" "${work}/libyuv")
shim("sframe/src" "${sframe}")
shim("libsrtp" "${srtp}")
shim("jni_zero" "${extra}/jni_zero")
shim("crc32c" "${extra}/crc32c")
shim("pffft" "${android_jni}/third_party/pffft")
shim("rnnoise" "${android_jni}/third_party/rnnoise")

file(GLOB srtp_sources CONFIGURE_DEPENDS
    "${srtp}/crypto/cipher/*.c" "${srtp}/crypto/hash/*.c" "${srtp}/crypto/kernel/*.c"
    "${srtp}/crypto/math/*.c" "${srtp}/crypto/replay/*.c" "${srtp}/srtp/*.c")
list(FILTER srtp_sources EXCLUDE REGEX "/(aes|aes_icm|hmac|sha1)\\.c$")
add_library(call_srtp STATIC ${srtp_sources})
target_include_directories(call_srtp PUBLIC
    "${srtp}" "${srtp}/config" "${srtp}/include" "${srtp}/crypto/include")
target_compile_definitions(call_srtp PRIVATE HAVE_CONFIG_H OPENSSL GCM PACKAGE_VERSION="2.6.0" PACKAGE_STRING="libsrtp-2.6.0"
    HAVE_STDLIB_H HAVE_STRING_H HAVE_STDINT_H HAVE_INTTYPES_H HAVE_INT16_T HAVE_INT32_T HAVE_INT8_T
    HAVE_UINT16_T HAVE_UINT32_T HAVE_UINT64_T HAVE_UINT8_T HAVE_ARPA_INET_H HAVE_NETINET_IN_H HAVE_SYS_TYPES_H HAVE_UNISTD_H)
target_compile_definitions(call_srtp PUBLIC LIBSRTP_HAVE_CRYPTEX)
target_link_libraries(call_srtp PRIVATE crypto)

set(SFRAME_CXX_NAMESPACE sframe)
configure_file("${sframe}/cmake/namespace.h.in" "${shims}/namespace.h" @ONLY)
add_library(call_sframe STATIC
    "${sframe}/src/crypto.cpp" "${sframe}/src/crypto_boringssl.cpp"
    "${sframe}/src/header.cpp" "${sframe}/src/result.cpp" "${sframe}/src/sframe.cpp")
target_include_directories(call_sframe PUBLIC "${sframe}/include" "${shims}")
target_compile_definitions(call_sframe PRIVATE BORINGSSL)
target_link_libraries(call_sframe PRIVATE crypto)

file(STRINGS "${inputs}/sources.txt" upstream_sources)
foreach(path IN LISTS upstream_sources)
    if(path MATCHES "^voip/webrtc/(.*)$")
        set(path "${CMAKE_MATCH_1}")
        if(path MATCHES "^sdk/android/" AND NOT path MATCHES
            "^sdk/android/(native_api/(base/|jni/|network_monitor/)|src/jni/(android_network_monitor\\.cc|audio_device/|environment\\.cc|jni_common\\.cc|jni_helpers\\.cc|jvm\\.cc|pc/logging\\.cc))")
            continue()
        endif()
        if(path MATCHES "^modules/(video_capture/linux/|video_coding/codecs/(h264/|interface/libvpx|vp8/|vp9/))" OR
            path MATCHES "(builtin_video_(encoder|decoder)_factory|internal_(encoder|decoder)_factory)\\.cc$")
            continue()
        endif()
        list(APPEND rtc_sources "${rtc}/${path}")
    elseif(path MATCHES "^tgcalls/tgcalls/(.*)$")
        set(path "${CMAKE_MATCH_1}")
        if(path MATCHES "^(desktop_capturer/|v2/InstanceV2(Impl|CompatImpl)\\.cpp)" OR
            (path MATCHES "^group/" AND NOT path MATCHES "^group/(GroupOpusDred|GroupExternalAudio)\\.cpp$"))
            continue()
        endif()
        list(APPEND tgcalls_sources "${tgcalls}/${path}")
    endif()
endforeach()
list(REMOVE_DUPLICATES rtc_sources)
list(APPEND tgcalls_sources "${tgcalls}/group/ScreencastSendParameters.cpp")

add_library(call_webrtc STATIC ${rtc_sources}
    "${rtc}/sdk/android/native_api/audio_device_module/audio_device_android.cc"
    "${rtc}/sdk/android/native_api/stacktrace/stacktrace.cc"
    "${rtc}/modules/video_coding/codecs/vp8/vp8_scalability.cc"
    "${rtc}/modules/video_coding/codecs/vp9/svc_config.cc"
    "${rtc}/common_audio/signal_processing/filter_ar_fast_q12.c"
    "${rtc}/common_audio/fir_filter_neon.cc"
    "${rtc}/common_audio/signal_processing/cross_correlation_neon.c"
    "${rtc}/common_audio/signal_processing/downsample_fast_neon.c"
    "${rtc}/common_audio/signal_processing/min_max_operations_neon.c"
    "${rtc}/common_audio/resampler/sinc_resampler_neon.cc"
    "${rtc}/common_audio/third_party/ooura/fft_size_128/ooura_fft_neon.cc"
    "${extra}/crc32c/src/crc32c_portable.cc"
    "${extra}/crc32c/src/crc32c.cc"
    "${extra}/jni_zero/common_apis.cc"
    "${extra}/jni_zero/default_conversions.cc"
    "${extra}/jni_zero/java_refs.cc"
    "${extra}/jni_zero/jni_zero.cc"
    "${extra}/jni_zero/logging.cc"
    "${android_jni}/third_party/pffft/src/fftpack.c"
    "${android_jni}/third_party/pffft/src/pffft.c"
    "${android_jni}/third_party/rnnoise/src/rnn_vad_weights.cc")
target_include_directories(call_webrtc PUBLIC
    "${rtc}" "${shims}" "${work}/libyuv/include" "${extra}/crc32c/src/include"
    "${extra}/jni_zero" "${android_jni}/voip/webrtc_generated" "${android_jni}/voip/webrtc_jni_generated")
target_compile_definitions(call_webrtc PUBLIC
    WEBRTC_POSIX WEBRTC_LINUX WEBRTC_ANDROID WEBRTC_ARCH_ARM64 WEBRTC_HAS_NEON
    WEBRTC_INCLUDE_INTERNAL_AUDIO_DEVICE WEBRTC_HAVE_DCSCTP WEBRTC_HAVE_SCTP
    WEBRTC_WITHOUT_RUST WEBRTC_NS_FLOAT WEBRTC_APM_DEBUG_DUMP=0 RTC_DISABLE_TRACE_EVENTS
    WEBRTC_OPUS_SUPPORT_120MS_PTIME=1 WEBRTC_OPUS_VARIABLE_COMPLEXITY=0
    ABSL_ALLOCATOR_NOTHROW=1 HAVE_NETINET_IN_H)
target_link_libraries(call_webrtc PUBLIC
    ssl crypto opus yuv call_srtp call_sframe log android OpenSLES z
    absl::base absl::strings absl::str_format absl::cord absl::synchronization
    absl::time absl::status absl::statusor absl::hash absl::flat_hash_map absl::flat_hash_set
    absl::flags absl::random_random absl::random_distributions absl::crc32c absl::log absl::check)

add_library(suffered_tgcalls SHARED ${tgcalls_sources} CallAudioPlatform.cpp CallAudio.cpp)
target_include_directories(suffered_tgcalls PRIVATE "${tgcalls}")
target_compile_definitions(suffered_tgcalls PRIVATE HAVE_WEBRTC_VIDEO)
target_link_libraries(suffered_tgcalls PRIVATE "$<LINK_LIBRARY:WHOLE_ARCHIVE,call_webrtc>")
target_link_options(suffered_tgcalls PRIVATE
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/tgcalls.exports" -Wl,--gc-sections)
set_property(TARGET suffered_tgcalls APPEND PROPERTY LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/tgcalls.exports")

add_library(suffered_call_audio SHARED CallAudioJni.cpp)
target_link_libraries(suffered_call_audio PRIVATE suffered_tgcalls)
target_link_options(suffered_call_audio PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)

set(cpufeatures "${CMAKE_ANDROID_NDK}/sources/android/cpufeatures")
if(NOT EXISTS "${cpufeatures}/cpu-features.c")
    set(cpufeatures "${ANDROID_NDK}/sources/android/cpufeatures")
endif()
target_sources(call_webrtc PRIVATE "${cpufeatures}/cpu-features.c")
set_property(SOURCE "${rtc}/rtc_base/cpu_info.cc" APPEND PROPERTY INCLUDE_DIRECTORIES "${cpufeatures}")
set_source_files_properties(
    "${extra}/crc32c/src/crc32c.cc" "${extra}/crc32c/src/crc32c_portable.cc"
    PROPERTIES INCLUDE_DIRECTORIES "${android_jni}")
