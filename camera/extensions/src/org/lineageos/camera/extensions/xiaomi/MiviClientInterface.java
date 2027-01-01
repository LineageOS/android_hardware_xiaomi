/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.camera.extensions.xiaomi;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Range;
import android.util.Size;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Interface for clients listed in the HAL's configuration, used up to sm8450. */
class MiviClientInterface extends MiviInterface {
    private static final int OPERATION_NORMAL = 65290;
    private static final int OPERATION_NIGHT = 65292;

    private static final int ROLE_REAR = 0;
    private static final int ROLE_FRONT = 1;
    private static final int ROLE_TELE = 20;
    private static final int ROLE_ULTRA_WIDE = 21;

    // Has to be listed in mivi_app_whiteList of /vendor/etc/camera/xiaomi/miviinfo.json
    private static final byte[] CLIENT_NAME =
            "org.lineageos.camera.extensions\0".getBytes(StandardCharsets.US_ASCII);

    private static final CameraCharacteristics.Key<Byte> SDK_ENABLED =
            new CameraCharacteristics.Key<>(
                    "com.xiaomi.capabilities.algoSDKEnabled", Byte.class);
    private static final CameraCharacteristics.Key<Integer> CAMERA_ROLE =
            new CameraCharacteristics.Key<>("com.xiaomi.cameraid.role.cameraId", Integer.class);

    private static final CaptureRequest.Key<byte[]> CLIENT =
            new CaptureRequest.Key<>("com.xiaomi.sessionparams.clientName", byte[].class);

    private final int mOperation;
    private final StreamConfigurationMap mStreamConfigurations;

    private MiviClientInterface(CameraCharacteristics characteristics, int operation,
            String... algorithms) {
        super(operation, algorithms);
        mOperation = operation;
        mStreamConfigurations =
                characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    }

    static MiviInterface create(MiviMode mode, CameraCharacteristics characteristics) {
        final Byte enabled = get(characteristics, SDK_ENABLED);
        final Integer role = get(characteristics, CAMERA_ROLE);
        if (enabled == null || enabled != 1 || role == null) {
            return null;
        }
        // Has to match the functions in ModeList of miviinfo.json
        final boolean isFront = role == ROLE_FRONT;
        final boolean isRearOrFront = isFront || role == ROLE_REAR;
        if (!isRearOrFront && role != ROLE_TELE && role != ROLE_ULTRA_WIDE) {
            return null;
        }
        return switch (mode) {
            case AUTO -> isFront
                    ? new MiviClientInterface(characteristics, OPERATION_NORMAL,
                            ALGORITHM_HDR, ALGORITHM_MFNR)
                    : new MiviClientInterface(characteristics, OPERATION_NORMAL,
                            ALGORITHM_HDR, ALGORITHM_MFNR, ALGORITHM_DEPURPLE);
            case BEAUTY -> new MiviClientInterface(characteristics, OPERATION_NORMAL,
                    ALGORITHM_HDR, ALGORITHM_MFNR, ALGORITHM_BEAUTY);
            // The rear cameras need a separate logical camera
            case BOKEH -> isFront
                    ? new MiviClientInterface(characteristics, OPERATION_NORMAL,
                            ALGORITHM_HDR, ALGORITHM_MFNR, ALGORITHM_BOKEH)
                    : null;
            // Already part of AUTO, and the HAL only uses it if it detects a scene which needs it
            case HDR -> null;
            case NIGHT -> isRearOrFront
                    ? new MiviClientInterface(characteristics, OPERATION_NIGHT, ALGORITHM_NIGHT)
                    : null;
        };
    }

    @Override
    Map<CaptureRequest.Key<?>, Object> getSessionParameters() {
        final Map<CaptureRequest.Key<?>, Object> parameters = super.getSessionParameters();
        parameters.put(CLIENT, CLIENT_NAME);
        return parameters;
    }

    @Override
    boolean isZslCaptureEnabled() {
        // Multi-frame processing needs frames captured after the request
        return false;
    }

    @Override
    boolean needsFullSizeOutput() {
        // The HAL adds a RAW output itself for night mode on the main camera
        return mOperation != OPERATION_NIGHT;
    }

    @Override
    List<Size> getOutputSizes(int format) {
        final Size[] sizes = mStreamConfigurations.getOutputSizes(format);
        return sizes != null ? List.of(sizes) : List.of();
    }

    @Override
    Range<Long> getCaptureLatency(Size size, int format) {
        return null;
    }
}
