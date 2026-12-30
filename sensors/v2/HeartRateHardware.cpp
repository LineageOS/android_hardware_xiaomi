/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "HeartRateHardware.h"

#include <aidl/vendor/lineage/fingerprint/xiaomi/BnHeartRateLightCallback.h>
#include <aidl/vendor/lineage/fingerprint/xiaomi/IHeartRateLight.h>
#include <android/binder_manager.h>
#include <cutils/properties.h>
#include <dirent.h>
#include <fcntl.h>
#include <linux/input.h>
#include <log/log.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <vendor/xiaomi/hardware/fx/tunnel/1.0/IMiFxTunnel.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>

using ::aidl::vendor::lineage::fingerprint::xiaomi::BnHeartRateLightCallback;
using ::aidl::vendor::lineage::fingerprint::xiaomi::IHeartRateLight;
using ::aidl::vendor::lineage::fingerprint::xiaomi::IHeartRateLightCallback;
using ::android::base::unique_fd;
using ::android::hardware::hidl_death_recipient;
using ::android::hardware::hidl_vec;
using ::android::hardware::Return;
using ::android::hardware::Void;
using ::android::hidl::base::V1_0::IBase;
using ::vendor::xiaomi::hardware::fx::tunnel::V1_0::IMiFxTunnel;
using ::vendor::xiaomi::hardware::fx::tunnel::V1_0::IMiFxTunnelCallback;

namespace {

constexpr char kSupportedProperty[] = "persist.vendor.sys.fp.heartbeat";
constexpr char kSensorLocationProperty[] = "persist.vendor.fingerprint.sensor_location";

constexpr char kDisplayModesPath[] = "/sys/class/drm/card0-DSI-1/modes";
constexpr char kInputPath[] = "/dev/input";

constexpr size_t kMaxTouchSlots = 16;
// The reported position is the center of the finger, which moves a bit while it rests
constexpr float kSensorRadiusTolerance = 1.25f;

constexpr size_t kCommandParamsSize = 100;

enum Command : int32_t {
    COMMAND_PREPARE = 400001,
    COMMAND_FINGER_DOWN = 400002,
    COMMAND_FINGER_UP = 400003,
    COMMAND_FINISH = 400004,
    COMMAND_UI_READY = 400100,
};

enum SampleTag : int32_t {
    TAG_ERROR = 400000,
    TAG_BPM = 400002,
    TAG_INDEX = 400003,
    TAG_WAVE = 400010,
    TAG_MAX_INDEX = 400013,
};

}  // anonymous namespace

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

namespace {

class TunnelCallback : public IMiFxTunnelCallback {
  public:
    explicit TunnelCallback(const std::shared_ptr<HeartRateListener>& listener)
        : mListener(listener) {}

    Return<void> onMessage(uint64_t /* devId */, uint32_t /* msgId */, uint32_t cmdId,
                           const hidl_vec<int8_t>& data) override {
        if (cmdId == COMMAND_UI_READY) {
            mListener->onLightReady();
        } else if (cmdId == COMMAND_FINGER_DOWN) {
            mListener->onSample(parseSample(data));
        }
        return Void();
    }

  private:
    static HeartRateSample parseSample(const hidl_vec<int8_t>& data) {
        HeartRateSample sample;
        int32_t entry[2];
        for (size_t i = 0; i + sizeof(entry) <= data.size(); i += sizeof(entry)) {
            memcpy(entry, &data[i], sizeof(entry));
            switch (entry[0]) {
                case TAG_ERROR:
                    sample.error = entry[1];
                    break;
                case TAG_BPM:
                    sample.bpm = entry[1];
                    break;
                case TAG_INDEX:
                    sample.index = entry[1];
                    break;
                case TAG_WAVE:
                    sample.wave = entry[1];
                    break;
                case TAG_MAX_INDEX:
                    sample.maxIndex = entry[1];
                    break;
            }
        }
        return sample;
    }

    const std::shared_ptr<HeartRateListener> mListener;
};

class TunnelDeathRecipient : public hidl_death_recipient {
  public:
    explicit TunnelDeathRecipient(const std::shared_ptr<HeartRateListener>& listener)
        : mListener(listener) {}

    void serviceDied(uint64_t /* cookie */, const wp<IBase>& /* who */) override {
        mListener->onDetectorDied();
    }

