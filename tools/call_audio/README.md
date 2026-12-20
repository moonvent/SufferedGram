# Call audio build

Run `tools/build_call_audio.sh` from the checkout you build. It uses Android NDK
30.0.16248370 and CMake 4.1.2 and caches sources and intermediate files in
`~/.cache/sufferedgram-voip`. It installs the ARM64 shared libraries in
`app/src/calls/jniLibs/arm64-v8a` and the matching WebRTC Java sources in
`app/src/calls/webrtcJava`. Both output directories are ignored by Git.

`tools/call_audio.version` identifies the exact upstream sources. The Android
pin supplies the WebRTC source list, generated JNI headers, public WebRTC Java
classes, and third-party WebRTC dependencies. The media engine is the tgcalls
reference implementation with this directory's Android platform adapter.
The WebRTC peer connection uses an Opus audio device and no video codec factories.

`libsuffered_tgcalls.so` is the LGPL-3.0 shared library. The app-owned JNI bridge
loads it through the C interface in `CallAudio.h`. To test a compatible
modified library, rebuild from the corresponding source, replace
`libsuffered_tgcalls.so` in the output directory, and rebuild the APK. The
license texts and dependency notices are in `app/src/main/assets/licenses`.

The app falls back to silent call signaling when the native engine is absent.
Every build includes calls, the Play bundle too, and `tools/build_play_bundle.sh`
refuses to build without these libraries. `-Pcalls=false` selects the stub and
omits the native libraries and their Java audio device classes.
