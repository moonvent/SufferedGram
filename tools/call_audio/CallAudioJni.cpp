#include "CallAudio.h"

#include <array>
#include <memory>
#include <string>
#include <vector>

namespace {

struct JavaCall {
    jobject callback;
    jmethodID signal;
    jmethodID state;
};

struct ServerStrings {
    std::string host;
    std::string username;
    std::string password;
};

std::string readString(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

void emitSignal(void* user, const uint8_t* data, size_t size) {
    const auto call = static_cast<JavaCall*>(user);
    auto* env = sg_call_attach();
    auto packet = env->NewByteArray(static_cast<jsize>(size));
    if (packet) {
        env->SetByteArrayRegion(packet, 0, static_cast<jsize>(size), reinterpret_cast<const jbyte*>(data));
        env->CallVoidMethod(call->callback, call->signal, packet);
        env->DeleteLocalRef(packet);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void emitState(void* user, CallAudioState state) {
    const auto call = static_cast<JavaCall*>(user);
    auto* env = sg_call_attach();
    env->CallVoidMethod(call->callback, call->state, static_cast<jint>(state));
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void releaseCallback(void* user) {
    std::unique_ptr<JavaCall> call(static_cast<JavaCall*>(user));
    sg_call_attach()->DeleteGlobalRef(call->callback);
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_tgclient_calls_CallAudioJni_initialize(JNIEnv* env, jobject, jobject context) {
    const auto initialized = sg_call_initialize(env, context);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return initialized;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_tgclient_calls_CallAudioJni_start(
    JNIEnv* env, jobject, jobject callback, jobject onAudioError, jstring version,
    jbyteArray key, jboolean outgoing, jboolean p2p, jboolean tcp, jint maxLayer,
    jstring serverConfig, jstring parameters, jboolean muted,
    jobjectArray servers) {
    std::array<uint8_t, 256> keyBytes{};
    if (env->GetArrayLength(key) != keyBytes.size()) return 0;
    env->GetByteArrayRegion(key, 0, keyBytes.size(), reinterpret_cast<jbyte*>(keyBytes.data()));

    const auto count = env->GetArrayLength(servers);
    std::vector<ServerStrings> strings(count);
    std::vector<CallIceServer> ice;
    ice.reserve(count);
    if (count) {
        auto first = env->GetObjectArrayElement(servers, 0);
        const auto serverClass = env->GetObjectClass(first);
        env->DeleteLocalRef(first);
        const auto host = env->GetFieldID(serverClass, "host", "Ljava/lang/String;");
        const auto username = env->GetFieldID(serverClass, "username", "Ljava/lang/String;");
        const auto password = env->GetFieldID(serverClass, "password", "Ljava/lang/String;");
        const auto port = env->GetFieldID(serverClass, "port", "I");
        const auto reflector = env->GetFieldID(serverClass, "reflectorId", "I");
        const auto turn = env->GetFieldID(serverClass, "turn", "Z");
        const auto isTcp = env->GetFieldID(serverClass, "tcp", "Z");
        if (env->ExceptionCheck()) return 0;

        const auto read = [&](jobject object, jfieldID field) {
            const auto value = static_cast<jstring>(env->GetObjectField(object, field));
            const auto result = readString(env, value);
            env->DeleteLocalRef(value);
            return result;
        };
        for (jsize i = 0; i < count; ++i) {
            const auto server = env->GetObjectArrayElement(servers, i);
            auto& text = strings[i];
            text = {read(server, host), read(server, username), read(server, password)};
            ice.push_back({
                text.host.c_str(), text.username.c_str(), text.password.c_str(),
                env->GetIntField(server, port), env->GetIntField(server, reflector),
                env->GetBooleanField(server, turn) == JNI_TRUE, env->GetBooleanField(server, isTcp) == JNI_TRUE,
            });
            env->DeleteLocalRef(server);
        }
    }

    const auto callbackClass = env->GetObjectClass(callback);
    const auto signal = env->GetMethodID(callbackClass, "signal", "([B)V");
    const auto state = env->GetMethodID(callbackClass, "state", "(I)V");
    if (env->ExceptionCheck()) return 0;
    auto holder = std::make_unique<JavaCall>(JavaCall{env->NewGlobalRef(callback), signal, state});
    if (!holder->callback) return 0;

    const auto libraryVersion = readString(env, version);
    const auto settings = readString(env, serverConfig);
    const auto customParameters = readString(env, parameters);
    const CallAudioConfig config{
        libraryVersion.c_str(), settings.c_str(), customParameters.c_str(), keyBytes.data(), ice.data(), ice.size(),
        maxLayer, outgoing == JNI_TRUE, p2p == JNI_TRUE, tcp == JNI_TRUE, muted == JNI_TRUE,
    };
    return reinterpret_cast<jlong>(sg_call_start(
        env, &config, {holder.release(), emitSignal, emitState, releaseCallback}, onAudioError));
}

extern "C" JNIEXPORT void JNICALL
Java_dev_tgclient_calls_CallAudioJni_signal(JNIEnv* env, jobject, jlong handle, jbyteArray data) {
    const auto size = env->GetArrayLength(data);
    if (!size) return;
    std::vector<uint8_t> bytes(size);
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (!env->ExceptionCheck()) sg_call_signal(reinterpret_cast<CallAudioHandle*>(handle), bytes.data(), bytes.size());
}

extern "C" JNIEXPORT void JNICALL
Java_dev_tgclient_calls_CallAudioJni_mute(JNIEnv*, jobject, jlong handle, jboolean muted) {
    sg_call_mute(reinterpret_cast<CallAudioHandle*>(handle), muted == JNI_TRUE);
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_tgclient_calls_CallAudioJni_stop(JNIEnv*, jobject, jlong handle) {
    return sg_call_stop(reinterpret_cast<CallAudioHandle*>(handle));
}
