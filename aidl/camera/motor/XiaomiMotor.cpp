/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.lineage.camera.motor-service.xiaomi"

#include "XiaomiMotor.h"

#include <android-base/logging.h>
#include <dlfcn.h>
#include <cstdio>

namespace aidl {
namespace vendor {
namespace lineage {
namespace camera {
namespace motor {

namespace {

constexpr char kMotorDaemonLibPath[] = "/vendor/lib64/mi.motor.daemon.so";
constexpr char kMotorDaemonOpenSymbol[] = "hardware_module_open";
constexpr char kFreeFallSensorType[] = "xiaomi.sensor.free_fall";
constexpr float kFreeFallEventValue = 2.0f;
constexpr std::chrono::milliseconds kMoveTimeout{5000};
constexpr std::chrono::milliseconds kCalibrateTimeout{15000};

}  // namespace

const XiaomiMotor::DaemonCallback XiaomiMotor::kDaemonCallback = {
        .notify = &XiaomiMotor::onDaemonNotify,
};

void XiaomiMotor::onDaemonNotify(void* ctx, int32_t event) {
    auto* self = static_cast<XiaomiMotor*>(ctx);
    if (self == nullptr || self->mStopping.load()) {
        return;
    }
    self->handleMotorEvent(event);
}

XiaomiMotor::XiaomiMotor()
    : Motor(CameraFacing::FRONT),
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

    std::lock_guard<std::mutex> lock(mHardwareMutex);
    if (mDaemonInitialized && mDaemonOps != nullptr) {
        mDaemonOps->disable();
        mDaemonOps->release();
        mDaemonInitialized = false;
    }
    mDaemonOps = nullptr;
}

void XiaomiMotor::init() {
    std::lock_guard<std::mutex> lock(mAsyncMutex);
    if (!mAsyncThread.joinable() && !mStopping.load()) {
        mAsyncThread = std::thread(&XiaomiMotor::asyncLoop, this);
    }
}

void XiaomiMotor::dump(int fd, const char** args, uint32_t numArgs) const {
    Motor::dump(fd, args, numArgs);

    bool daemonLoaded = false;
    bool daemonInitialized = false;
    {
        std::lock_guard<std::mutex> lock(mHardwareMutex);
        daemonLoaded = (mDaemonOps != nullptr);
        daemonInitialized = mDaemonInitialized;
    }

    int32_t lastStatus;
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        lastStatus = mLastStatus;
    }

    dprintf(fd, "    XiaomiMotor:\n");
    dprintf(fd, "      daemon library: %s\n", kMotorDaemonLibPath);
    dprintf(fd, "      daemon loaded: %s\n", daemonLoaded ? "true" : "false");
    dprintf(fd, "      daemon initialized: %s\n", daemonInitialized ? "true" : "false");
    dprintf(fd, "      last motor status: %s (%d)\n", motorStatusToString(lastStatus), lastStatus);
    dprintf(fd, "      free-fall sensor: %s\n", kFreeFallSensorType);

