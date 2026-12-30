/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package vendor.lineage.fingerprint.xiaomi;

/** Light of an under-display fingerprint sensor, for measuring the heart rate with it. */
interface IHeartRateLight {
    /**
     * Turn on the light until turnOff() is called or the client dies.
     *
     * @param client any binder object of the client, to notice its death.
     * @return false if the light couldn't be turned on.
     */
    boolean turnOn(IBinder client);

    void turnOff();
}