  private:
    const std::shared_ptr<HeartRateListener> mListener;
};

class GoodixDetector : public HeartRateDetector {
  public:
    void setListener(const std::shared_ptr<HeartRateListener>& listener) override {
        mCallback = new TunnelCallback(listener);
        mDeathRecipient = new TunnelDeathRecipient(listener);
    }

    bool isAlive() override {
        if (mTunnel != nullptr && !mTunnel->ping().isOk()) {
            mTunnel = nullptr;
        }
        return mTunnel != nullptr;
    }

    bool prepare() override {
        if (!property_get_bool(kSupportedProperty, false)) {
            ALOGE("the fingerprint sensor does not support heart rate");
            return false;
        }
        return connect() && invoke(COMMAND_PREPARE);
    }

    bool startCapture() override { return invoke(COMMAND_FINGER_DOWN); }
    void stopCapture() override { invoke(COMMAND_FINGER_UP); }
    void finish() override { invoke(COMMAND_FINISH); }

  private:
    bool connect() {
        if (isAlive()) {
            return true;
        }
        sp<IMiFxTunnel> tunnel = IMiFxTunnel::tryGetService();
        if (tunnel == nullptr) {
            ALOGE("failed to get the fingerprint tunnel");
            return false;
        }
        auto linked = tunnel->linkToDeath(mDeathRecipient, 0 /* cookie */);
        if (!linked.isOk() || !linked) {
            ALOGE("failed to link to the fingerprint tunnel");
            return false;
        }
        auto ret = tunnel->setNotify(mCallback);
        if (!ret.isOk()) {
            ALOGE("failed to set the fingerprint callback: %s", ret.description().c_str());
            return false;
        }
        mTunnel = tunnel;
        return true;
    }

    bool invoke(Command command) {
        if (mTunnel == nullptr) {
            return false;
        }
        hidl_vec<int8_t> params(std::vector<int8_t>(kCommandParamsSize, 0));
        int32_t result = -1;
        auto ret = mTunnel->invokeCommand(
                command, params, [&](int32_t resultCode, const hidl_vec<int8_t>& /* out */) {
                    result = resultCode;
                });
        if (!ret.isOk()) {
            ALOGE("fingerprint command %d failed: %s", command, ret.description().c_str());
            return false;
        }
        if (result != 0) {
            ALOGE("fingerprint command %d failed: %d", command, result);
            return false;
        }
        return true;
    }

    sp<IMiFxTunnel> mTunnel;
    sp<IMiFxTunnelCallback> mCallback;
    sp<hidl_death_recipient> mDeathRecipient;
};

class LightCallback : public BnHeartRateLightCallback {
  public:
    explicit LightCallback(const std::shared_ptr<HeartRateListener>& listener)
        : mListener(listener) {}

    ndk::ScopedAStatus onLightLost() override {
        mListener->onLightLost();
        return ndk::ScopedAStatus::ok();
    }

  private:
    const std::shared_ptr<HeartRateListener> mListener;
};

// The fingerprint HAL knows how to control the light and whether it needs it itself
class FingerprintHalLight : public FingerprintLight {
  public:
    void setListener(const std::shared_ptr<HeartRateListener>& listener) override {
        mCallback = ndk::SharedRefBase::make<LightCallback>(listener);
    }

    bool isBusy() override {
        bool busy = false;
        return connect() && mLight->isBusy(&busy).isOk() && busy;
    }

    bool turnOn() override {
        if (!connect()) {
            ALOGE("failed to get the light of the fingerprint sensor");
            return false;
        }
        bool on = false;
        auto status = mLight->turnOn(mCallback, &on);
        if (!status.isOk()) {
            ALOGE("failed to turn on the light: %s", status.getDescription().c_str());
        }
        return status.isOk() && on;
    }

    void turnOff() override {
        if (mLight != nullptr) {
            mLight->turnOff();
        }
    }

  private:
    bool connect() {
        if (mLight == nullptr || !AIBinder_isAlive(mLight->asBinder().get())) {
            const auto instance = std::string(IHeartRateLight::descriptor) + "/default";
            mLight = IHeartRateLight::fromBinder(
                    ndk::SpAIBinder(AServiceManager_checkService(instance.c_str())));
        }
        return mLight != nullptr;
    }

    std::shared_ptr<IHeartRateLight> mLight;
    std::shared_ptr<IHeartRateLightCallback> mCallback;
};

class EvdevTouch : public FingerprintTouch {
  public:
    bool open() override { return readSensorLocation() && openTouchscreen() && readPanelSize(); }

    void close() override { mFd.reset(); }

