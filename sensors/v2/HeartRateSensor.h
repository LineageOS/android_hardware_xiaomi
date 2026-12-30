/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include "HeartRateMonitor.h"
#include "Sensor.h"

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

// Events are sent from the monitor's thread, the thread of the base class stays idle because
// mIsEnabled is never set.
class HeartRateMonitorSensor : public Sensor {
  public:
    HeartRateMonitorSensor(int32_t sensorHandle, ISensorsEventCallback* callback,
                           HeartRateMonitor* monitor);

    void batch(int32_t /* samplingPeriodNs */) override {}
    void activate(bool enable) override;
    Result flush() override;

  protected:
    virtual void onActivate(bool enable, uint32_t activation) = 0;
    // Drops the event if the sensor was disabled since that activation
    void postEvent(uint32_t activation, Event event);

    HeartRateMonitor* const mMonitor;

  private:
    std::mutex mActiveMutex;
    bool mActive = false;
    uint32_t mActivation = 0;
};

class HeartRateSensor : public HeartRateMonitorSensor {
  public:
    HeartRateSensor(int32_t sensorHandle, ISensorsEventCallback* callback,
                    HeartRateMonitor* monitor);

  protected:
    void onActivate(bool enable, uint32_t activation) override;
};

class HeartRateProgressSensor : public HeartRateMonitorSensor {
  public:
    HeartRateProgressSensor(int32_t sensorHandle, ISensorsEventCallback* callback,
                            HeartRateMonitor* monitor);

  protected:
    void onActivate(bool enable, uint32_t activation) override;
};

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android
