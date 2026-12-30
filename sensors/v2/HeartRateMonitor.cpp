/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "HeartRateMonitor.h"

#include <log/log.h>
#include <poll.h>
#include <pthread.h>
#include <sys/eventfd.h>
#include <unistd.h>

#include <algorithm>
#include <variant>

using namespace std::chrono_literals;

namespace {

constexpr auto kHoldTime = 500ms;
constexpr auto kTouchReadInterval = 20ms;
constexpr auto kLightTimeout = 1s;
// The first samples are not reported
constexpr auto kFirstSampleTimeout = 2s;
constexpr auto kSampleTimeout = 1s;
constexpr auto kMeasurementTimeout = 20s;

constexpr int32_t kDefaultMaxIndex = 150;
constexpr int32_t kErrorBadImage = 1028;

}  // anonymous namespace

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

class HeartRateMonitor::Inbox : public HeartRateListener {
  public:
    struct LightReady {};
    struct LightLost {};
    struct DetectorDied {};
    struct Exit {};
    using Message = std::variant<ReadingCallback, ProgressCallback, LightReady, LightLost,
                                 HeartRateSample, DetectorDied, Exit>;

    Inbox() : mFd(eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK)) {}

    int fd() const { return mFd.get(); }

    void push(Message message) {
        {
            std::lock_guard<std::mutex> lock(mMutex);
            mMessages.push_back(std::move(message));
        }
        eventfd_write(mFd.get(), 1);
    }

    std::vector<Message> takeAll() {
        eventfd_t count;
        eventfd_read(mFd.get(), &count);
        std::lock_guard<std::mutex> lock(mMutex);
        return std::exchange(mMessages, {});
    }

    void discardMeasurement() {
        std::lock_guard<std::mutex> lock(mMutex);
        std::erase_if(mMessages, [](const Message& message) {
            return std::holds_alternative<LightReady>(message) ||
                   std::holds_alternative<LightLost>(message) ||
                   std::holds_alternative<HeartRateSample>(message);
        });
    }

    void onLightReady() override { push(LightReady{}); }
    void onLightLost() override { push(LightLost{}); }
    void onSample(const HeartRateSample& sample) override { push(sample); }
    void onDetectorDied() override { push(DetectorDied{}); }

  private:
    const android::base::unique_fd mFd;
    std::mutex mMutex;
    std::vector<Message> mMessages;
};

HeartRateMonitor::HeartRateMonitor(std::unique_ptr<HeartRateDetector> detector,
                                   std::unique_ptr<FingerprintLight> light,
                                   std::unique_ptr<FingerprintTouch> touch)
    : mDetector(std::move(detector)),
      mLight(std::move(light)),
      mTouch(std::move(touch)),
      mInbox(std::make_shared<Inbox>()) {
    if (mInbox->fd() < 0) {
        ALOGE("failed to create heart rate event fd: %d", errno);
        return;
    }
    mDetector->setListener(mInbox);
    mLight->setListener(mInbox);
    mThread = std::thread(&HeartRateMonitor::run, this);
}

HeartRateMonitor::~HeartRateMonitor() {
    if (mThread.joinable()) {
        mInbox->push(Inbox::Exit{});
        mThread.join();
    }
}

void HeartRateMonitor::setReadingCallback(ReadingCallback callback) {
    mInbox->push(std::move(callback));
}

void HeartRateMonitor::setProgressCallback(ProgressCallback callback) {
    mInbox->push(std::move(callback));
}

