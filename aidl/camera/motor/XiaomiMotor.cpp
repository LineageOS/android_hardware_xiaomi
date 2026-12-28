/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.lineage.camera.motor-service.xiaomi"

#include "XiaomiMotor.h"

#include <android-base/logging.h>
#include <cstdio>

namespace aidl {
namespace vendor {
namespace lineage {
namespace camera {
namespace motor {

using ::android::sp;
using ::android::wp;
using ::android::hardware::Return;
using ::android::hardware::Void;
using ::android::hidl::base::V1_0::IBase;
using ::vendor::xiaomi::hardware::motor::V1_0::IMotor;
using ::vendor::xiaomi::hardware::motor::V1_0::MotorEvent;

namespace {

constexpr int32_t kMotorCookie = 1;
constexpr char kFreeFallSensorType[] = "xiaomi.sensor.free_fall";
constexpr float kFreeFallEventValue = 2.0f;
constexpr std::chrono::milliseconds kMoveTimeout{5000};
constexpr std::chrono::milliseconds kCalibrateTimeout{15000};

}  // namespace

XiaomiMotor::MotorCallback::MotorCallback(XiaomiMotor* parent) : mParent(parent) {}

void XiaomiMotor::MotorCallback::detach() {
    std::lock_guard<std::mutex> lock(mMutex);
    mParent = nullptr;
}

Return<void> XiaomiMotor::MotorCallback::onNotify(const MotorEvent& event) {
    std::lock_guard<std::mutex> lock(mMutex);
    if (mParent != nullptr) {
        mParent->handleMotorEvent(event);
    }
    return Void();
}

XiaomiMotor::MotorDeathRecipient::MotorDeathRecipient(XiaomiMotor* parent) : mParent(parent) {}

void XiaomiMotor::MotorDeathRecipient::detach() {
    std::lock_guard<std::mutex> lock(mMutex);
    mParent = nullptr;
}

void XiaomiMotor::MotorDeathRecipient::serviceDied(uint64_t /*cookie*/, const wp<IBase>& /*who*/) {
    std::lock_guard<std::mutex> lock(mMutex);
    if (mParent != nullptr) {
        mParent->handleMotorDied();
    }
}

XiaomiMotor::XiaomiMotor()
    : Motor(CameraFacing::FRONT),
      mMotorCallback(new MotorCallback(this)),
      mDeathRecipient(new MotorDeathRecipient(this)),
      mFreeFallListener(std::make_unique<SensorListener>(
              kFreeFallSensorType,
              [this](const ASensorEvent& event) { onFreeFallSensorEvent(event); },
              0 /* samplingPeriodUs */)) {}

XiaomiMotor::~XiaomiMotor() {
    Motor::stop();

    {
        std::lock_guard<std::mutex> asyncLock(mAsyncMutex);
        std::lock_guard<std::mutex> eventLock(mEventMutex);
        mStopping = true;
    }
    mEventCv.notify_all();
    mAsyncCv.notify_all();

    if (mAsyncThread.joinable()) {
        mAsyncThread.join();
    }

    if (mFreeFallListener != nullptr) {
        mFreeFallListener->stop();
    }

    mMotorCallback->detach();
    mDeathRecipient->detach();

    sp<IMotor> motor;
    {
        std::lock_guard<std::mutex> lock(mMotorMutex);
        motor = std::move(mMotor);
    }

    if (motor != nullptr) {
        motor->unlinkToDeath(mDeathRecipient);
        motor->setMotorCallback(nullptr);
    }
}

void XiaomiMotor::init() {
    std::lock_guard<std::mutex> lock(mAsyncMutex);
    if (!mAsyncThread.joinable() && !mStopping.load()) {
        mAsyncThread = std::thread(&XiaomiMotor::asyncLoop, this);
    }
}

void XiaomiMotor::dump(int fd, const char** args, uint32_t numArgs) const {
    Motor::dump(fd, args, numArgs);

    bool connected = false;
    {
        std::lock_guard<std::mutex> lock(mMotorMutex);
        connected = (mMotor != nullptr);
    }

    int32_t lastStatus;
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        lastStatus = mLastStatus;
    }

    dprintf(fd, "    XiaomiMotor:\n");
    dprintf(fd, "      IMotor connected: %s\n", connected ? "true" : "false");
    dprintf(fd, "      last motor status: %s (%d)\n", motorStatusToString(lastStatus), lastStatus);
    dprintf(fd, "      free-fall sensor: %s\n", kFreeFallSensorType);

