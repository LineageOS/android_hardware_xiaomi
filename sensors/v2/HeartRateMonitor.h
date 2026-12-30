/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <android-base/unique_fd.h>

#include <chrono>
#include <cmath>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <thread>
#include <utility>
#include <vector>

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

struct HeartRateSample {
    int32_t error = 0;
    int32_t bpm = 0;
    int32_t index = 0;
    int32_t wave = 0;
    int32_t maxIndex = 0;
};

class HeartRateListener {
  public:
    virtual ~HeartRateListener() = default;
    // These can be called on any thread, including one that is inside a HeartRateDetector call.
    virtual void onLightReady() = 0;
    virtual void onLightLost() = 0;
    virtual void onSample(const HeartRateSample& sample) = 0;
    virtual void onDetectorDied() = 0;
};

class HeartRateDetector {
  public:
    virtual ~HeartRateDetector() = default;
    virtual void setListener(const std::shared_ptr<HeartRateListener>& listener) = 0;
    virtual bool isAlive() = 0;
    // Must not be called while fingerprint authentication may be waiting for the current touch
    virtual bool prepare() = 0;
    virtual bool startCapture() = 0;
    virtual void stopCapture() = 0;
    virtual void finish() = 0;
};

class FingerprintLight {
  public:
    virtual ~FingerprintLight() = default;
    virtual void setListener(const std::shared_ptr<HeartRateListener>& listener) = 0;
    // Whether the fingerprint HAL needs the light
    virtual bool isBusy() = 0;
    virtual bool turnOn() = 0;
    // Does nothing if the light was lost
    virtual void turnOff() = 0;
};

class FingerprintTouch {
  public:
    virtual ~FingerprintTouch() = default;
    virtual bool open() = 0;
    virtual void close() = 0;
    virtual int fd() const = 0;
    virtual void discardEvents() = 0;
    virtual bool isPressed() = 0;
};

class HeartRateMonitor {
  public:
    // The values of State and Error are part of the progress sensor's interface
    enum class State { IDLE = 0, WAITING = 1, MEASURING = 2, DONE = 3, ERROR = 4 };
    enum class Error { NONE = 0, FINGER_LIFTED = 1, BAD_SIGNAL = 2, BUSY = 3, FAILED = 4 };

    struct Progress {
        State state = State::IDLE;
        float percent = 0;
        float bpm = NAN;
        float wave = NAN;
        Error error = Error::NONE;
    };

    enum class Quality { NO_CONTACT, UNRELIABLE, ESTIMATE, FINAL };

    struct Reading {
        float bpm = 0;
        Quality quality = Quality::NO_CONTACT;
        bool operator==(const Reading&) const = default;
    };

    using ProgressCallback = std::function<void(const Progress&)>;
    using ReadingCallback = std::function<void(const Reading&)>;

    HeartRateMonitor(std::unique_ptr<HeartRateDetector> detector,
                     std::unique_ptr<FingerprintLight> light,
                     std::unique_ptr<FingerprintTouch> touch);
    ~HeartRateMonitor();

    // These only queue the request, null disables. Callbacks run on the monitor's thread.
    void setReadingCallback(ReadingCallback callback);
    void setProgressCallback(ProgressCallback callback);

  private:
    using Clock = std::chrono::steady_clock;
    using TimePoint = Clock::time_point;

    class Inbox;

    struct Measurement {
        TimePoint end;
        TimePoint stallEnd;
        bool capturing = false;
    };

    void run();
    int getPollTimeout() const;
    void handleReadingCallback(ReadingCallback callback);
    void handleProgressCallback(ProgressCallback callback);
    void handleLightReady();
    void handleLightLost();
    void handleSample(const HeartRateSample& sample);
    void handleDetectorDied();
    void handleTouch();
    void handleTimeouts();

    void openInputs();
    void closeInputs();
    void startMeasurement();
    void stopMeasurement();
    void endSession();
    void fail(Error error);
    void setProgress(const Progress& progress);
    void setReading(const Reading& reading);

    const std::unique_ptr<HeartRateDetector> mDetector;
    const std::unique_ptr<FingerprintLight> mLight;
    const std::unique_ptr<FingerprintTouch> mTouch;
    const std::shared_ptr<Inbox> mInbox;

    // Only used by the monitor's thread
    ReadingCallback mReadingCallback;
    ProgressCallback mProgressCallback;
    Progress mProgress;
    Reading mReading;
    std::optional<Measurement> mMeasurement;
    std::optional<TimePoint> mPressedSince;
    TimePoint mNextTouchRead;
    bool mInputsOpen = false;
    bool mSkipTouch = false;

    std::thread mThread;
};

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android