    if (mFreeFallListener != nullptr) {
        mFreeFallListener->dump(fd, args, numArgs);
    }
}

std::optional<MotorError> XiaomiMotor::onExtend() {
    std::lock_guard<std::mutex> lock(mHardwareMutex);
    mUseShortTakeback = false;

    if (!loadDaemonLocked()) {
        return MotorError::POPUP_FAILED;
    }

    const std::optional<int32_t> currentStatus = queryMotorStatusLocked();
    if (!currentStatus.has_value()) {
        return MotorError::POPUP_FAILED;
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

    const int32_t result = runMotorCommandLocked(PendingOp::EXTEND, /*shortRetract=*/false,
                                                 kMoveTimeout,
                                                 [](const DaemonOps& ops) { ops.popUp(); });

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

    if (!loadDaemonLocked()) {
        return MotorError::RETRACT_FAILED;
    }

    const std::optional<int32_t> currentStatus = queryMotorStatusLocked();
    if (!currentStatus.has_value()) {
        return MotorError::RETRACT_FAILED;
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

    const int32_t result = retractHardwareLocked(shortTakeback);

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

    if (!loadDaemonLocked()) {
        return ::ndk::ScopedAStatus::fromServiceSpecificError(
                static_cast<int32_t>(MotorError::CALIBRATION_FAILED));
    }

    LOG(INFO) << "Starting motor calibration";
    const int32_t result = runMotorCommandLocked(PendingOp::CALIBRATE, /*shortRetract=*/false,
                                                 kCalibrateTimeout,
                                                 [](const DaemonOps& ops) { ops.calibration(); });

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

bool XiaomiMotor::loadDaemonLocked() {
    if (mDaemonInitialized && mDaemonOps != nullptr) {
        return true;
    }

    if (mDaemonHandle == nullptr) {
        mDaemonHandle = dlopen(kMotorDaemonLibPath, RTLD_NOW | RTLD_LOCAL);
        if (mDaemonHandle == nullptr) {
            LOG(ERROR) << "Failed to load " << kMotorDaemonLibPath << ": " << dlerror();
            return false;
        }
    }

    dlerror();
    auto openFn = reinterpret_cast<DaemonOps* (*)()>(dlsym(mDaemonHandle, kMotorDaemonOpenSymbol));
    const char* symError = dlerror();
    if (openFn == nullptr || symError != nullptr) {
        LOG(ERROR) << "Failed to find " << kMotorDaemonOpenSymbol << ": "
                   << (symError != nullptr ? symError : "null symbol");
        return false;
    }

    DaemonOps* ops = openFn();
    if (ops == nullptr || ops->initialize == nullptr || ops->release == nullptr ||
        ops->popUp == nullptr || ops->retract == nullptr || ops->enable == nullptr ||
        ops->disable == nullptr || ops->setCallback == nullptr || ops->calibration == nullptr ||
        ops->getStatus == nullptr || ops->falldown == nullptr) {
        LOG(ERROR) << kMotorDaemonOpenSymbol << " returned an invalid dispatch table";
        return false;
    }

    ops->initialize();
    ops->setCallback(this, &kDaemonCallback);
    ops->enable();

    mDaemonOps = ops;
    mDaemonInitialized = true;
    LOG(INFO) << "Loaded and initialized " << kMotorDaemonLibPath;
    return true;
}

std::optional<int32_t> XiaomiMotor::queryMotorStatusLocked() {
    if (mDaemonOps == nullptr || !mDaemonInitialized) {
        return std::nullopt;
    }

    const int32_t status = mDaemonOps->getStatus();
    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        mLastStatus = status;
    }
    return status;
}

int32_t XiaomiMotor::runMotorCommandLocked(PendingOp op, bool shortRetract,
                                           std::chrono::milliseconds timeout,
                                           const std::function<void(const DaemonOps&)>& command) {
    if (mDaemonOps == nullptr || !mDaemonInitialized) {
        return MOTOR_STATUS_NOT_INIT;
    }

    {
        std::lock_guard<std::mutex> lock(mEventMutex);
        mPendingOp = op;
        mPendingShortRetract = shortRetract;
        mPendingResult.reset();
    }

    command(*mDaemonOps);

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

    LOG(WARNING) << "Timed out waiting for motor daemon callback, polling motor status";
    return queryMotorStatusLocked().value_or(MOTOR_STATUS_INVALID);
}

int32_t XiaomiMotor::retractHardwareLocked(bool shortTakeback) {
    if (shortTakeback) {
        LOG(INFO) << "Retracting motor via falldown()";
        return runMotorCommandLocked(PendingOp::RETRACT, /*shortRetract=*/true, kMoveTimeout,
                                     [](const DaemonOps& ops) { ops.falldown(); });
    }
    return runMotorCommandLocked(PendingOp::RETRACT, /*shortRetract=*/false, kMoveTimeout,
                                 [](const DaemonOps& ops) { ops.retract(); });
}

void XiaomiMotor::handleMotorEvent(int32_t status) {
    LOG(DEBUG) << "onNotify: status=" << motorStatusToString(status) << " (" << status << ")";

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

    if (!loadDaemonLocked()) {
        return;
    }

    if (hasOpenCameras() || getState() != State::RETRACTED) {
        return;
    }

    const std::optional<int32_t> status = queryMotorStatusLocked();
    if (!status.has_value()) {
        return;
    }

    LOG(INFO) << "Initial motor status: " << motorStatusToString(*status) << " (" << *status << ")";

    if (*status == MOTOR_STATUS_POPUP_OK || *status == MOTOR_STATUS_TAKEBACK_JAMMED) {
        LOG(INFO) << "Retracting motor on startup";
        const int32_t result = retractHardwareLocked(/*shortTakeback=*/false);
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

    if (!loadDaemonLocked()) {
        return;
    }

    const std::optional<int32_t> status = queryMotorStatusLocked();
    if (status.has_value() && *status != MOTOR_STATUS_TAKEBACK_OK &&
        *status != MOTOR_STATUS_CALIB_OK) {
        const int32_t result = retractHardwareLocked(/*shortTakeback=*/false);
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
