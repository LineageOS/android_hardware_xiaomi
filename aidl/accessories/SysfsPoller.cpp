/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include "SysfsPoller.h"

#define LOG_TAG "SysfsPoller"

#include <android-base/logging.h>
#include <android-base/unique_fd.h>
#include <fcntl.h>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <unistd.h>

using android::base::unique_fd;

namespace aidl {
namespace vendor {
namespace lineage {
namespace accessories {

SysfsPoller::SysfsPoller(const std::string& path, std::function<void()> callback)
    : mPath(path),
      mCallback(callback),
      mStopFd(::eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK)),
      mRunning(false) {}

SysfsPoller::~SysfsPoller() {
    stop();

    ::close(mStopFd);
}

void SysfsPoller::start() {
    std::lock_guard lock(mMutex);

    if (mRunning) {
        return;
    }

    // Clear the current thread regardless of its state
    if (mThread.joinable()) {
        mThread.join();
    }

    mRunning = true;

    mThread = std::thread([this]() {
        unique_fd fd(::open(mPath.c_str(), O_RDONLY | O_CLOEXEC));
        if (fd < 0) {
            LOG(ERROR) << "Failed to open " << mPath << ": " << strerror(errno);
            mRunning = false;
            return;
        }

        unique_fd epoll(::epoll_create1(EPOLL_CLOEXEC));
        if (epoll < 0) {
            LOG(ERROR) << "Failed to create epoll fd: " << strerror(errno);
            mRunning = false;
            return;
        }

        struct epoll_event event = {
                .events = EPOLLIN | EPOLLET | EPOLLPRI | EPOLLERR,
                .data = {.fd = fd.get()},
        };
        if (::epoll_ctl(epoll, EPOLL_CTL_ADD, fd, &event) < 0) {
            LOG(ERROR) << "Failed to add fd to epoll: " << strerror(errno);
            mRunning = false;
            return;
        }

        struct epoll_event stopEvent = {
                .events = EPOLLIN,
                .data = {.fd = mStopFd},
        };
        if (::epoll_ctl(epoll, EPOLL_CTL_ADD, mStopFd, &stopEvent) < 0) {
            LOG(ERROR) << "Failed to add stop fd to epoll: " << strerror(errno);
            mRunning = false;
            return;
        }

        struct epoll_event events[2];

        while (mRunning) {
            int rc = ::epoll_wait(epoll, events, 2, -1);
            if (rc < 0) {
                if (errno == EINTR) {
                    continue;
                }
                LOG(ERROR) << "epoll_wait failed on " << mPath << ": " << strerror(errno);
                break;
            }

            for (int i = 0; i < rc; i++) {
                // The client may not want updates anymore
                if (events[i].data.fd == fd && mRunning) {
                    mCallback();
                }
            }
        }
    });
}

void SysfsPoller::stop() {
    std::lock_guard lock(mMutex);

    mRunning = false;

    uint64_t value = 1;
    if (::write(mStopFd, &value, sizeof(value)) < 0) {
        LOG(ERROR) << "Failed to wake up the poller thread: " << strerror(errno);
    }

    if (mThread.joinable()) {
        mThread.join();
    }

    // Drain the event, so that the poller can be restarted
    (void)::read(mStopFd, &value, sizeof(value));
}

}  // namespace accessories
}  // namespace lineage
}  // namespace vendor
}  // namespace aidl
