/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/vendor/lineage/camera/motor/Motor.h>
#include <aidl/vendor/lineage/camera/motor/SensorListener.h>
#include <hidl/HidlSupport.h>
#include <vendor/xiaomi/hardware/motor/1.0/IMotor.h>
#include <vendor/xiaomi/hardware/motor/1.0/IMotorCallback.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <thread>

namespace aidl {
namespace vendor {
namespace lineage {
namespace camera {
namespace motor {

class XiaomiMotor final : public Motor {
  public:
    XiaomiMotor();
    ~XiaomiMotor() override;

    void init();

    void dump(int fd, const char** args, uint32_t numArgs) const override;

  protected:
    std::optional<MotorError> onExtend() override;
    std::optional<MotorError> onRetract() override;
    ::ndk::ScopedAStatus onCalibrate() override;

    void onExtended() override;
    void onRetracted() override;

  private:
    enum MotorStatus : int32_t {
        MOTOR_STATUS_NOT_INIT = -1,
        MOTOR_STATUS_INVALID = 10,
        MOTOR_STATUS_POPUP_OK = 11,
        MOTOR_STATUS_POPUP_JAMMED = 12,
        MOTOR_STATUS_TAKEBACK_OK = 13,
        MOTOR_STATUS_TAKEBACK_JAMMED = 14,
        MOTOR_STATUS_PRESSED = 15,
        MOTOR_STATUS_DROPPED = 16,
        MOTOR_STATUS_CALIB_OK = 17,
        MOTOR_STATUS_CALIB_ERROR = 18,
        MOTOR_STATUS_REQUEST_CALIB = 19,
        MOTOR_STATUS_CANCELED = 20,
    };

    enum class PendingOp {
        NONE,
        EXTEND,
        RETRACT,
        CALIBRATE,
    };

    class MotorCallback : public ::vendor::xiaomi::hardware::motor::V1_0::IMotorCallback {
      public:
        explicit MotorCallback(XiaomiMotor* parent);
        void detach();

        ::android::hardware::Return<void> onNotify(
                const ::vendor::xiaomi::hardware::motor::V1_0::MotorEvent& event) override;

      private:
        std::mutex mMutex;
        XiaomiMotor* mParent;
    };

    class MotorDeathRecipient : public ::android::hardware::hidl_death_recipient {
      public:
        explicit MotorDeathRecipient(XiaomiMotor* parent);
        void detach();

        void serviceDied(uint64_t cookie,
                         const ::android::wp<::android::hidl::base::V1_0::IBase>& who) override;

      private:
        std::mutex mMutex;
        XiaomiMotor* mParent;
    };

    ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor> getMotor();
    void clearMotor(const ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor>& motor);
    std::optional<int32_t> queryMotorStatus(
            const ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor>& motor);

    int32_t runMotorCommandLocked(
            const ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor>& motor,
            PendingOp op, bool shortRetract, std::chrono::milliseconds timeout,
            const std::function<::android::hardware::Return<void>(
                    const ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor>&)>&
                    command);
    int32_t retractHardwareLocked(
            const ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor>& motor,
            bool shortTakeback);

    void handleMotorEvent(const ::vendor::xiaomi::hardware::motor::V1_0::MotorEvent& event);
    void handleMotorDied();
    void onFreeFallSensorEvent(const ASensorEvent& event);

    void asyncLoop();
    void runStartupCheck();
    void handleForcedRetractAsync();

    static const char* motorStatusToString(int32_t status);

    mutable std::mutex mMotorMutex;
    ::android::sp<::vendor::xiaomi::hardware::motor::V1_0::IMotor> mMotor;
    ::android::sp<MotorCallback> mMotorCallback;
    ::android::sp<MotorDeathRecipient> mDeathRecipient;

    std::mutex mHardwareMutex;

    mutable std::mutex mEventMutex;
    std::condition_variable mEventCv;
    PendingOp mPendingOp = PendingOp::NONE;
    bool mPendingShortRetract = false;
    std::optional<int32_t> mPendingResult;
    int32_t mLastStatus = MOTOR_STATUS_NOT_INIT;

    std::mutex mAsyncMutex;
    std::condition_variable mAsyncCv;
    std::atomic<bool> mStopping{false};
    bool mPendingForcedRetract = false;
    std::thread mAsyncThread;

    std::unique_ptr<SensorListener> mFreeFallListener;
    std::atomic<bool> mFallTriggered{false};
    std::atomic<bool> mUseShortTakeback{false};
};

}  // namespace motor
}  // namespace camera
}  // namespace lineage
}  // namespace vendor
}  // namespace aidl
