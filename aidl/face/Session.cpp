/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "Session.h"

#include <android-base/properties.h>
#include <android/native_window_aidl.h>
#include <util/CancellationSignal.h>

#include <algorithm>
#include <cstdlib>

namespace aidl::android::hardware::biometrics::face {

using namespace std::chrono_literals;
using ::aidl::android::hardware::NativeWindow;

namespace {

constexpr auto kAuthTimeout = 5s;
constexpr auto kEnrollTimeout = 60s;
constexpr auto kChallengeTimeout = 10min;
// Android CDD 7.3.10, C-1-8 limits convenience sensors to three failed attempts.
constexpr int kLockoutFailures = 3;

bool isCredentialToken(const keymaster::HardwareAuthToken& hat) {
    // Gatekeeper and the framework own credential verification for this convenience HAL.
    return hat.authenticatorType == keymaster::HardwareAuthenticatorType::PASSWORD &&
           hat.userId != 0 && hat.timestamp.milliSeconds > 0 && hat.mac.size() == 32 &&
           std::any_of(hat.mac.begin(), hat.mac.end(), [](uint8_t b) { return b != 0; });
}

std::chrono::milliseconds credentialTime() {
#if defined(__aarch64__)
    // Qualcomm Gatekeeper timestamps follow QTimer, which starts before Linux
    // CLOCK_BOOTTIME. The difference depends on time spent in the bootloader.
    if (::android::base::GetProperty("ro.hardware", "") == "qcom") {
        uint64_t frequency, ticks;
        asm volatile("mrs %0, cntfrq_el0" : "=r"(frequency));
        asm volatile("isb; mrs %0, cntvct_el0" : "=r"(ticks));
        if (frequency == 0) return 0ms;

        return std::chrono::seconds(ticks / frequency) +
               std::chrono::milliseconds((ticks % frequency) * 1000 / frequency);
    }
#endif
    return std::chrono::duration_cast<std::chrono::milliseconds>(
            ::android::base::boot_clock::now().time_since_epoch());
}

// Xiaomi reports angles counterclockwise from the sensor and display rotation.
int faceOrientation(int sensorOrientation) {
    switch (sensorOrientation) {
        case 0:
            return st::CV_FACE_UP;
        case 90:
            return st::CV_FACE_LEFT;
        case 180:
            return st::CV_FACE_DOWN;
        default:
            return st::CV_FACE_RIGHT;
    }
}

// Xiaomi's tablet enrollment mirrors the input before feature extraction.
// Authentication and the on-screen preview use the original camera frame.
void mirrorTabletEnrollment(uint8_t* nv21, int orientation) {
    constexpr int width = CameraSource::kWidth;
    constexpr int height = CameraSource::kHeight;
    auto* vu = nv21 + width * height;

    if (orientation == st::CV_FACE_UP) {
        for (auto* row = nv21; row < vu; row += width) {
            std::reverse(row, row + width);
        }
        for (int row = 0; row < height / 2; row++, vu += width) {
            for (int x = 0; x < width / 2; x += 2) {
                std::swap_ranges(vu + x, vu + x + 2, vu + width - x - 2);
            }
        }
    } else if (orientation == st::CV_FACE_LEFT) {
        auto flipRows = [](uint8_t* plane, int rows) {
            for (int y = 0; y < rows / 2; y++) {
                auto* row = plane + y * width;
                std::swap_ranges(row, row + width, plane + (rows - 1 - y) * width);
            }
        };
        flipRows(nv21, height);
        flipRows(vu, height / 2);
    }
}

AuthenticationFrame authFrame(AcquiredInfo info) {
    AuthenticationFrame frame;
    frame.data.acquiredInfo = info;
    return frame;
}

EnrollmentFrame enrollFrame(AcquiredInfo info, EnrollmentStage stage) {
    EnrollmentFrame frame;
    frame.stage = stage;
    frame.data.acquiredInfo = info;
    return frame;
}

}  // namespace

Session::Session(std::shared_ptr<Hardware> hw, int32_t userId, std::shared_ptr<ISessionCallback> cb)
    : mHw(std::move(hw)),
      mDirectory("/data/vendor_de/" + std::to_string(userId) + "/facedata"),
      mCb(std::move(cb)) {}

template <typename F>
ndk::ScopedAStatus Session::schedule(F op) {
    auto task = Callable::from([self = ref<Session>(), op = std::move(op)] { op(); });
    if (mClosed || !mHw->worker.schedule(std::move(task))) {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
    }
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Session::scheduleCancellable(
        std::function<void(const std::future<void>&)> op,
        std::shared_ptr<common::ICancellationSignal>* signal) {
    std::promise<void> promise;
    auto future = promise.get_future();
    *signal = SharedRefBase::make<CancellationSignal>(std::move(promise));
    return schedule([this, op = std::move(op), cancel = std::move(future)] {
        if (mClosed || shouldCancel(cancel)) {
            mCb->onError(Error::CANCELED, 0);
            return;
        }
        op(cancel);
    });
}

ndk::ScopedAStatus Session::generateChallenge() {
    return schedule([this] {
        auto now = ::android::base::boot_clock::now();
        std::erase_if(mChallenges, [now](const auto& entry) { return entry.second <= now; });
        int64_t challenge;
        arc4random_buf(&challenge, sizeof(challenge));
        mChallenges[challenge] = now + kChallengeTimeout;
        mCb->onChallengeGenerated(challenge);
    });
}

ndk::ScopedAStatus Session::revokeChallenge(int64_t challenge) {
    return schedule([this, challenge] {
        mChallenges.erase(challenge);
        mCb->onChallengeRevoked(challenge);
    });
}

ndk::ScopedAStatus Session::getEnrollmentConfig(EnrollmentType,
                                                std::vector<EnrollmentStageConfig>* return_val) {
    *return_val = {};
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Session::enroll(const keymaster::HardwareAuthToken& hat, EnrollmentType,
                                   const std::vector<Feature>&, const std::optional<NativeHandle>&,
                                   std::shared_ptr<common::ICancellationSignal>* return_val) {
    return scheduleEnroll(hat, nullptr, return_val);
}

ndk::ScopedAStatus Session::scheduleEnroll(const keymaster::HardwareAuthToken& hat,
                                           ANativeWindow* preview,
                                           std::shared_ptr<common::ICancellationSignal>* signal) {
    auto window = std::make_shared<NativeWindow>(preview);
    return scheduleCancellable(
            [this, hat, window](const std::future<void>& cancel) {
                doEnroll(hat, window->get(), cancel);
            },
            signal);
}

void Session::doEnroll(const keymaster::HardwareAuthToken& hat, ANativeWindow* preview,
                       const std::future<void>& cancel) {
    auto challenge = mChallenges.find(hat.challenge);
    if (!isCredentialToken(hat) || challenge == mChallenges.end() ||
        challenge->second <= ::android::base::boot_clock::now()) {
        mCb->onError(Error::UNABLE_TO_PROCESS, 0);
        return;
    }

    auto enrollment = Enrollment::load(mDirectory);
    if (!enrollment || enrollment->id) {
        mCb->onError(enrollment ? Error::NO_SPACE : Error::UNABLE_TO_PROCESS, 0);
        return;
    }

    AuthEngine& auth = mHw->auth;
    CameraSource& camera = mHw->camera;
    if (!auth.init(mDirectory) || !camera.start(preview)) {
        mCb->onError(Error::UNABLE_TO_PROCESS, 0);
        return;
    }

    enrollment->id = arc4random_uniform(INT32_MAX) + 1;
    enrollment->secureUserId = hat.userId;
    auto deadline = std::chrono::steady_clock::now() + kEnrollTimeout;
    auto cancelled = [&] { return mClosed || shouldCancel(cancel); };

    std::vector<uint8_t> nv21;
    AuthEngine::Result result;
    int lastRemaining = AuthEngine::kEnrollFrames;
    AcquiredInfo lastInfo = AcquiredInfo::UNKNOWN;
    const bool tablet =
            ::android::base::GetProperty("ro.build.characteristics", "").find("tablet") !=
            std::string::npos;
    int orientation = 0;

    while (camera.nextFrame(&nv21, deadline, cancelled)) {
        if (!orientation) {
            orientation = faceOrientation(camera.sensorOrientation());
            if (auto error = auth.beginEnroll(orientation)) {
                camera.stop();
                mCb->onError(*error, 0);
                return;
            }
            mCb->onEnrollmentFrame(enrollFrame(AcquiredInfo::FIRST_FRAME_RECEIVED,
                                               EnrollmentStage::FIRST_FRAME_RECEIVED));
        }
        if (tablet) mirrorTabletEnrollment(nv21.data(), orientation);

        result = auth.enroll({nv21.data(), CameraSource::kWidth, CameraSource::kHeight});
        if (result.error || result.done) break;
        if (result.info != lastInfo) {
            mCb->onEnrollmentFrame(enrollFrame(result.info, EnrollmentStage::HOLD_STILL_IN_CENTER));
            lastInfo = result.info;
        }
        if (result.remaining > 0 && result.remaining != lastRemaining) {
            mCb->onEnrollmentProgress(enrollment->id, result.remaining);
            lastRemaining = result.remaining;
        }
    }
    camera.stop();

    if (cancelled()) {
        result.error = Error::CANCELED;
    } else if (camera.failed()) {
        result.error = Error::UNABLE_TO_PROCESS;
    } else if (result.done) {
        enrollment->faceId = result.faceId;
        if (!enrollment->save(mDirectory)) result.error = Error::UNABLE_TO_PROCESS;
    }
    if (!result.done || result.error) {
        if (orientation) auth.removeTemplate();
        mCb->onError(result.error.value_or(Error::TIMEOUT), 0);
        return;
    }

    mCb->onEnrollmentFrame(enrollFrame(AcquiredInfo::GOOD, EnrollmentStage::ENROLLMENT_FINISHED));
    mCb->onEnrollmentProgress(enrollment->id, 0);
}

ndk::ScopedAStatus Session::authenticate(int64_t,
                                         std::shared_ptr<common::ICancellationSignal>* return_val) {
    return scheduleCancellable([this](const auto& cancel) { doAuthenticate(cancel); }, return_val);
}

void Session::doAuthenticate(const std::future<void>& cancel) {
    auto enrollment = Enrollment::load(mDirectory);
    if (!enrollment || !enrollment->id) {
        mCb->onError(Error::UNABLE_TO_PROCESS, 0);
        return;
    }
    if (enrollment->failures >= kLockoutFailures) {
        mCb->onLockoutPermanent();
        return;
    }

    AuthEngine& auth = mHw->auth;
    CameraSource& camera = mHw->camera;
    if (!auth.init(mDirectory) || !camera.start(nullptr)) {
        mCb->onError(Error::UNABLE_TO_PROCESS, 0);
        return;
    }
    if (auto error = auth.beginAuthenticate(faceOrientation(camera.sensorOrientation()))) {
        camera.stop();
        mCb->onError(*error, 0);
        return;
    }

    auto deadline = std::chrono::steady_clock::now() + kAuthTimeout;
    auto cancelled = [&] { return mClosed || shouldCancel(cancel); };
    std::vector<uint8_t> nv21;
    AuthEngine::Result result;
    AcquiredInfo lastInfo = AcquiredInfo::UNKNOWN;

    while (camera.nextFrame(&nv21, deadline, cancelled)) {
        result = auth.authenticate({nv21.data(), CameraSource::kWidth, CameraSource::kHeight},
                                   enrollment->faceId);
        if (result.error) break;
        if (result.info != lastInfo) {
            mCb->onAuthenticationFrame(authFrame(result.info));
            lastInfo = result.info;
        }
        if (result.compared) break;
    }
    camera.stop();

    if (cancelled()) {
        mCb->onError(Error::CANCELED, 0);
    } else if (camera.failed()) {
        mCb->onError(Error::UNABLE_TO_PROCESS, 0);
    } else if (!result.compared) {
        mCb->onError(result.error.value_or(Error::TIMEOUT), 0);
    } else if (result.done) {
        if (enrollment->failures) {
            enrollment->failures = 0;
            if (!enrollment->save(mDirectory)) {
                mCb->onError(Error::UNABLE_TO_PROCESS, 0);
                return;
            }
        }
        // The V4 callback takes a non-null HAT even for convenience sensors.
        mCb->onAuthenticationSucceeded(enrollment->id, keymaster::HardwareAuthToken{});
    } else {
        enrollment->failures++;
        if (!enrollment->save(mDirectory)) {
            mCb->onError(Error::UNABLE_TO_PROCESS, 0);
        } else if (enrollment->failures >= kLockoutFailures) {
            mCb->onLockoutPermanent();
        } else {
            mCb->onAuthenticationFailed();
        }
    }
}

ndk::ScopedAStatus Session::detectInteraction(
        std::shared_ptr<common::ICancellationSignal>* return_val) {
    return scheduleCancellable([this](const auto&) { mCb->onError(Error::UNABLE_TO_PROCESS, 0); },
                               return_val);
}

ndk::ScopedAStatus Session::enumerateEnrollments() {
    return schedule([this] {
        auto enrollment = Enrollment::load(mDirectory);
        if (enrollment && enrollment->id) {
            mCb->onEnrollmentsEnumerated({enrollment->id});
        } else {
            mCb->onEnrollmentsEnumerated({});
        }
    });
}

ndk::ScopedAStatus Session::removeEnrollments(const std::vector<int32_t>& enrollmentIds) {
    return schedule([this, enrollmentIds] {
        auto enrollment = Enrollment::load(mDirectory);
        if (!enrollment) {
            mCb->onEnrollmentsRemoved({});
            return;
        }
        if (enrollment->id && std::find(enrollmentIds.begin(), enrollmentIds.end(),
                                        enrollment->id) != enrollmentIds.end()) {
            if (!mHw->auth.init(mDirectory) || !mHw->auth.removeTemplate() ||
                !Enrollment::remove(mDirectory)) {
                mCb->onEnrollmentsRemoved({});
                return;
            }
            mHw->auth.deinit();
        }
        mCb->onEnrollmentsRemoved(enrollmentIds);
    });
}

ndk::ScopedAStatus Session::getFeatures() {
    return schedule([this] {
        auto enrollment = Enrollment::load(mDirectory);
        if (enrollment && enrollment->id) {
            mCb->onFeaturesRetrieved({Feature::REQUIRE_ATTENTION});
        } else {
            mCb->onError(Error::UNABLE_TO_PROCESS, 0);
        }
    });
}

ndk::ScopedAStatus Session::setFeature(const keymaster::HardwareAuthToken&, Feature, bool) {
    return schedule([this] { mCb->onError(Error::UNABLE_TO_PROCESS, 0); });
}

ndk::ScopedAStatus Session::getAuthenticatorId() {
    return schedule([this] { mCb->onAuthenticatorIdRetrieved(0); });
}

ndk::ScopedAStatus Session::invalidateAuthenticatorId() {
    return schedule([this] { mCb->onAuthenticatorIdInvalidated(0); });
}

ndk::ScopedAStatus Session::resetLockout(const keymaster::HardwareAuthToken& hat) {
    return schedule([this, hat] {
        auto enrollment = Enrollment::load(mDirectory);
        const auto now = credentialTime();
        const auto timestamp = std::chrono::milliseconds(hat.timestamp.milliSeconds);
        if (!enrollment || !isCredentialToken(hat) || timestamp > now || timestamp < now - 1min ||
            (enrollment->id && enrollment->secureUserId != hat.userId)) {
            mCb->onError(Error::UNABLE_TO_PROCESS, 0);
            return;
        }
        if (enrollment->failures) {
            enrollment->failures = 0;
            if (!enrollment->save(mDirectory)) {
                mCb->onError(Error::UNABLE_TO_PROCESS, 0);
                return;
            }
        }
        mCb->onLockoutCleared();
    });
}

ndk::ScopedAStatus Session::close() {
    if (!mClosed.exchange(true)) {
        auto task = Callable::from([self = ref<Session>()] {
            self->mHw->auth.deinit();
            self->mCb->onSessionClosed();
        });
        if (!mHw->worker.schedule(std::move(task))) {
            return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_STATE);
        }
    }
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Session::authenticateWithContext(
        int64_t operationId, const common::OperationContext&,
        std::shared_ptr<common::ICancellationSignal>* return_val) {
    return authenticate(operationId, return_val);
}

ndk::ScopedAStatus Session::enrollWithContext(
        const keymaster::HardwareAuthToken& hat, EnrollmentType enrollmentType,
        const std::vector<Feature>& features, const std::optional<NativeHandle>& previewSurface,
        const common::OperationContext&, std::shared_ptr<common::ICancellationSignal>* return_val) {
    return enroll(hat, enrollmentType, features, previewSurface, return_val);
}

ndk::ScopedAStatus Session::detectInteractionWithContext(
        const common::OperationContext&, std::shared_ptr<common::ICancellationSignal>* return_val) {
    return detectInteraction(return_val);
}

ndk::ScopedAStatus Session::onContextChanged(const common::OperationContext&) {
    return ndk::ScopedAStatus::ok();
}

ndk::ScopedAStatus Session::enrollWithOptions(
        const FaceEnrollOptions& options,
        std::shared_ptr<common::ICancellationSignal>* return_val) {
    return scheduleEnroll(options.hardwareAuthToken,
                          options.surfacePreview ? options.surfacePreview->get() : nullptr,
                          return_val);
}

}  // namespace aidl::android::hardware::biometrics::face
