/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package vendor.lineage.fingerprint.xiaomi;

import vendor.lineage.fingerprint.xiaomi.IHeartRateLightCallback;

/**
 * Light of an under-display fingerprint sensor, for measuring the heart rate with it.
 *
 * Fingerprint operations have priority over it.
 */
interface IHeartRateLight {
    /** Whether a fingerprint operation is running, so the light can't be turned on. */
    boolean isBusy();

    /**
     * Turn on the light until turnOff() is called, a fingerprint operation starts or the client
     * dies.
     *
     * @return false if the light couldn't be turned on.
     */
    boolean turnOn(IHeartRateLightCallback callback);

    /** Does nothing if the light was already taken away. */
    void turnOff();
}