    int fd() const override { return mFd.get(); }

    void discardEvents() override {
        struct input_event events[64];
        while (TEMP_FAILURE_RETRY(read(mFd.get(), events, sizeof(events))) > 0) {
        }
    }

    bool isPressed() override {
        Slots ids, xs, ys;
        if (!readSlots(ABS_MT_TRACKING_ID, ids) || !readSlots(ABS_MT_POSITION_X, xs) ||
            !readSlots(ABS_MT_POSITION_Y, ys)) {
            return false;
        }
        const float radius = mSensorRadius * kSensorRadiusTolerance;
        for (size_t i = 0; i < kMaxTouchSlots; i++) {
            if (ids.values[i] >= 0 && hypotf(xs.values[i] * mScaleX - mSensorX,
                                             ys.values[i] * mScaleY - mSensorY) <= radius) {
                return true;
            }
        }
        return false;
    }

  private:
    struct Slots {
        uint32_t code;
        int32_t values[kMaxTouchSlots];
    };

    bool readSensorLocation() {
        char location[PROPERTY_VALUE_MAX];
        property_get(kSensorLocationProperty, location, "");
        if (sscanf(location, "%d|%d|%d", &mSensorX, &mSensorY, &mSensorRadius) != 3) {
            ALOGE("failed to parse the fingerprint sensor location: %s", location);
            return false;
        }
        return true;
    }

    bool openTouchscreen() {
        std::unique_ptr<DIR, decltype(&closedir)> dir(opendir(kInputPath), closedir);
        while (struct dirent* entry = dir ? readdir(dir.get()) : nullptr) {
            if (strncmp(entry->d_name, "event", strlen("event")) != 0) {
                continue;
            }
            unique_fd fd(
                    openat(dirfd(dir.get()), entry->d_name, O_RDONLY | O_NONBLOCK | O_CLOEXEC));
            struct input_id id;
            if (fd < 0 || ioctl(fd.get(), EVIOCGID, &id) < 0) {
                continue;
            }
            if (id.bustype == BUS_USB || id.bustype == BUS_BLUETOOTH || id.bustype == BUS_VIRTUAL) {
                continue;
            }
            struct input_absinfo x, y, slot;
            if (ioctl(fd.get(), EVIOCGABS(ABS_MT_POSITION_X), &x) < 0 || x.maximum <= 0 ||
                ioctl(fd.get(), EVIOCGABS(ABS_MT_POSITION_Y), &y) < 0 || y.maximum <= 0 ||
                ioctl(fd.get(), EVIOCGABS(ABS_MT_SLOT), &slot) < 0 || slot.maximum <= 0) {
                continue;
            }
            mFd = std::move(fd);
            mTouchWidth = x.maximum + 1;
            mTouchHeight = y.maximum + 1;
            return true;
        }
        ALOGE("failed to find the touchscreen");
        return false;
    }

    // Touch coordinates have a higher resolution than the panel
    bool readPanelSize() {
        int panelWidth = 0, panelHeight = 0;
        std::ifstream modes(kDisplayModesPath);
        for (std::string mode; std::getline(modes, mode);) {
            int width, height;
            if (sscanf(mode.c_str(), "%dx%d", &width, &height) == 2 && width > panelWidth) {
                panelWidth = width;
                panelHeight = height;
            }
        }
        if (panelWidth <= 0 || panelHeight <= 0) {
            ALOGE("failed to read the panel size");
            return false;
        }
        mScaleX = static_cast<float>(panelWidth) / mTouchWidth;
        mScaleY = static_cast<float>(panelHeight) / mTouchHeight;
        return true;
    }

    bool readSlots(uint32_t code, Slots& slots) {
        slots.code = code;
        std::fill(std::begin(slots.values), std::end(slots.values), -1);
        return ioctl(mFd.get(), EVIOCGMTSLOTS(sizeof(slots)), &slots) >= 0;
    }

    unique_fd mFd;
    int mSensorX, mSensorY, mSensorRadius;
    int mTouchWidth, mTouchHeight;
    float mScaleX, mScaleY;
};

}  // anonymous namespace

std::unique_ptr<HeartRateDetector> createHeartRateDetector() {
    return std::make_unique<GoodixDetector>();
}

std::unique_ptr<FingerprintLight> createFingerprintLight() {
    return std::make_unique<FingerprintHalLight>();
}

std::unique_ptr<FingerprintTouch> createFingerprintTouch() {
    return std::make_unique<EvdevTouch>();
}

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android
