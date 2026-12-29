/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/vendor/lineage/camera/motor/Motor.h>
#include <aidl/vendor/lineage/camera/motor/SensorListener.h>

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

    struct DaemonCallback {
        void (*notify)(void* ctx, int32_t event);
    };

    struct DaemonOps {
        void (*initialize)();
        void (*release)();
        void (*popUp)();
        void (*retract)();
        void (*enable)();
        void (*disable)();
        void (*setCallback)(void* ctx, const DaemonCallback* cb);
        void (*calibration)();
        int32_t (*getStatus)();
        void (*falldown)();
    };

    static void onDaemonNotify(void* ctx, int32_t event);

    bool loadDaemonLocked();
    std::optional<int32_t> queryMotorStatusLocked();

    int32_t runMotorCommandLocked(PendingOp op, bool shortRetract,
                                  std::chrono::milliseconds timeout,
                                  const std::function<void(const DaemonOps&)>& command);
    int32_t retractHardwareLocked(bool shortTakeback);

    void handleMotorEvent(int32_t status);
    void onFreeFallSensorEvent(const ASensorEvent& event);

    void asyncLoop();
    void runStartupCheck();
    void handleForcedRetractAsync();

    static const char* motorStatusToString(int32_t status);

    static const DaemonCallback kDaemonCallback;

    mutable std::mutex mHardwareMutex;
    void* mDaemonHandle = nullptr;
    DaemonOps* mDaemonOps = nullptr;
    bool mDaemonInitialized = false;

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
