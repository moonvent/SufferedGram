package dev.tgclient.calls;

import android.content.Context;
import androidx.annotation.Keep;
import org.webrtc.audio.JavaAudioDeviceModule;
import org.webrtc.audio.JavaAudioDeviceModule.AudioRecordStartErrorCode;
import org.webrtc.audio.JavaAudioDeviceModule.AudioTrackStartErrorCode;

@Keep
final class WebRtcCallAudio {
    private WebRtcCallAudio() {}

    static JavaAudioDeviceModule create(Context context, Runnable onError) {
        return JavaAudioDeviceModule.builder(context)
                .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
                .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
                .setAudioRecordErrorCallback(new JavaAudioDeviceModule.AudioRecordErrorCallback() {
                    @Override public void onWebRtcAudioRecordInitError(String message) { onError.run(); }
                    @Override public void onWebRtcAudioRecordStartError(AudioRecordStartErrorCode code, String message) {
                        onError.run();
                    }
                    @Override public void onWebRtcAudioRecordError(String message) { onError.run(); }
                })
                .setAudioTrackErrorCallback(new JavaAudioDeviceModule.AudioTrackErrorCallback() {
                    @Override public void onWebRtcAudioTrackInitError(String message) { onError.run(); }
                    @Override public void onWebRtcAudioTrackStartError(AudioTrackStartErrorCode code, String message) {
                        onError.run();
                    }
                    @Override public void onWebRtcAudioTrackError(String message) { onError.run(); }
                })
                .createAudioDeviceModule();
    }
}
