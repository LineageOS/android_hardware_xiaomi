/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "HeartRateLight.h"

namespace aidl::android::hardware::biometrics::fingerprint {

HeartRateLight::HeartRateLight(UdfpsHandler* udfpsHandler)
    : mUdfpsHandler(udfpsHandler), mDeathRecipient(AIBinder_DeathRecipient_new(onClientDeath)) {}

ndk::ScopedAStatus HeartRateLight::isBusy(bool* _aidl_return) {
    *_aidl_return = mBusy;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus HeartRateLight::turnOn(const std::shared_ptr<IHeartRateLightCallback>& callback,
                                          bool* _aidl_return) {
    *_aidl_return = false;
    if (mBusy || mCallback) {
        return ndk::ScopedAStatus::ok();
    }
    if (AIBinder_linkToDeath(callback->asBinder().get(), mDeathRecipient.get(), this) !=
        STATUS_OK) {
        return ndk::ScopedAStatus::ok();
    }
    mCallback = callback;
    if (!mUdfpsHandler->setHeartRateLight(true)) {
        return turnOff();
    }
    *_aidl_return = true;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus HeartRateLight::turnOff() {
    if (mCallback) {
        mUdfpsHandler->setHeartRateLight(false);
        AIBinder_unlinkToDeath(mCallback->asBinder().get(), mDeathRecipient.get(), this);
        mCallback = nullptr;
    }
    return ndk::ScopedAStatus::ok();
}

void HeartRateLight::onOperationStarted() {
    mBusy = true;
    if (auto callback = mCallback) {
        turnOff();
        callback->onLightLost();
    }
}

void HeartRateLight::onOperationFinished() {
    mBusy = false;
}

void HeartRateLight::onClientDeath(void* cookie) {
    static_cast<HeartRateLight*>(cookie)->turnOff();
}

}  // namespace aidl::android::hardware::biometrics::fingerprint
