/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "android.hardware.biometrics.face-service.xiaomi-legacy"

#include "CameraSource.h"

#include <android-base/logging.h>
#include <camera/NdkCameraDevice.h>
#include <camera/NdkCameraMetadata.h>
#include <vndk/window.h>

#include <algorithm>
#include <cstring>
#include <utility>

namespace aidl::android::hardware::biometrics::face {

namespace {

constexpr int kMaxImages = 4;
constexpr uint8_t kAfMode = ACAMERA_CONTROL_AF_MODE_CONTINUOUS_PICTURE;

uint8_t clamp8(int v) {
    return static_cast<uint8_t>(std::clamp(v, 0, 255));
}

int previewRotation(ANativeWindow* window) {
    int hint;
    if (ANativeWindow_query(window, ANATIVEWINDOW_QUERY_TRANSFORM_HINT, &hint) != 0) return 0;
    switch (hint) {
        case ANATIVEWINDOW_TRANSFORM_ROTATE_90:
            return 90;
        case ANATIVEWINDOW_TRANSFORM_ROTATE_180:
            return 180;
        case ANATIVEWINDOW_TRANSFORM_ROTATE_270:
            return 270;
        default:
            return 0;
    }
}

bool supportsFrameSize(const ACameraMetadata* chars) {
    ACameraMetadata_const_entry streams;
    if (ACameraMetadata_getConstEntry(chars, ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS,
                                      &streams) != ACAMERA_OK) {
        return false;
    }
    for (size_t i = 0; i + 3 < streams.count; i += 4) {
        const int32_t* config = streams.data.i32 + i;
        if (config[0] == AIMAGE_FORMAT_YUV_420_888 && config[1] == CameraSource::kWidth &&
            config[2] == CameraSource::kHeight &&
            config[3] == ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS_OUTPUT) {
            return true;
        }
    }
    return false;
}

struct Plane {
    uint8_t* data;
    int32_t rowStride;
    int32_t pixelStride;

