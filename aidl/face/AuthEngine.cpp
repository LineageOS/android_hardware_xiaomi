/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "android.hardware.biometrics.face-service.xiaomi-legacy"

#include "AuthEngine.h"

#include <android-base/logging.h>
#include <dlfcn.h>
#include <ziparchive/zip_archive.h>

#include <algorithm>
#include <type_traits>

namespace aidl::android::hardware::biometrics::face {

using namespace st;

namespace {

constexpr const char* kResources = "/vendor/etc/faceunlock/resources.zip";
constexpr const char* kLibrary =
        "/vendor/etc/faceunlock/resources.zip!/lib/arm64-v8a/libstfaceunlockocl.so";
constexpr const char* kLicenseHeader =
        "############################################################\n# SenseTime License";
constexpr int kPixelFormatNv21 = 3;

std::string readLicense(const char* path) {
    ZipArchiveHandle archive = nullptr;
    ZipEntry64 entry;
    std::string dex;
    bool ok = OpenArchive(path, &archive) == 0 && FindEntry(archive, "classes.dex", &entry) == 0 &&
              entry.uncompressed_length <= 16 * 1024 * 1024;
    if (ok) {
        dex.resize(entry.uncompressed_length);
        ok = ExtractToMemory(archive, &entry, reinterpret_cast<uint8_t*>(dex.data()), dex.size()) ==
             0;
    }
    CloseArchive(archive);
    if (!ok) return {};

    // Xiaomi embeds the license in a NUL-terminated DEX string.
    auto start = dex.find(kLicenseHeader);
    if (start == std::string::npos) return {};
    auto end = dex.find('\0', start);
    if (end == std::string::npos) return {};
    return dex.substr(start, end - start);
}

st_image_t toImage(const Frame& frame) {
    return {frame.nv21, kPixelFormatNv21, frame.width, frame.height, frame.width};
}

AcquiredInfo toAcquiredInfo(int status) {
    switch (status) {
        case ST_AUTH_OK:
        case ST_AUTH_ENROLL_KEEP:
        case ST_AUTH_ENROLL_OK:
        case ST_AUTH_UNLOCK_OK:
        case ST_AUTH_UNLOCK_FAILED:
            return AcquiredInfo::GOOD;
        case ST_AUTH_NO_FACE:
        case ST_AUTH_QUALITY_FACE_MISS:
            return AcquiredInfo::NOT_DETECTED;
        case ST_AUTH_EYE_CLOSE:
            return AcquiredInfo::POOR_GAZE;
        case ST_AUTH_OVER_EXPOSE:
        case ST_AUTH_QUALITY_BRIGHT_HIGH:
            return AcquiredInfo::TOO_BRIGHT;
        case ST_AUTH_QUALITY_BRIGHT_LOW:
            return AcquiredInfo::TOO_DARK;
        case ST_AUTH_EYE_BLOCKED:
        case ST_AUTH_MOUTH_BLOCKED:
        case ST_AUTH_NOSE_BLOCKED:
        case ST_AUTH_QUALITY_MOUTH:
        case ST_AUTH_QUALITY_OCCLUSION:
            return AcquiredInfo::FACE_OBSCURED;
        case ST_AUTH_FACE_UP:
        case ST_AUTH_FACE_DOWN:
            return AcquiredInfo::TILT_TOO_EXTREME;
        case ST_AUTH_FACE_LEFT:
        case ST_AUTH_FACE_RIGHT:
            return AcquiredInfo::PAN_TOO_EXTREME;
        case ST_AUTH_QUALITY_SHARP:
            return AcquiredInfo::TOO_MUCH_MOTION;
        case ST_AUTH_QUALITY_DISTANCE:
        case ST_AUTH_QUALITY_FACE_SMALL:
            return AcquiredInfo::TOO_FAR;
        case ST_AUTH_QUALITY_FACE_BIG:
            return AcquiredInfo::TOO_CLOSE;
        default:
            return AcquiredInfo::INSUFFICIENT;
    }
}

}  // namespace

AuthEngine::~AuthEngine() {
    deinit();
    if (mLib) dlclose(mLib);
}

bool AuthEngine::loadSymbols() {
    void* lib = dlopen(kLibrary, RTLD_NOW);
    // Older releases ship the engine separately from the APK.
    if (!lib) {
        LOG(INFO) << "Trying the standalone engine: " << dlerror();
        lib = dlopen("libstfaceunlockocl.so", RTLD_NOW);
    }
    if (!lib) {
        LOG(ERROR) << "Failed to load st_auth: " << dlerror();
        return false;
    }

    bool ok = true;
    auto load = [&](auto& fn, const char* name) {
        fn = reinterpret_cast<std::remove_reference_t<decltype(fn)>>(dlsym(lib, name));
        if (!fn) {
            LOG(ERROR) << "Missing symbol " << name;
            ok = false;
        }
    };
    load(initLicense, "st_face_init_license");
    load(authInit, "st_auth_init");
    load(authDeinit, "st_auth_deinit");
    load(authReset, "st_auth_reset");
    load(setFaceOrientation, "st_auth_set_face_orientation");
    load(setImageNumber, "st_auth_set_faceid_image_number");
    load(authEnroll, "st_auth_enroll");
    load(authUnlock, "st_auth_unlock");
    load(deleteAllFaces, "st_auth_delete_all_face");
    if (!ok) {
        dlclose(lib);
        return false;
    }
    mLib = lib;
    return true;
}

bool AuthEngine::init(const std::string& directory) {
    if (mDirectory == directory) return true;

    // st_auth keeps a single process-wide template database.
    deinit();
    if (!mLib && !loadSymbols()) return false;
    auto license = readLicense(kResources);
    if (license.empty()) {
        LOG(ERROR) << "Missing st_auth license";
        return false;
    }
    int ret = initLicense(license.c_str());
    if (ret != 0) {
        LOG(ERROR) << "st_auth rejected the license: " << ret;
        return false;
    }
    ret = authInit(directory.c_str(), 0);
    if (ret != 0) {
        LOG(ERROR) << "Failed to initialize st_auth: " << ret;
        return false;
    }
    mDirectory = directory;
    return true;
}

void AuthEngine::deinit() {
    if (mDirectory.empty()) return;
    authDeinit();
    mDirectory.clear();
}

std::optional<Error> AuthEngine::beginEnroll(int orientation) {
    mAccepted = 0;
    if (!removeTemplate()) return Error::UNABLE_TO_REMOVE;

    int ret;
    if ((ret = setImageNumber(kEnrollFrames)) != 0 ||
        (ret = setFaceOrientation(orientation)) != 0) {
        LOG(ERROR) << "Failed to configure enrollment: " << ret;
        return Error::UNABLE_TO_PROCESS;
    }
    return std::nullopt;
}

AuthEngine::Result AuthEngine::enroll(const Frame& frame) {
    st_image_t image = toImage(frame);
    int faceId = -1;
    int status = authEnroll(&image, 0, &faceId);

    Result result{.info = toAcquiredInfo(status)};
    switch (status) {
        case ST_AUTH_OK:
        case ST_AUTH_ENROLL_OK:
            if (faceId < 0) {
                result.error = Error::UNABLE_TO_PROCESS;
                break;
            }
            result.faceId = faceId;
            result.remaining = 0;
            result.done = true;
            break;
        case ST_AUTH_ENROLL_KEEP:
            result.remaining = std::max(kEnrollFrames - ++mAccepted, 1);
            break;
        case ST_AUTH_ENROLL_DIFFERENT:
        case ST_AUTH_ENROLL_NOT_SAME_PERSON:
        case ST_AUTH_ENROLL_FRAME_RESET:
            authReset();
            mAccepted = 0;
            result.remaining = kEnrollFrames;
            result.info = AcquiredInfo::TOO_DIFFERENT;
            break;
        case ST_E_TEMPLATE_UPPER_LIMIT:
            result.error = Error::NO_SPACE;
            break;
        default:
            if (status < 0) result.error = Error::UNABLE_TO_PROCESS;
            break;
    }
    return result;
}

std::optional<Error> AuthEngine::beginAuthenticate(int orientation) {
    if (authReset() != 0 || setFaceOrientation(orientation) != 0) {
        return Error::UNABLE_TO_PROCESS;
    }
    return std::nullopt;
}

AuthEngine::Result AuthEngine::authenticate(const Frame& frame, int faceId) {
    st_image_t image = toImage(frame);
    // Zero keeps the SDK's liveness, gaze and occlusion checks enabled.
    int status = authUnlock(&image, 0, &faceId, 1);

    Result result{.info = toAcquiredInfo(status)};
    switch (status) {
        case ST_AUTH_UNLOCK_OK:
            result.done = true;
            [[fallthrough]];
        case ST_AUTH_UNLOCK_FAILED:
        case ST_AUTH_HACKNESS_FAILED:
            result.compared = true;
            break;
        case ST_E_HANDLE:
            deinit();
            result.error = Error::UNABLE_TO_PROCESS;
            break;
        case ST_E_TEMPLATE_DAMAGED:
        case ST_AUTH_TEMPLATE_NOT_EXIST:
        case ST_AUTH_TEMPLATE_NO_FACE:
            LOG(ERROR) << "Template unusable: " << status;
            result.error = Error::REENROLL_REQUIRED;
            break;
        default:
            if (status < 0) result.error = Error::UNABLE_TO_PROCESS;
            break;
    }
    return result;
}

bool AuthEngine::removeTemplate() {
    if (authReset() != 0) return false;
    int ret = deleteAllFaces();
    if (ret != 0 && ret != ST_E_DELETE_USER_ID_NOT_EXIST && ret != ST_AUTH_TEMPLATE_NOT_EXIST &&
        ret != ST_AUTH_TEMPLATE_NO_FACE) {
        LOG(ERROR) << "Failed to delete faces: " << ret;
        return false;
    }
    return true;
}

}  // namespace aidl::android::hardware::biometrics::face
