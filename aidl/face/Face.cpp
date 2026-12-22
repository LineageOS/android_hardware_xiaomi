/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "Face.h"

namespace aidl::android::hardware::biometrics::face {

namespace {

constexpr int kSensorId = 1;
constexpr int kMaxEnrollmentsPerUser = 1;

}  // namespace

ndk::ScopedAStatus Face::getSensorProps(std::vector<SensorProps>* return_val) {
    SensorProps props;
    props.commonProps.sensorId = kSensorId;
    props.commonProps.sensorStrength = common::SensorStrength::CONVENIENCE;
    props.commonProps.maxEnrollmentsPerUser = kMaxEnrollmentsPerUser;
    common::ComponentInfo engine;
    engine.componentId = "st_auth";
    props.commonProps.componentInfo = {engine};
    props.sensorType = FaceSensorType::RGB;
    props.halControlsPreview = true;
    props.enrollPreviewWidth = CameraSource::kWidth;
    props.enrollPreviewHeight = CameraSource::kHeight;
    props.enrollPreviewScale = 1.0f;
    props.supportsDetectInteraction = false;

    *return_val = {std::move(props)};
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Face::createSession(int32_t sensorId, int32_t userId,
                                       const std::shared_ptr<ISessionCallback>& cb,
                                       std::shared_ptr<ISession>* return_val) {
    if (sensorId != kSensorId || userId < 0 || !cb) {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }
    if (auto active = mSession.lock(); active && !active->isClosed()) {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
    }

    auto session = SharedRefBase::make<Session>(mHw, userId, cb);
    auto binder = cb->asBinder();
    if (AIBinder_isRemote(binder.get())) {
        using WeakSession = std::weak_ptr<Session>;
        mDeathRecipient.set(AIBinder_DeathRecipient_new([](void* cookie) {
            if (auto session = static_cast<WeakSession*>(cookie)->lock()) session->close();
        }));
        AIBinder_DeathRecipient_setOnUnlinked(mDeathRecipient.get(), [](void* cookie) {
            delete static_cast<WeakSession*>(cookie);
        });
        auto status =
                AIBinder_linkToDeath(binder.get(), mDeathRecipient.get(), new WeakSession(session));
        if (status != STATUS_OK) return ndk::ScopedAStatus::fromStatus(status);
    }
    mSession = session;
    *return_val = std::move(session);
    return ndk::ScopedAStatus::ok();
}

}  // namespace aidl::android::hardware::biometrics::face
