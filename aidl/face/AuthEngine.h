/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <aidl/android/hardware/biometrics/face/AcquiredInfo.h>
#include <aidl/android/hardware/biometrics/face/Error.h>

#include <optional>
#include <string>

#include "ST.h"

namespace aidl::android::hardware::biometrics::face {

struct Frame {
    const uint8_t* nv21;
    int width;
    int height;
};

class AuthEngine {
  public:
    static constexpr int kEnrollFrames = 5;

    struct Result {
        AcquiredInfo info = AcquiredInfo::UNKNOWN;
        int remaining = -1;
        bool done = false;
        bool compared = false;
        int faceId = -1;
        std::optional<Error> error = std::nullopt;
    };

    ~AuthEngine();
    bool init(const std::string& directory);
    void deinit();

    std::optional<Error> beginEnroll(int orientation);
    Result enroll(const Frame& frame);
    std::optional<Error> beginAuthenticate(int orientation);
    Result authenticate(const Frame& frame, int faceId);
    bool removeTemplate();

  private:
    bool loadSymbols();

    void* mLib = nullptr;
    std::string mDirectory;
    int mAccepted = 0;

#define ST_FN(ret, name, ...) ret (*name)(__VA_ARGS__) = nullptr
    ST_FN(int, initLicense, const char*);
    ST_FN(int, authInit, const char*, int);
    ST_FN(void, authDeinit);
    ST_FN(int, authReset);
    ST_FN(int, setFaceOrientation, int);
    ST_FN(int, setImageNumber, int);
    ST_FN(int, authEnroll, const st::st_image_t*, int, int*);
    ST_FN(int, authUnlock, const st::st_image_t*, int, const int*, int);
    ST_FN(int, deleteAllFaces);
#undef ST_FN
};

}  // namespace aidl::android::hardware::biometrics::face
