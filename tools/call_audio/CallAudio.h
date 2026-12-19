#pragma once

#include <cstddef>
#include <cstdint>
#include <jni.h>

struct CallIceServer {
    const char* host;
    const char* username;
    const char* password;
    int port;
    int reflectorId;
    bool turn;
    bool tcp;
};

struct CallAudioConfig {
    const char* version;
    const char* serverConfig;
    const char* customParameters;
    const uint8_t* key;
    const CallIceServer* servers;
    size_t serverCount;
    int maxLayer;
    bool outgoing;
    bool p2p;
    bool tcp;
    bool muted;
};

enum class CallAudioState : int { Connecting, Connected, Reconnecting, Failed };

struct CallAudioHandle;
struct CallAudioCallbacks {
    void* user;
    void (*signal)(void*, const uint8_t*, size_t);
    void (*state)(void*, CallAudioState);
    void (*release)(void*);
};

extern "C" {
bool sg_call_initialize(JNIEnv*, jobject context);
JNIEnv* sg_call_attach();
CallAudioHandle* sg_call_start(JNIEnv*, const CallAudioConfig*, CallAudioCallbacks, jobject audioError);
void sg_call_signal(CallAudioHandle*, const uint8_t*, size_t);
void sg_call_mute(CallAudioHandle*, bool);
int64_t sg_call_stop(CallAudioHandle*);
}