    if (mFreeFallListener != nullptr) {
        mFreeFallListener->dump(fd, args, numArgs);
    }
}

std::optional<MotorError> XiaomiMotor::onExtend() {
    std::lock_guard<std::mutex> lock(mHardwareMutex);
    mUseShortTakeback = false;

    sp<IMotor> motor = getMotor();
    if (motor == nullptr) {
        return MotorError::POPUP_FAILED;
    }

    std::optional<int32_t> currentStatus = queryMotorStatus(motor);
    if (!currentStatus.has_value()) {
        motor = getMotor();
        if (motor == nullptr) {
            return MotorError::POPUP_FAILED;
        }
        currentStatus = queryMotorStatus(motor);
        if (!currentStatus.has_value()) {
            return MotorError::POPUP_FAILED;
        }
    }

    LOG(DEBUG) << "onExtend: status=" << motorStatusToString(*currentStatus) << " ("
               << *currentStatus << ")";

    if (*currentStatus == MOTOR_STATUS_POPUP_OK) {
        return std::nullopt;
    }

    if (*currentStatus == MOTOR_STATUS_REQUEST_CALIB ||
        *currentStatus == MOTOR_STATUS_CALIB_ERROR) {
        LOG(WARNING) << "Motor requires calibration before extending (status="
                     << motorStatusToString(*currentStatus) << ")";
        notifyCalibrationNeeded();
        return MotorError::POPUP_FAILED;
    }

    const int32_t result =
            runMotorCommandLocked(motor, PendingOp::EXTEND, /*shortRetract=*/false, kMoveTimeout,
                                  [](const sp<IMotor>& m) { return m->popupMotor(kMotorCookie); });

    if (result == MOTOR_STATUS_POPUP_OK) {
        return std::nullopt;
    }

    if (result == MOTOR_STATUS_REQUEST_CALIB || result == MOTOR_STATUS_CALIB_ERROR) {
        notifyCalibrationNeeded();
    }

    LOG(ERROR) << "Failed to extend motor (status=" << motorStatusToString(result) << ")";
    return MotorError::POPUP_FAILED;
}

std::optional<MotorError> XiaomiMotor::onRetract() {
    std::lock_guard<std::mutex> lock(mHardwareMutex);
    const bool shortTakeback = mUseShortTakeback.exchange(false);

    sp<IMotor> motor = getMotor();
    if (motor == nullptr) {
        return MotorError::RETRACT_FAILED;
    }

    std::optional<int32_t> currentStatus = queryMotorStatus(motor);
    if (!currentStatus.has_value()) {
        motor = getMotor();
        if (motor == nullptr) {
            return MotorError::RETRACT_FAILED;
        }
        currentStatus = queryMotorStatus(motor);
        if (!currentStatus.has_value()) {
            return MotorError::RETRACT_FAILED;
        }
    }

    LOG(DEBUG) << "onRetract: status=" << motorStatusToString(*currentStatus) << " ("
               << *currentStatus << "), shortTakeback=" << shortTakeback;

    if (*currentStatus == MOTOR_STATUS_TAKEBACK_OK || *currentStatus == MOTOR_STATUS_CALIB_OK) {
        return std::nullopt;
    }

    if (*currentStatus == MOTOR_STATUS_REQUEST_CALIB ||
        *currentStatus == MOTOR_STATUS_CALIB_ERROR) {
        LOG(WARNING) << "Motor requires calibration before retracting (status="
                     << motorStatusToString(*currentStatus) << ")";
        notifyCalibrationNeeded();
        return MotorError::RETRACT_FAILED;
    }

    const int32_t result = retractHardwareLocked(motor, shortTakeback);

    if (result == MOTOR_STATUS_TAKEBACK_OK || (shortTakeback && result == MOTOR_STATUS_DROPPED)) {
        return std::nullopt;
    }

    if (result == MOTOR_STATUS_REQUEST_CALIB || result == MOTOR_STATUS_CALIB_ERROR) {
        notifyCalibrationNeeded();
    }

    LOG(ERROR) << "Failed to retract motor (status=" << motorStatusToString(result) << ")";
    return MotorError::RETRACT_FAILED;
}

::ndk::ScopedAStatus XiaomiMotor::onCalibrate() {
    std::lock_guard<std::mutex> lock(mHardwareMutex);

    if (mFreeFallListener != nullptr) {
        mFreeFallListener->stop();
    }

    sp<IMotor> motor = getMotor();
    if (motor == nullptr) {
        return ::ndk::ScopedAStatus::fromServiceSpecificError(
                static_cast<int32_t>(MotorError::CALIBRATION_FAILED));
    }

    LOG(INFO) << "Starting motor calibration";
    const int32_t result = runMotorCommandLocked(
            motor, PendingOp::CALIBRATE, /*shortRetract=*/false, kCalibrateTimeout,
            [](const sp<IMotor>& m) { return m->calibration(); });

    if (result == MOTOR_STATUS_CALIB_OK) {
        LOG(INFO) << "Motor calibration succeeded";
        return ::ndk::ScopedAStatus::ok();
    }

    LOG(ERROR) << "Motor calibration failed (status=" << motorStatusToString(result) << ")";
    return ::ndk::ScopedAStatus::fromServiceSpecificError(
            static_cast<int32_t>(MotorError::CALIBRATION_FAILED));
}

void XiaomiMotor::onExtended() {
    mFallTriggered = false;
    if (mFreeFallListener != nullptr) {
        mFreeFallListener->start();
    }
}

void XiaomiMotor::onRetracted() {
    if (mFreeFallListener != nullptr) {
        mFreeFallListener->stop();
    }
    mFallTriggered = false;
}

sp<IMotor> XiaomiMotor::getMotor() {
    std::lock_guard<std::mutex> lock(mMotorMutex);
    if (mMotor != nullptr) {
        return mMotor;
    }

    sp<IMotor> motor = IMotor::getService();
    if (motor == nullptr) {
        LOG(ERROR) << "Failed to get vendor.xiaomi.hardware.motor@1.0::IMotor service";
        return nullptr;
    }

    auto ret = motor->setMotorCallback(mMotorCallback);
    if (!ret.isOk()) {
        LOG(ERROR) << "Failed to set motor callback: " << ret.description();
        return nullptr;
    }

    auto linkRet = motor->linkToDeath(mDeathRecipient, 0);
    if (!linkRet.isOk() || !linkRet) {
        LOG(WARNING) << "Failed to link to IMotor death recipient";
    }

    mMotor = motor;
    return mMotor;
}

void XiaomiMotor::clearMotor(const sp<IMotor>& motor) {
    std::lock_guard<std::mutex> lock(mMotorMutex);
    if (mMotor == motor) {
        mMotor = nullptr;
    }
}

std::optional<int32_t> XiaomiMotor::queryMotorStatus(const sp<IMotor>& motor) {
    auto ret = motor->getMotorStatus();
    if (!ret.isOk()) {
        LOG(ERROR) << "getMotorStatus failed: " << ret.description();
        if (ret.isDeadObject()) {
            clearMotor(motor);
        }
        return std::nullopt;
    }

    const int32_t status = static_cast<int32_t>(ret);
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        mLastStatus = status;
    }
    return status;
}

int32_t XiaomiMotor::runMotorCommandLocked(
        const sp<IMotor>& motor, PendingOp op, bool shortRetract, std::chrono::milliseconds timeout,
        const std::function<Return<void>(const sp<IMotor>&)>& command) {
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        mPendingOp = op;
        mPendingShortRetract = shortRetract;
        mPendingResult.reset();
    }