void HeartRateMonitor::run() {
    pthread_setname_np(pthread_self(), "heart_rate");

    while (true) {
        // Negative fds are ignored by poll()
        struct pollfd fds[] = {
                {.fd = mInbox->fd(), .events = POLLIN},
                {.fd = mInputsOpen && Clock::now() >= mNextTouchRead ? mTouch->fd() : -1,
                 .events = POLLIN},
        };
        if (poll(fds, std::size(fds), getPollTimeout()) < 0) {
            if (errno != EINTR) {
                ALOGE("failed to poll for heart rate events: %d", errno);
                std::this_thread::sleep_for(kTouchReadInterval);
            }
            continue;
        }

        if (fds[1].revents & (POLLERR | POLLHUP | POLLNVAL)) {
            ALOGE("lost the touch device");
            fail(Error::FAILED);
            closeInputs();
        }

        for (auto& message : mInbox->takeAll()) {
            if (auto* reading = std::get_if<ReadingCallback>(&message)) {
                handleReadingCallback(std::move(*reading));
            } else if (auto* progress = std::get_if<ProgressCallback>(&message)) {
                handleProgressCallback(std::move(*progress));
            } else if (auto* sample = std::get_if<HeartRateSample>(&message)) {
                handleSample(*sample);
            } else if (std::holds_alternative<Inbox::LightReady>(message)) {
                handleLightReady();
            } else if (std::holds_alternative<Inbox::LightLost>(message)) {
                handleLightLost();
            } else if (std::holds_alternative<Inbox::DetectorDied>(message)) {
                handleDetectorDied();
            } else {
                stopMeasurement();
                closeInputs();
                return;
            }
        }

        if (mInputsOpen) {
            if (fds[1].revents & POLLIN) {
                mTouch->discardEvents();
                // A resting finger reports several hundred events per second
                mNextTouchRead = Clock::now() + kTouchReadInterval;
            }
            handleTouch();
        }
        handleTimeouts();
    }
}

int HeartRateMonitor::getPollTimeout() const {
    std::optional<TimePoint> next;
    auto add = [&next](TimePoint time) { next = next ? std::min(*next, time) : time; };

    if (mInputsOpen && Clock::now() < mNextTouchRead) add(mNextTouchRead);
    if (mPressedSince) add(*mPressedSince + kHoldTime);
    if (mMeasurement) add(std::min(mMeasurement->end, mMeasurement->stallEnd));
    if (!next) return -1;

    auto delay = std::chrono::ceil<std::chrono::milliseconds>(*next - Clock::now());
    return std::max<int>(delay.count(), 0);
}

void HeartRateMonitor::handleReadingCallback(ReadingCallback callback) {
    if (!callback) {
        mReadingCallback = nullptr;
        endSession();
        return;
    }

    endSession();
    mReadingCallback = std::move(callback);
    mReading = {};
    mReadingCallback(mReading);
    setProgress({.state = State::WAITING});
    if (mProgressCallback) {
        openInputs();
    }
}

void HeartRateMonitor::handleProgressCallback(ProgressCallback callback) {
    if (callback) {
        mProgressCallback = std::move(callback);
        mProgressCallback(mProgress);
        if (mProgress.state == State::WAITING) {
            openInputs();
        }
        return;
    }

    mProgressCallback = nullptr;
    // Without a visible target the session is over until the heart rate sensor is enabled again
    if (mProgress.state != State::DONE) {
        endSession();
    }
}

void HeartRateMonitor::handleLightReady() {
    if (!mMeasurement || mMeasurement->capturing) {
        return;
    }
    if (!mDetector->startCapture()) {
        fail(Error::FAILED);
        return;
    }
    mMeasurement->capturing = true;
    mMeasurement->stallEnd = Clock::now() + kFirstSampleTimeout;
}

void HeartRateMonitor::handleLightLost() {
    if (mMeasurement) {
        fail(Error::BUSY);
    }
}

void HeartRateMonitor::handleSample(const HeartRateSample& sample) {
    if (!mMeasurement || !mMeasurement->capturing) {
        return;
    }
    if (sample.error != 0) {
        ALOGE("heart rate measurement failed at %d: %d", sample.index, sample.error);
        fail(sample.error == kErrorBadImage ? Error::BAD_SIGNAL : Error::FAILED);
        return;
    }
    mMeasurement->stallEnd = Clock::now() + kSampleTimeout;

    const int32_t maxIndex = sample.maxIndex > 0 ? sample.maxIndex : kDefaultMaxIndex;
    const int32_t index = std::clamp(sample.index, 0, maxIndex);
    if (sample.bpm <= 0 && index >= maxIndex * 2 / 3) {
        fail(Error::BAD_SIGNAL);
        return;
    }

    Progress progress = {
            .state = State::MEASURING,
            .percent = 100.0f * index / maxIndex,
            .bpm = sample.bpm > 0 ? sample.bpm : NAN,
            .wave = static_cast<float>(sample.wave),
    };
    if (index == maxIndex) {
        stopMeasurement();
        closeInputs();
        progress.state = State::DONE;
        setProgress(progress);
        setReading({static_cast<float>(sample.bpm), Quality::FINAL});
        return;
    }
    setProgress(progress);
    if (sample.bpm > 0) {
        setReading({static_cast<float>(sample.bpm), Quality::ESTIMATE});
    }
}

