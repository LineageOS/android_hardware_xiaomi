/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "HeartRateSensor.h"

#include <hardware/sensors.h>
#include <utils/SystemClock.h>

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

using ::android::hardware::sensors::V1_0::MetaDataEventType;
using ::android::hardware::sensors::V1_0::SensorFlagBits;
using ::android::hardware::sensors::V1_0::SensorStatus;

namespace {

SensorStatus getStatus(HeartRateMonitor::Quality quality) {
    switch (quality) {
        case HeartRateMonitor::Quality::NO_CONTACT:
            return SensorStatus::NO_CONTACT;
        case HeartRateMonitor::Quality::UNRELIABLE:
            return SensorStatus::UNRELIABLE;
        case HeartRateMonitor::Quality::ESTIMATE:
            return SensorStatus::ACCURACY_LOW;
        case HeartRateMonitor::Quality::FINAL:
            return SensorStatus::ACCURACY_HIGH;
    }
}

}  // anonymous namespace

HeartRateMonitorSensor::HeartRateMonitorSensor(int32_t sensorHandle,
                                               ISensorsEventCallback* callback,
                                               HeartRateMonitor* monitor)
    : Sensor(sensorHandle, callback), mMonitor(monitor) {
    mSensorInfo.resolution = 1.0f;
    mSensorInfo.power = 0;
    mSensorInfo.minDelay = 0;
    mSensorInfo.maxDelay = 0;
    mSensorInfo.flags |= SensorFlagBits::ON_CHANGE_MODE;
}

void HeartRateMonitorSensor::activate(bool enable) {
    std::lock_guard<std::mutex> lock(mActiveMutex);
    if (mActive == enable) {
        return;
    }
    mActive = enable;
    if (enable) {
        mActivation++;
    }
    onActivate(enable, mActivation);
}

Result HeartRateMonitorSensor::flush() {
    std::lock_guard<std::mutex> lock(mActiveMutex);
    if (!mActive) {
        return Result::BAD_VALUE;
    }
    Event event = {};
    event.sensorHandle = mSensorInfo.sensorHandle;
    event.sensorType = SensorType::META_DATA;
    event.u.meta.what = MetaDataEventType::META_DATA_FLUSH_COMPLETE;
    mCallback->postEvents({event}, isWakeUpSensor());
    return Result::OK;
}

void HeartRateMonitorSensor::postEvent(uint32_t activation, Event event) {
    event.sensorHandle = mSensorInfo.sensorHandle;
    event.sensorType = mSensorInfo.type;
    event.timestamp = ::android::elapsedRealtimeNano();

    std::lock_guard<std::mutex> lock(mActiveMutex);
    if (mActive && mActivation == activation) {
        mCallback->postEvents({event}, isWakeUpSensor());
    }
}

HeartRateSensor::HeartRateSensor(int32_t sensorHandle, ISensorsEventCallback* callback,
                                 HeartRateMonitor* monitor)
    : HeartRateMonitorSensor(sensorHandle, callback, monitor) {
    mSensorInfo.name = "Heart Rate Sensor";
    mSensorInfo.type = SensorType::HEART_RATE;
    mSensorInfo.typeAsString = SENSOR_STRING_TYPE_HEART_RATE;
    mSensorInfo.requiredPermission = SENSOR_PERMISSION_READ_HEART_RATE;
    mSensorInfo.maxRange = 255.0f;
}

void HeartRateSensor::onActivate(bool enable, uint32_t activation) {
    if (!enable) {
        mMonitor->setReadingCallback(nullptr);
        return;
    }
    mMonitor->setReadingCallback([this, activation](const HeartRateMonitor::Reading& reading) {
        Event event = {};
        event.u.heartRate.bpm = reading.bpm;
        event.u.heartRate.status = getStatus(reading.quality);
        postEvent(activation, event);
    });
}

HeartRateProgressSensor::HeartRateProgressSensor(int32_t sensorHandle,
                                                 ISensorsEventCallback* callback,
                                                 HeartRateMonitor* monitor)
    : HeartRateMonitorSensor(sensorHandle, callback, monitor) {
    mSensorInfo.name = "Heart Rate Progress Sensor";
    mSensorInfo.type =
            static_cast<SensorType>(static_cast<int32_t>(SensorType::DEVICE_PRIVATE_BASE) + 4);
    mSensorInfo.typeAsString = "org.lineageos.sensor.heart_rate_progress";
    mSensorInfo.requiredPermission = "android.permission.USE_BIOMETRIC_INTERNAL";
    mSensorInfo.maxRange = 2048.0f;
}

void HeartRateProgressSensor::onActivate(bool enable, uint32_t activation) {
    if (!enable) {
        mMonitor->setProgressCallback(nullptr);
        return;
    }
    mMonitor->setProgressCallback([this, activation](const HeartRateMonitor::Progress& progress) {
        Event event = {};
        event.u.data[0] = static_cast<float>(progress.state);
        event.u.data[1] = progress.percent;
        event.u.data[2] = progress.bpm;
        event.u.data[3] = progress.wave;
        event.u.data[4] = static_cast<float>(progress.error);
        postEvent(activation, event);
    });
}

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android
