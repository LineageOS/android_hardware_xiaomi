/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/vendor/lineage/fingerprint/xiaomi/BnHeartRateLight.h>

#include <atomic>
#include <memory>

#include "UdfpsHandler.h"

namespace aidl::android::hardware::biometrics::fingerprint {

using ::aidl::vendor::lineage::fingerprint::xiaomi::BnHeartRateLight;
using ::aidl::vendor::lineage::fingerprint::xiaomi::IHeartRateLightCallback;

// Everything except onOperationFinished() has to be called on the only binder thread.
class HeartRateLight : public BnHeartRateLight {
  public:
    explicit HeartRateLight(UdfpsHandler* udfpsHandler);

    ndk::ScopedAStatus isBusy(bool* _aidl_return) override;
    ndk::ScopedAStatus turnOn(const std::shared_ptr<IHeartRateLightCallback>& callback,
                              bool* _aidl_return) override;
    ndk::ScopedAStatus turnOff() override;

    void onOperationStarted();
    void onOperationFinished();

  private:
    static void onClientDeath(void* cookie);

    UdfpsHandler* mUdfpsHandler;
    ndk::ScopedAIBinder_DeathRecipient mDeathRecipient;
    std::atomic<bool> mBusy = false;

    // Only set while the light is on
    std::shared_ptr<IHeartRateLightCallback> mCallback;
};

}  // namespace aidl::android::hardware::biometrics::fingerprint