void HeartRateMonitor::handleDetectorDied() {
    if (!mDetector->isAlive() && mMeasurement) {
        fail(Error::FAILED);
    }
}

void HeartRateMonitor::handleTouch() {
    const bool pressed = mTouch->isPressed();

    if (mMeasurement) {
        if (pressed) {
            return;
        }
        fail(Error::FINGER_LIFTED);
    }

    if (!pressed) {
        mPressedSince.reset();
        mSkipTouch = false;
        if (mProgress.state == State::ERROR) {
            setProgress({.state = State::WAITING});
        }
        return;
    }

    if (mProgress.state != State::WAITING || mSkipTouch) {
        return;
    }
    if (!mPressedSince) {
        mPressedSince = Clock::now();
        // Fingerprint authentication uses this touch
        mSkipTouch = mLight->isBusy();
    } else if (Clock::now() - *mPressedSince >= kHoldTime) {
        startMeasurement();
    }
    if (mSkipTouch) {
        mPressedSince.reset();
    }
}

void HeartRateMonitor::handleTimeouts() {
    if (!mMeasurement) {
        return;
    }
    const auto now = Clock::now();
    if (now >= mMeasurement->end) {
        ALOGE("heart rate measurement took too long");
        fail(Error::FAILED);
    } else if (now >= mMeasurement->stallEnd) {
        ALOGE("heart rate measurement stalled, capturing: %d", mMeasurement->capturing);
        fail(Error::FAILED);
    }
}

void HeartRateMonitor::openInputs() {
    if (mInputsOpen) {
        return;
    }
    if (!mTouch->open()) {
        mTouch->close();
        fail(Error::FAILED);
        return;
    }
    mInputsOpen = true;
    mNextTouchRead = {};
    mPressedSince.reset();
    // Wait for a new touch, nothing is known about the current one
    mSkipTouch = mTouch->isPressed();
}

void HeartRateMonitor::closeInputs() {
    if (!mInputsOpen) {
        return;
    }
    mInputsOpen = false;
    mPressedSince.reset();
    mTouch->close();
}

void HeartRateMonitor::startMeasurement() {
    if (mLight->isBusy()) {
        mSkipTouch = true;
        return;
    }

    mPressedSince.reset();
    mInbox->discardMeasurement();
    if (!mDetector->prepare()) {
        fail(Error::FAILED);
        return;
    }
    const auto now = Clock::now();
    mMeasurement = {.end = now + kMeasurementTimeout, .stallEnd = now + kLightTimeout};
    if (!mLight->turnOn()) {
        fail(mLight->isBusy() ? Error::BUSY : Error::FAILED);
        return;
    }
    setProgress({.state = State::MEASURING});
}

void HeartRateMonitor::stopMeasurement() {
    if (!mMeasurement) {
        return;
    }
    mDetector->stopCapture();
    mLight->turnOff();
    mDetector->finish();
    mMeasurement.reset();
}

void HeartRateMonitor::endSession() {
    stopMeasurement();
    closeInputs();
    setReading({});
    if (mProgress.state != State::IDLE) {
        setProgress({});
    }
}

void HeartRateMonitor::fail(Error error) {
    stopMeasurement();
    Progress progress = mProgress;
    progress.state = State::ERROR;
    progress.bpm = NAN;
    progress.wave = NAN;
    progress.error = error;
    setProgress(progress);
    setReading(
            {.quality = error == Error::FINGER_LIFTED ? Quality::NO_CONTACT : Quality::UNRELIABLE});
}

void HeartRateMonitor::setProgress(const Progress& progress) {
    mProgress = progress;
    if (mProgressCallback) {
        mProgressCallback(mProgress);
    }
}

void HeartRateMonitor::setReading(const Reading& reading) {
    if (mReading == reading) {
        return;
    }
    mReading = reading;
    if (mReadingCallback) {
        mReadingCallback(mReading);
    }
}

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android
