#include "platform/PlatformInterface.h"
#include "VideoCapturerInterface.h"

#include "sdk/android/native_api/network_monitor/network_monitor.h"

namespace tgcalls {
namespace {

class CallAudioPlatform final : public PlatformInterface {
public:
    std::unique_ptr<webrtc::NetworkMonitorFactory> createNetworkMonitorFactory() override {
        return webrtc::CreateAndroidNetworkMonitorFactory();
    }

    std::unique_ptr<webrtc::VideoEncoderFactory> makeVideoEncoderFactory(bool, bool) override { return {}; }
    std::unique_ptr<webrtc::VideoDecoderFactory> makeVideoDecoderFactory() override { return {}; }
    bool supportsEncoding(const std::string&) override { return false; }
    webrtc::scoped_refptr<webrtc::VideoTrackSourceInterface> makeVideoSource(
        webrtc::Thread*, webrtc::Thread*) override { return {}; }
    void adaptVideoSource(webrtc::scoped_refptr<webrtc::VideoTrackSourceInterface>, int, int, int) override {}
    std::unique_ptr<VideoCapturerInterface> makeVideoCapturer(
        webrtc::scoped_refptr<webrtc::VideoTrackSourceInterface>, std::string,
        std::function<void(VideoState)>, std::function<void(PlatformCaptureInfo)>,
        std::shared_ptr<PlatformContext>, std::pair<int, int>&) override { return {}; }
};

}  // namespace

std::unique_ptr<PlatformInterface> CreatePlatformInterface() {
    return std::make_unique<CallAudioPlatform>();
}

}  // namespace tgcalls
