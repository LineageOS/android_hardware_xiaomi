/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "Enrollment.h"

#include <android-base/file.h>
#include <android-base/logging.h>
#include <android-base/parseint.h>
#include <android-base/strings.h>
#include <unistd.h>

namespace aidl::android::hardware::biometrics::face {

using ::android::base::ParseInt;

std::optional<Enrollment> Enrollment::load(const std::string& directory) {
    std::string content;
    if (!::android::base::ReadFileToString(directory + "/enrollment", &content)) {
        if (errno == ENOENT) return Enrollment{};
        return std::nullopt;
    }

    Enrollment enrollment;
    auto fields = ::android::base::Split(content, " ");
    if (fields.size() != 4 || !ParseInt(fields[0], &enrollment.id, 1) ||
        !ParseInt(fields[1], &enrollment.faceId, 0) ||
        !ParseInt(fields[2], &enrollment.secureUserId) ||
        !ParseInt(fields[3], &enrollment.failures, 0)) {
        LOG(ERROR) << "Invalid face enrollment record";
        return Enrollment{};
    }
    return enrollment;
}

bool Enrollment::save(const std::string& directory) const {
    auto data = std::to_string(id) + " " + std::to_string(faceId) + " " +
                std::to_string(secureUserId) + " " + std::to_string(failures);
    TemporaryFile tmp(directory);
    return tmp.fd >= 0 && ::android::base::WriteStringToFd(data, tmp.fd) && fsync(tmp.fd) == 0 &&
           rename(tmp.path, (directory + "/enrollment").c_str()) == 0;
}

bool Enrollment::remove(const std::string& directory) {
    return unlink((directory + "/enrollment").c_str()) == 0 || errno == ENOENT;
}

}  // namespace aidl::android::hardware::biometrics::face