    bool read(AImage* image, int index, int width, int height) {
        int length;
        if (AImage_getPlaneData(image, index, &data, &length) != AMEDIA_OK || !data ||
            AImage_getPlaneRowStride(image, index, &rowStride) != AMEDIA_OK ||
            AImage_getPlanePixelStride(image, index, &pixelStride) != AMEDIA_OK ||
            pixelStride <= 0) {
            return false;
        }
        // Gralloc need not expose padding after the last pixel of the final row.
        const int64_t rowBytes = int64_t{width - 1} * pixelStride + 1;
        return rowStride >= rowBytes && int64_t{height - 1} * rowStride + rowBytes <= length;
    }
};

}  // namespace

CameraSource::~CameraSource() {
    stop();
    if (mManager) ACameraManager_delete(mManager);
}

bool CameraSource::findFrontCamera() {
    if (!mCameraId.empty()) return true;
    if (!mManager) mManager = ACameraManager_create();

    ACameraIdList* ids = nullptr;
    if (!mManager || ACameraManager_getCameraIdList(mManager, &ids) != ACAMERA_OK) {
        LOG(ERROR) << "Failed to list cameras";
        return false;
    }

    for (int i = 0; i < ids->numCameras && mCameraId.empty(); i++) {
        ACameraMetadata* chars = nullptr;
        if (ACameraManager_getCameraCharacteristics(mManager, ids->cameraIds[i], &chars) !=
            ACAMERA_OK) {
            continue;
        }

        ACameraMetadata_const_entry entry;
        if (ACameraMetadata_getConstEntry(chars, ACAMERA_LENS_FACING, &entry) == ACAMERA_OK &&
            entry.count && entry.data.u8[0] == ACAMERA_LENS_FACING_FRONT &&
            supportsFrameSize(chars)) {
            mCameraId = ids->cameraIds[i];
            if (ACameraMetadata_getConstEntry(chars, ACAMERA_SENSOR_ORIENTATION, &entry) ==
                        ACAMERA_OK &&
                entry.count) {
                mSensorOrientation = entry.data.i32[0];
            }
            if (ACameraMetadata_getConstEntry(chars, ACAMERA_CONTROL_AF_AVAILABLE_MODES, &entry) ==
                        ACAMERA_OK &&
                entry.count) {
                mSupportsContinuousAf = memchr(entry.data.u8, kAfMode, entry.count) != nullptr;
            }
        }
        ACameraMetadata_free(chars);
    }
    ACameraManager_deleteCameraIdList(ids);

    if (mCameraId.empty()) {
        LOG(ERROR) << "No front camera supports 640x480 YUV";
        return false;
    }
    return true;
}

// The listener only wakes the session worker. All image and surface access stays on
// that worker, serialized with stop(), including when enrollment is canceled.
void CameraSource::onImageAvailable(void* context, AImageReader*) {
    auto* self = static_cast<CameraSource*>(context);
    std::lock_guard lock(self->mMutex);
    self->mFrameAvailable = true;
    self->mCond.notify_one();
}

// Settings displays the 640x480 buffer in a square SurfaceView. Map the centered
// square crop across the entire buffer so that faces keep their proportions on screen.
bool CameraSource::renderPreview(const std::vector<uint8_t>& nv21) {
    ANativeWindow_Buffer buffer;
    if (ANativeWindow_lock(mPreview, &buffer, nullptr) != 0) return false;
    if (!buffer.bits || buffer.format != AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM ||
        buffer.width != kWidth || buffer.height != kHeight || buffer.stride < kWidth) {
        ANativeWindow_unlockAndPost(mPreview);
        return false;
    }

    // The first lock connects the parceled Surface and populates its transform hint.
    // Settings locks the enrollment orientation for the lifetime of this Surface.
    if (!mDisplayRotation) mDisplayRotation = previewRotation(mPreview);
    const int rotation = sensorOrientation();
    constexpr int cropLeft = (kWidth - kHeight) / 2;
    const uint8_t* vu = nv21.data() + kWidth * kHeight;
    for (int v = 0; v < kHeight; v++) {
        auto* row = static_cast<uint32_t*>(buffer.bits) + v * buffer.stride;
        for (int u = 0; u < kWidth; u++) {
            // Undo the selfie mirror in display space, then the clockwise sensor rotation.
            const int mirrored = kHeight - 1 - (u * kHeight + kHeight / 2) / kWidth;
            int x, y;
            switch (rotation) {
                case 90:
                    x = v;
                    y = kHeight - 1 - mirrored;
                    break;
                case 180:
                    x = kHeight - 1 - mirrored;
                    y = kHeight - 1 - v;
                    break;
                case 270:
                    x = kHeight - 1 - v;
                    y = mirrored;
                    break;
                default:
                    x = mirrored;
                    y = v;
                    break;
            }
            x += cropLeft;

            int luma = nv21[y * kWidth + x];
            const uint8_t* c = vu + (y / 2) * kWidth + (x & ~1);
            int cr = c[0] - 128, cb = c[1] - 128;
            row[u] = 0xff000000u | clamp8(luma + ((116130 * cb) >> 16)) << 16 |
                     clamp8(luma - ((22554 * cb + 46802 * cr) >> 16)) << 8 |
                     clamp8(luma + ((91881 * cr) >> 16));
        }
    }
    return ANativeWindow_unlockAndPost(mPreview) == 0;
}

void CameraSource::onDisconnected(void* context, ACameraDevice*) {
    LOG(WARNING) << "Camera disconnected";
    static_cast<CameraSource*>(context)->markFailed();
}

void CameraSource::onError(void* context, ACameraDevice*, int error) {
    LOG(ERROR) << "Camera error " << error;
    static_cast<CameraSource*>(context)->markFailed();
}

void CameraSource::markFailed() {
    std::lock_guard lock(mMutex);
    mFailed = true;
    mCond.notify_one();
}

bool CameraSource::failed() const {
    std::lock_guard lock(mMutex);
    return mFailed;
}

bool CameraSource::start(ANativeWindow* preview) {
    if (mDevice || !findFrontCamera()) return false;

    if (preview) {
        if (ANativeWindow_setBuffersGeometry(preview, kWidth, kHeight,
                                             AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM) != 0) {
            LOG(ERROR) << "Failed to configure enrollment preview";
            return false;
        }
        ANativeWindow_acquire(preview);
        mPreview = preview;
    }

    {
        std::lock_guard lock(mMutex);
        mFrameAvailable = false;
        mFailed = false;
    }

    ACameraDevice_StateCallbacks deviceCallbacks{};
    deviceCallbacks.context = this;
    deviceCallbacks.onDisconnected = onDisconnected;
    deviceCallbacks.onError = onError;
    camera_status_t ret =
            ACameraManager_openCamera(mManager, mCameraId.c_str(), &deviceCallbacks, &mDevice);
    if (ret != ACAMERA_OK) {
        LOG(ERROR) << "Failed to open camera " << mCameraId << ": " << ret;
        mDevice = nullptr;
        stop();
        return false;
    }

    if (!configureSession()) {
        stop();
        return false;
    }
    return true;
}

bool CameraSource::configureSession() {
    AImageReader_ImageListener listener = {.context = this, .onImageAvailable = onImageAvailable};
    ANativeWindow* readerWindow = nullptr;
    if (AImageReader_new(kWidth, kHeight, AIMAGE_FORMAT_YUV_420_888, kMaxImages, &mReader) !=
                AMEDIA_OK ||
        AImageReader_setImageListener(mReader, &listener) != AMEDIA_OK ||
        AImageReader_getWindow(mReader, &readerWindow) != AMEDIA_OK ||
        ACaptureSessionOutputContainer_create(&mOutputs) != ACAMERA_OK ||
        ACaptureSessionOutput_create(readerWindow, &mSessionOutput) != ACAMERA_OK ||
        ACaptureSessionOutputContainer_add(mOutputs, mSessionOutput) != ACAMERA_OK ||
        ACameraDevice_createCaptureRequest(mDevice, TEMPLATE_PREVIEW, &mRequest) != ACAMERA_OK ||
        ACameraOutputTarget_create(readerWindow, &mTarget) != ACAMERA_OK ||
        ACaptureRequest_addTarget(mRequest, mTarget) != ACAMERA_OK) {
        LOG(ERROR) << "Failed to configure front camera stream";
        return false;
    }

    if (mSupportsContinuousAf &&
        ACaptureRequest_setEntry_u8(mRequest, ACAMERA_CONTROL_AF_MODE, 1, &kAfMode) != ACAMERA_OK) {
        LOG(WARNING) << "Failed to set continuous autofocus, keeping preview defaults";
    }

    ACameraCaptureSession_stateCallbacks sessionCallbacks = {
            .context = nullptr,
            .onClosed = [](void*, ACameraCaptureSession*) {},
            .onReady = [](void*, ACameraCaptureSession*) {},
            .onActive = [](void*, ACameraCaptureSession*) {},
    };
    camera_status_t ret = ACameraDevice_createCaptureSessionWithSessionParameters(
            mDevice, mOutputs, mRequest, &sessionCallbacks, &mSession);
    if (ret != ACAMERA_OK) {
        LOG(ERROR) << "Failed to create capture session: " << ret;
        mSession = nullptr;
        return false;
    }

    ret = ACameraCaptureSession_setRepeatingRequest(mSession, nullptr, 1, &mRequest, nullptr);
    if (ret != ACAMERA_OK) {
        LOG(ERROR) << "Failed to start repeating request: " << ret;
        return false;
    }
    return true;
}

void CameraSource::stop() {
    if (mReader) AImageReader_setImageListener(mReader, nullptr);
    if (mSession) {
        ACameraCaptureSession_stopRepeating(mSession);
        ACameraCaptureSession_close(std::exchange(mSession, nullptr));
    }
    if (mDevice) ACameraDevice_close(std::exchange(mDevice, nullptr));
    if (mRequest) ACaptureRequest_free(std::exchange(mRequest, nullptr));
    if (mTarget) ACameraOutputTarget_free(std::exchange(mTarget, nullptr));
    if (mOutputs) ACaptureSessionOutputContainer_free(std::exchange(mOutputs, nullptr));
    if (mSessionOutput) ACaptureSessionOutput_free(std::exchange(mSessionOutput, nullptr));
    if (mReader) AImageReader_delete(std::exchange(mReader, nullptr));
    if (mPreview) ANativeWindow_release(std::exchange(mPreview, nullptr));
    mDisplayRotation.reset();
}

bool CameraSource::nextFrame(std::vector<uint8_t>* nv21,
                             std::chrono::steady_clock::time_point deadline,
                             const std::function<bool()>& shouldStop) {
    using Clock = std::chrono::steady_clock;
    while (mReader && !shouldStop() && Clock::now() < deadline) {
        {
            std::unique_lock lock(mMutex);
            if (mFailed) return false;
            if (!mFrameAvailable) {
                // The cancellation signal does not wake this condition variable.
                mCond.wait_until(lock,
                                 std::min(deadline, Clock::now() + std::chrono::milliseconds(50)));
                continue;
            }
            mFrameAvailable = false;
        }

        AImage* image = nullptr;
        const auto ret = AImageReader_acquireLatestImage(mReader, &image);
        // acquireLatestImage can discard older frames whose callbacks are already queued.
        if (ret == AMEDIA_IMGREADER_NO_BUFFER_AVAILABLE) continue;
        if (ret != AMEDIA_OK || !image) {
            LOG(ERROR) << "Failed to read camera image: " << ret;
            markFailed();
            return false;
        }

        bool ok = copyImage(image, nv21);
        AImage_delete(image);
        if (!ok || (mPreview && !renderPreview(*nv21))) {
            LOG(ERROR) << "Invalid camera image or unavailable preview surface";
            markFailed();
            return false;
        }
        return !failed() && !shouldStop() && Clock::now() < deadline;
    }
    return false;
}

bool CameraSource::copyImage(AImage* image, std::vector<uint8_t>* nv21) {
    int32_t width, height;
    Plane y, u, v;
    if (AImage_getWidth(image, &width) != AMEDIA_OK || width != kWidth ||
        AImage_getHeight(image, &height) != AMEDIA_OK || height != kHeight ||
        !y.read(image, 0, width, height) || y.pixelStride != 1 ||
        !u.read(image, 1, width / 2, height / 2) || !v.read(image, 2, width / 2, height / 2)) {
        return false;
    }

    nv21->resize(width * height * 3 / 2);
    uint8_t* dst = nv21->data();
    for (int row = 0; row < height; row++) {
        memcpy(dst + row * width, y.data + row * y.rowStride, width);
    }

    uint8_t* vu = dst + width * height;
    for (int row = 0; row < height / 2; row++) {
        const uint8_t* uRow = u.data + row * u.rowStride;
        const uint8_t* vRow = v.data + row * v.rowStride;
        for (int col = 0; col < width / 2; col++) {
            *vu++ = vRow[col * v.pixelStride];
            *vu++ = uRow[col * u.pixelStride];
        }
    }
    return true;
}

}  // namespace aidl::android::hardware::biometrics::face