    Return<void> ret = command(motor);
    if (!ret.isOk()) {
        LOG(ERROR) << "IMotor command failed: " << ret.description();
        {
            std::lock_guard<std::mutex> lock(mEventMutex);
            mPendingOp = PendingOp::NONE;
            mPendingShortRetract = false;
            mPendingResult.reset();
        }
        if (ret.isDeadObject()) {
            clearMotor(motor);
        }
        return MOTOR_STATUS_INVALID;
    }

    std::optional<int32_t> result;
    {
        std::unique_lock<std::mutex> lock(mEventMutex);
        mEventCv.wait_for(lock, timeout,
                          [this]() { return mPendingResult.has_value() || mStopping.load(); });
        result = mPendingResult;
        mPendingOp = PendingOp::NONE;
        mPendingShortRetract = false;
        mPendingResult.reset();
    }

    if (result.has_value()) {
        return *result;
    }

    if (mStopping.load()) {
        return MOTOR_STATUS_CANCELED;
    }

    LOG(WARNING) << "Timed out waiting for IMotor callback, polling motor status";
    return queryMotorStatus(motor).value_or(MOTOR_STATUS_INVALID);
}

int32_t XiaomiMotor::retractHardwareLocked(const sp<IMotor>& motor, bool shortTakeback) {
    if (shortTakeback) {
        LOG(INFO) << "Retracting motor via takebackMotorShortly()";
    }
    return runMotorCommandLocked(motor, PendingOp::RETRACT, shortTakeback, kMoveTimeout,
                                 [shortTakeback](const sp<IMotor>& m) {
                                     if (shortTakeback) {
                                         return m->takebackMotorShortly();
                                     }
                                     return m->takebackMotor(kMotorCookie);
                                 });
}

void XiaomiMotor::handleMotorEvent(const MotorEvent& event) {
    const int32_t status = event.value;
    LOG(DEBUG) << "onNotify: cookie=" << event.cookie << ", status=" << motorStatusToString(status)
               << " (" << status << ")";

    bool consumedByPendingOp = false;
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        mLastStatus = status;

        switch (mPendingOp) {
            case PendingOp::EXTEND:
                if (status == MOTOR_STATUS_POPUP_OK || status == MOTOR_STATUS_POPUP_JAMMED ||
                    status == MOTOR_STATUS_REQUEST_CALIB || status == MOTOR_STATUS_CALIB_ERROR ||
                    status == MOTOR_STATUS_CANCELED || status == MOTOR_STATUS_INVALID ||
                    status == MOTOR_STATUS_NOT_INIT) {
                    mPendingResult = status;
                    consumedByPendingOp = true;
                    mEventCv.notify_all();
                }
                break;

            case PendingOp::RETRACT:
                if (status == MOTOR_STATUS_TAKEBACK_OK || status == MOTOR_STATUS_TAKEBACK_JAMMED ||
                    status == MOTOR_STATUS_REQUEST_CALIB || status == MOTOR_STATUS_CALIB_ERROR ||
                    status == MOTOR_STATUS_CANCELED || status == MOTOR_STATUS_INVALID ||
                    status == MOTOR_STATUS_NOT_INIT ||
                    (mPendingShortRetract && status == MOTOR_STATUS_DROPPED)) {
                    mPendingResult = status;
                    consumedByPendingOp = true;
                    mEventCv.notify_all();
                }
                break;

            case PendingOp::CALIBRATE:
                if (status == MOTOR_STATUS_CALIB_OK || status == MOTOR_STATUS_CALIB_ERROR ||
                    status == MOTOR_STATUS_REQUEST_CALIB || status == MOTOR_STATUS_CANCELED ||
                    status == MOTOR_STATUS_INVALID || status == MOTOR_STATUS_NOT_INIT) {
                    mPendingResult = status;
                    consumedByPendingOp = true;
                    mEventCv.notify_all();
                }
                break;

            case PendingOp::NONE:
                break;
        }
    }

