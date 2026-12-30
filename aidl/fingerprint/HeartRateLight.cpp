/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "HeartRateLight.h"

namespace aidl::android::hardware::biometrics::fingerprint {

HeartRateLight::HeartRateLight(UdfpsHandler* udfpsHandler)
    : mUdfpsHandler(udfpsHandler), mDeathRecipient(AIBinder_DeathRecipient_new(onClientDeath)) {}

ndk::ScopedAStatus HeartRateLight::turnOn(const ndk::SpAIBinder& client, bool* _aidl_return) {
    *_aidl_return = false;
    if (mClient.get() ||
        AIBinder_linkToDeath(client.get(), mDeathRecipient.get(), this) != STATUS_OK) {
        return ndk::ScopedAStatus::ok();
    }
    mClient = client;
    if (!mUdfpsHandler->setHeartRateLight(true)) {
        return turnOff();
    }
    *_aidl_return = true;
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus HeartRateLight::turnOff() {
    if (mClient.get()) {
        mUdfpsHandler->setHeartRateLight(false);
        AIBinder_unlinkToDeath(mClient.get(), mDeathRecipient.get(), this);
        mClient = nullptr;
    }
    return ndk::ScopedAStatus::ok();
}

void HeartRateLight::onClientDeath(void* cookie) {
    static_cast<HeartRateLight*>(cookie)->turnOff();
}

}  // namespace aidl::android::hardware::biometrics::fingerprint
