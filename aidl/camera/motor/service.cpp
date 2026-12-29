/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.lineage.camera.motor-service.xiaomi"

#include "XiaomiMotor.h"

#include <aidl/vendor/lineage/camera/motor/CameraMotor.h>
#include <android-base/logging.h>
#include <android/binder_manager.h>
#include <android/binder_process.h>

using ::aidl::vendor::lineage::camera::motor::CameraMotor;
using ::aidl::vendor::lineage::camera::motor::XiaomiMotor;

namespace {

class XiaomiCameraMotor : public CameraMotor {
  public:
    XiaomiCameraMotor() {
        auto motor = std::make_shared<XiaomiMotor>();
        addMotor(motor);
        motor->init();
    }
};

}  // namespace

int main() {
    ABinderProcess_setThreadPoolMaxThreadCount(2);
    ABinderProcess_startThreadPool();

    std::shared_ptr<XiaomiCameraMotor> cameraMotor = ndk::SharedRefBase::make<XiaomiCameraMotor>();

    const std::string instance = std::string(XiaomiCameraMotor::descriptor) + "/default";
    binder_status_t status =
            AServiceManager_addService(cameraMotor->asBinder().get(), instance.c_str());
    CHECK_EQ(status, STATUS_OK) << "Failed to add service " << instance << ": " << status;

    ABinderProcess_joinThreadPool();
    return EXIT_FAILURE;  // should not reach
}