    if (consumedByPendingOp) {
        return;
    }

    switch (status) {
        case MOTOR_STATUS_PRESSED:
            if (getState() == State::EXTENDED) {
                LOG(INFO) << "Popup camera was pressed down, triggering forced retract";
                {
                    std::lock_guard<std::mutex> lock(mAsyncMutex);
                    mPendingForcedRetract = true;
                }
                mAsyncCv.notify_one();
            }
            break;

        case MOTOR_STATUS_DROPPED:
            if (getState() == State::EXTENDED) {
                LOG(INFO) << "Motor reported dropped state, retracting";
                mUseShortTakeback = true;
                handleFallDetected();
            }
            break;

        case MOTOR_STATUS_REQUEST_CALIB:
        case MOTOR_STATUS_CALIB_ERROR:
            LOG(WARNING) << "Motor requested calibration (status=" << motorStatusToString(status)
                         << ")";
            notifyCalibrationNeeded();
            break;

        case MOTOR_STATUS_POPUP_JAMMED:
            LOG(WARNING) << "Unsolicited popup jammed event";
            notifyError(MotorError::POPUP_FAILED);
            break;

        case MOTOR_STATUS_TAKEBACK_JAMMED:
            LOG(WARNING) << "Unsolicited takeback jammed event";
            notifyError(MotorError::RETRACT_FAILED);
            break;

        default:
            break;
    }
}

void XiaomiMotor::handleMotorDied() {
    LOG(WARNING) << "Xiaomi IMotor HAL died";
    {
        std::lock_guard<std::mutex> lock(mMotorMutex);
        mMotor = nullptr;
    }
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        if (mPendingOp != PendingOp::NONE) {
            mPendingResult = MOTOR_STATUS_NOT_INIT;
            mEventCv.notify_all();
        }
    }
}

