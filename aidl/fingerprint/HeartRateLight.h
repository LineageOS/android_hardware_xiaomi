/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/vendor/lineage/fingerprint/xiaomi/BnHeartRateLight.h>

#include "UdfpsHandler.h"

namespace aidl::android::hardware::biometrics::fingerprint {

using ::aidl::vendor::lineage::fingerprint::xiaomi::BnHeartRateLight;

// Only used on the only binder thread
class HeartRateLight : public BnHeartRateLight {
  public:
    explicit HeartRateLight(UdfpsHandler* udfpsHandler);

    ndk::ScopedAStatus turnOn(const ndk::SpAIBinder& client, bool* _aidl_return) override;
    ndk::ScopedAStatus turnOff() override;

  private:
    static void onClientDeath(void* cookie);

    UdfpsHandler* mUdfpsHandler;
    ndk::ScopedAIBinder_DeathRecipient mDeathRecipient;

    // Only set while the light is on
    ndk::SpAIBinder mClient;
};

}  // namespace aidl::android::hardware::biometrics::fingerprint
