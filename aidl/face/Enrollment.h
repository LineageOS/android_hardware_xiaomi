/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <cstdint>
#include <optional>
#include <string>

namespace aidl::android::hardware::biometrics::face {

struct Enrollment {
    int32_t id = 0;
    int faceId = -1;
    int64_t secureUserId = 0;
    int failures = 0;

    static std::optional<Enrollment> load(const std::string& directory);
    bool save(const std::string& directory) const;
    static bool remove(const std::string& directory);
};

}  // namespace aidl::android::hardware::biometrics::face
