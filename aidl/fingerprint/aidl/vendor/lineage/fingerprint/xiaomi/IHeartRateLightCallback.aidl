/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package vendor.lineage.fingerprint.xiaomi;

oneway interface IHeartRateLightCallback {
    /** The light was turned off because a fingerprint operation started. */
    void onLightLost();
}
