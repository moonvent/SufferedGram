# The WebRTC SDK invokes Java callbacks by class and method name.
-keep,allowoptimization class org.webrtc.** { *; }
-keep,allowoptimization class org.jni_zero.** { *; }
