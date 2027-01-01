/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.camera.extensions.xiaomi;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.util.Range;
import android.util.Size;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** How to request a {@link MiviMode} from one generation of the camera HAL. */
abstract class MiviInterface {
    static final String ALGORITHM_BEAUTY = "com.xiaomi.algo.beautySkinSmoothRatio";
    static final String ALGORITHM_BOKEH = "com.xiaomi.algo.mibokehEnable";
    static final String ALGORITHM_DEPURPLE = "com.xiaomi.algo.depurpleEnable";
    static final String ALGORITHM_HDR = "com.xiaomi.algo.hdrMode";
    static final String ALGORITHM_MFNR = "com.xiaomi.algo.mfnrEnable";
    static final String ALGORITHM_NIGHT = "com.xiaomi.algo.nightModeEnable";

    private static final CaptureRequest.Key<Integer> OPERATION =
            new CaptureRequest.Key<>("com.xiaomi.sessionparams.operation", Integer.class);

    // Same value as in the stock library
    private static final int BEAUTY_RATIO = 40;
    private static final int NIGHT_CAPTURE_MODE_DEFAULT = 3;

    private static final CaptureResult.Key<byte[]> NIGHT_CAPTURE_MODE =
            new CaptureResult.Key<>("xiaomi.ai.misd.superNightCaptureMode", byte[].class);
    private static final CaptureResult.Key<byte[]> NIGHT_CAPTURE_TIMES =
            new CaptureResult.Key<>("xiaomi.ai.misd.SuperNightCaptureExpTime", byte[].class);

    private final int mOperation;
    private final String[] mAlgorithms;

    /** @param algorithms the vendor tags enabling the algorithms */
    MiviInterface(int operation, String... algorithms) {
        mOperation = operation;
        mAlgorithms = algorithms;
    }

    /** @return the interface to use, or null if the camera doesn't support the mode */
    static MiviInterface create(MiviMode mode, CameraCharacteristics characteristics) {
        if (MiviExtensionInterface.isPresent(characteristics)) {
            return MiviExtensionInterface.create(mode, characteristics);
        }
        return MiviClientInterface.create(mode, characteristics);
    }

    /** @return the value, or null if it isn't set or the HAL doesn't define the vendor tag */
    static <T> T get(CameraCharacteristics characteristics, CameraCharacteristics.Key<T> key) {
        try {
            return characteristics.get(key);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static IntBuffer getInts(CaptureResult result, CaptureResult.Key<byte[]> key) {
        try {
            final byte[] value = result.get(key);
            return value != null
                    ? ByteBuffer.wrap(value).order(ByteOrder.nativeOrder()).asIntBuffer()
                    : IntBuffer.allocate(0);
        } catch (IllegalArgumentException e) {
            return IntBuffer.allocate(0);
        }
    }

    /** @return the time in milliseconds to capture all frames of a photo, or null if unknown */
    Long getRealtimeCaptureLatency(CaptureResult previewResult) {
        if (!Arrays.asList(mAlgorithms).contains(ALGORITHM_NIGHT)) {
            return null;
        }
        final IntBuffer modes = getInts(previewResult, NIGHT_CAPTURE_MODE);
        int mode = modes.hasRemaining() ? modes.get() : 0;
        if (mode != 1 && mode != 2) {
            mode = NIGHT_CAPTURE_MODE_DEFAULT;
        }
        // Number of entries, followed by the mode and time of each
        final IntBuffer times = getInts(previewResult, NIGHT_CAPTURE_TIMES);
        for (int i = times.hasRemaining() ? times.get() : 0; i > 0 && times.remaining() >= 2; i--) {
            final int timeMode = times.get();
            final int time = times.get();
            if (timeMode == mode && time > 0) {
                return (long) time;
            }
        }
        return null;
    }

    Map<CaptureRequest.Key<?>, Object> getSessionParameters() {
        final Map<CaptureRequest.Key<?>, Object> parameters = new HashMap<>();
        parameters.put(OPERATION, mOperation);
        return parameters;
    }

    Map<CaptureRequest.Key<?>, Object> getRequestParameters() {
        // Session parameters missing from a request are treated as removed
        final Map<CaptureRequest.Key<?>, Object> parameters = getSessionParameters();
        for (String algorithm : mAlgorithms) {
            if (algorithm.equals(ALGORITHM_BEAUTY)) {
                parameters.put(new CaptureRequest.Key<>(algorithm, Integer.class), BEAUTY_RATIO);
            } else {
                parameters.put(new CaptureRequest.Key<>(algorithm, Byte.class), (byte) 1);
            }
        }
        return parameters;
    }

    abstract boolean isZslCaptureEnabled();

    /** @return whether the session needs an output as large as the sensor */
    abstract boolean needsFullSizeOutput();

    abstract List<Size> getOutputSizes(int format);

    /** @return the latency range in milliseconds, or null if unknown */
    abstract Range<Long> getCaptureLatency(Size size, int format);
}
