/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <android/native_window.h>
#include <camera/NdkCameraManager.h>
#include <media/NdkImageReader.h>

#include <chrono>
#include <condition_variable>
#include <functional>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

namespace aidl::android::hardware::biometrics::face {

class CameraSource {
  public:
    static constexpr int kWidth = 640;
    static constexpr int kHeight = 480;

    ~CameraSource();

    bool start(ANativeWindow* preview);
    void stop();

    bool nextFrame(std::vector<uint8_t>* nv21, std::chrono::steady_clock::time_point deadline,
                   const std::function<bool()>& shouldStop);

    bool failed() const;
    // Includes the preview surface rotation after the first frame of enrollment.
    int sensorOrientation() const {
        return (mSensorOrientation + mDisplayRotation.value_or(0)) % 360;
    }

  private:
    static void onImageAvailable(void* context, AImageReader* reader);
    static void onDisconnected(void* context, ACameraDevice* device);
    static void onError(void* context, ACameraDevice* device, int error);

    bool findFrontCamera();
    bool configureSession();
    void markFailed();
    static bool copyImage(AImage* image, std::vector<uint8_t>* nv21);
    bool renderPreview(const std::vector<uint8_t>& nv21);

    ACameraManager* mManager = nullptr;
    std::string mCameraId;
    int mSensorOrientation = 270;
    std::optional<int> mDisplayRotation;
    bool mSupportsContinuousAf = false;

    ANativeWindow* mPreview = nullptr;
    ACameraDevice* mDevice = nullptr;
    AImageReader* mReader = nullptr;
    ACaptureSessionOutputContainer* mOutputs = nullptr;
    ACaptureSessionOutput* mSessionOutput = nullptr;
    ACameraOutputTarget* mTarget = nullptr;
    ACaptureRequest* mRequest = nullptr;
    ACameraCaptureSession* mSession = nullptr;

    mutable std::mutex mMutex;
    std::condition_variable mCond;
    bool mFrameAvailable = false;
    bool mFailed = false;
};

}  // namespace aidl::android::hardware::biometrics::face
