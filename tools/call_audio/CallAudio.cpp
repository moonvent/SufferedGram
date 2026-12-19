#include "CallAudio.h"

#include <algorithm>
#include <array>
#include <future>
#include <memory>

#include "api/environment/environment_factory.h"
#include "api/audio/audio_device.h"
#include "rtc_base/logging.h"
#include "rtc_base/ssl_adapter.h"
#include "rtc_base/thread.h"
#include "sdk/android/native_api/base/init.h"
#include "sdk/android/native_api/jni/application_context_provider.h"
#include "sdk/android/native_api/jni/jvm.h"
#include "StaticThreads.h"
#include "third-party/json11.hpp"
#include "v2/InstanceV2ReferenceImpl.h"

struct CallAudioHandle {
    std::unique_ptr<tgcalls::Instance> instance;
};

namespace {

jclass audioClass;
jmethodID createAudio;
jmethodID getAudioPointer;
jmethodID releaseAudio;

CallAudioState mapState(tgcalls::State state) {
    switch (state) {
        case tgcalls::State::Established: return CallAudioState::Connected;
        case tgcalls::State::Reconnecting: return CallAudioState::Reconnecting;
        case tgcalls::State::Failed: return CallAudioState::Failed;
        default: return CallAudioState::Connecting;
    }
}

}  // namespace

bool sg_call_initialize(JNIEnv* env, jobject context) {
    if (audioClass) return true;
    const auto utils = env->FindClass("org/webrtc/ContextUtils");
    if (!utils) return false;
    const auto initialize = env->GetStaticMethodID(utils, "initialize", "(Landroid/content/Context;)V");
    if (!initialize) return false;
    const auto audio = env->FindClass("dev/tgclient/calls/WebRtcCallAudio");
    if (!audio) return false;
    createAudio = env->GetStaticMethodID(audio, "create", "(Landroid/content/Context;Ljava/lang/Runnable;)Lorg/webrtc/audio/JavaAudioDeviceModule;");
    if (!createAudio) return false;
    const auto adm = env->FindClass("org/webrtc/audio/JavaAudioDeviceModule");
    if (!adm) return false;
    getAudioPointer = env->GetMethodID(adm, "getNative", "(J)J");
    if (!getAudioPointer) return false;
    releaseAudio = env->GetMethodID(adm, "release", "()V");
    if (!releaseAudio) return false;
    env->CallStaticVoidMethod(utils, initialize, context);
    if (env->ExceptionCheck() || !webrtc::InitializeSSL()) return false;
    JavaVM* vm = nullptr;
    if (env->GetJavaVM(&vm) != JNI_OK) return false;
    webrtc::InitAndroid(vm);
    tgcalls::Register<tgcalls::InstanceV2ReferenceImpl>();
    audioClass = static_cast<jclass>(env->NewGlobalRef(audio));
    return audioClass != nullptr;
}

JNIEnv* sg_call_attach() {
    return webrtc::AttachCurrentThreadIfNeeded();
}

CallAudioHandle* sg_call_start(
    JNIEnv* env, const CallAudioConfig* config, CallAudioCallbacks callbacks, jobject audioError) {
    const auto callbackLifetime = std::shared_ptr<void>(callbacks.user, callbacks.release);
    auto key = std::make_shared<std::array<uint8_t, tgcalls::EncryptionKey::kSize>>();
    std::copy_n(config->key, key->size(), key->begin());
    auto error = std::shared_ptr<_jobject>(env->NewGlobalRef(audioError), [](jobject ref) {
        sg_call_attach()->DeleteGlobalRef(ref);
    });
    if (!error) return nullptr;

    std::string parseError;
    const auto server = json11::Json::parse(config->serverConfig, parseError);
    const auto timeout = [&server](const char* name, double fallback) {
        const auto& value = server[name];
        return value.is_number() ? std::clamp(value.number_value() / 1000., 1., 120.) : fallback;
    };
    tgcalls::Descriptor descriptor{
        .version = config->version,
        .config = {
            .initializationTimeout = timeout("call_connect_timeout_ms", 20.),
            .receiveTimeout = timeout("call_packet_timeout_ms", 20.),
            .enableP2P = config->p2p,
            .allowTCP = config->tcp,
            .enableStunMarking = server["voip_enable_stun_marking"].bool_value(),
            .enableAEC = true,
            .enableNS = true,
            .maxApiLayer = config->maxLayer,
            .customParameters = config->customParameters,
        },
        .encryptionKey = tgcalls::EncryptionKey(std::move(key), config->outgoing),
        .stateUpdated = [callbacks, callbackLifetime](tgcalls::State state) {
            callbacks.state(callbacks.user, mapState(state));
        },
        .signalingDataEmitted = [callbacks, callbackLifetime](const std::vector<uint8_t>& signal) {
            callbacks.signal(callbacks.user, signal.data(), signal.size());
        },
        .createAudioDeviceModule = [error, callbacks, callbackLifetime](webrtc::TaskQueueFactory*) {
            auto* jni = sg_call_attach();
            const auto context = webrtc::GetAppContext(jni);
            const auto environment = webrtc::CreateEnvironment();
            const auto module = jni->CallStaticObjectMethod(audioClass, createAudio, context.obj(), error.get());
            webrtc::scoped_refptr<webrtc::AudioDeviceModule> result;
            if (module && !jni->ExceptionCheck()) {
                const auto pointer = jni->CallLongMethod(module, getAudioPointer, reinterpret_cast<jlong>(&environment));
                if (!jni->ExceptionCheck()) {
                    result = webrtc::scoped_refptr<webrtc::AudioDeviceModule>(
                        reinterpret_cast<webrtc::AudioDeviceModule*>(pointer));
                    jni->CallVoidMethod(module, releaseAudio);
                }
            }
            if (module) jni->DeleteLocalRef(module);
            if (jni->ExceptionCheck()) jni->ExceptionClear();
            if (!result) callbacks.state(callbacks.user, CallAudioState::Failed);
            return result;
        },
    };
    for (size_t i = 0; i < config->serverCount; ++i) {
        const auto& server = config->servers[i];
        descriptor.rtcServers.push_back({
            .id = static_cast<uint8_t>(server.reflectorId),
            .host = server.host,
            .port = static_cast<uint16_t>(server.port),
            .login = server.username,
            .password = server.password,
            .isTurn = server.turn,
            .isTcp = server.tcp,
        });
    }
    auto instance = tgcalls::Meta::Create(config->version, std::move(descriptor));
    if (!instance) return nullptr;
    webrtc::LogMessage::LogToDebug(webrtc::LS_NONE);
    instance->setMuteMicrophone(config->muted);
    return new CallAudioHandle{std::move(instance)};
}

void sg_call_signal(CallAudioHandle* call, const uint8_t* data, size_t size) {
    call->instance->receiveSignalingData(std::vector<uint8_t>(data, data + size));
}

void sg_call_mute(CallAudioHandle* call, bool muted) {
    call->instance->setMuteMicrophone(muted);
}

int64_t sg_call_stop(CallAudioHandle* handle) {
    std::unique_ptr<CallAudioHandle> call(handle);
    const auto relay = call->instance->getPreferredRelayId();
    std::promise<void> stopped;
    auto completion = stopped.get_future();
    call->instance->stop([&stopped](tgcalls::FinalState) { stopped.set_value(); });
    completion.wait();
    call->instance.reset();
    // ThreadLocalObject posts its destruction to the media thread.
    tgcalls::StaticThreads::getThreads()->getMediaThread()->BlockingCall([] {});
    return relay;
}