void XiaomiMotor::onFreeFallSensorEvent(const ASensorEvent& event) {
    if (event.data[0] != kFreeFallEventValue) {
        return;
    }

    if (mFallTriggered.exchange(true)) {
        return;
    }

    LOG(INFO) << "Free-fall detected, retracting motor";
    mUseShortTakeback = true;
    handleFallDetected();
}

void XiaomiMotor::asyncLoop() {
    runStartupCheck();

    std::unique_lock<std::mutex> lock(mAsyncMutex);
    while (!mStopping.load()) {
        mAsyncCv.wait(lock, [this]() { return mStopping.load() || mPendingForcedRetract; });
        if (mStopping.load()) {
            break;
        }

        if (mPendingForcedRetract) {
            mPendingForcedRetract = false;
            lock.unlock();
            handleForcedRetractAsync();
            lock.lock();
        }
    }
}

void XiaomiMotor::runStartupCheck() {
    std::lock_guard<std::mutex> lock(mHardwareMutex);

    sp<IMotor> motor = getMotor();
    if (motor == nullptr) {
        return;
    }

    if (hasOpenCameras() || getState() != State::RETRACTED) {
        return;
    }

    const std::optional<int32_t> status = queryMotorStatus(motor);
    if (!status.has_value()) {
        return;
    }

    LOG(INFO) << "Initial motor status: " << motorStatusToString(*status) << " (" << *status << ")";

    if (*status == MOTOR_STATUS_POPUP_OK || *status == MOTOR_STATUS_TAKEBACK_JAMMED) {
        LOG(INFO) << "Retracting motor on startup";
        const int32_t result = retractHardwareLocked(motor, /*shortTakeback=*/false);
        if (result == MOTOR_STATUS_REQUEST_CALIB || result == MOTOR_STATUS_CALIB_ERROR) {
            notifyCalibrationNeeded();
        }
    } else if (*status == MOTOR_STATUS_REQUEST_CALIB || *status == MOTOR_STATUS_CALIB_ERROR) {
        notifyCalibrationNeeded();
    }
}

void XiaomiMotor::handleForcedRetractAsync() {
    std::lock_guard<std::mutex> lock(mHardwareMutex);

    if (getState() != State::EXTENDED) {
        return;
    }

    handleForcedRetract();

    sp<IMotor> motor = getMotor();
    if (motor == nullptr) {
        return;
    }

    const std::optional<int32_t> status = queryMotorStatus(motor);
    if (status.has_value() && *status != MOTOR_STATUS_TAKEBACK_OK &&
        *status != MOTOR_STATUS_CALIB_OK) {
        const int32_t result = retractHardwareLocked(motor, /*shortTakeback=*/false);
        if (result == MOTOR_STATUS_REQUEST_CALIB || result == MOTOR_STATUS_CALIB_ERROR) {
            notifyCalibrationNeeded();
        } else if (result != MOTOR_STATUS_TAKEBACK_OK) {
            LOG(ERROR) << "Failed to seat motor after forced retraction (status="
                       << motorStatusToString(result) << ")";
            notifyError(MotorError::RETRACT_FAILED);
        }
    }
}

const char* XiaomiMotor::motorStatusToString(int32_t status) {
    switch (status) {
        case MOTOR_STATUS_NOT_INIT:
            return "NOT_INIT";
        case MOTOR_STATUS_INVALID:
            return "INVALID";
        case MOTOR_STATUS_POPUP_OK:
            return "POPUP_OK";
        case MOTOR_STATUS_POPUP_JAMMED:
            return "POPUP_JAMMED";
        case MOTOR_STATUS_TAKEBACK_OK:
            return "TAKEBACK_OK";
        case MOTOR_STATUS_TAKEBACK_JAMMED:
            return "TAKEBACK_JAMMED";
        case MOTOR_STATUS_PRESSED:
            return "PRESSED";
        case MOTOR_STATUS_DROPPED:
            return "DROPPED";
        case MOTOR_STATUS_CALIB_OK:
            return "CALIB_OK";
        case MOTOR_STATUS_CALIB_ERROR:
            return "CALIB_ERROR";
        case MOTOR_STATUS_REQUEST_CALIB:
            return "REQUEST_CALIB";
        case MOTOR_STATUS_CANCELED:
            return "CANCELED";
        default:
            return "UNKNOWN";
    }
}

}  // namespace motor
}  // namespace camera
}  // namespace lineage
}  // namespace vendor
}  // namespace aidl
