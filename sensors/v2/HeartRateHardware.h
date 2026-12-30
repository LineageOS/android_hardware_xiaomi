/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include "HeartRateMonitor.h"

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

// Heart rate measurement with a Goodix under-display fingerprint sensor
std::unique_ptr<HeartRateDetector> createHeartRateDetector();
std::unique_ptr<FingerprintLight> createFingerprintLight();
std::unique_ptr<FingerprintTouch> createFingerprintTouch();

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android
