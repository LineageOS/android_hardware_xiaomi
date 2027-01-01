/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.camera.extensions.xiaomi;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;
import android.util.Size;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Interface for camera extensions which describes the supported modes, used since sm8550. */
class MiviExtensionInterface extends MiviInterface {
    private static final int OPERATION_NIGHT = 65292;
    private static final int OPERATION_BOKEH = 65298;
    private static final int OPERATION_AUTO = 65303;
    private static final int OPERATION_HDR = 65304;
    private static final int OPERATION_BEAUTY = 65305;

    private static final int HAL_PIXEL_FORMAT_BLOB = 0x21;
    private static final int LATENCY_UNIT_MS = 100;

    private static final CameraCharacteristics.Key<int[]> AUTO_CONFIGURATIONS =
            createConfigurationsKey("auto");
    private static final CameraCharacteristics.Key<int[]> BEAUTY_CONFIGURATIONS =
            createConfigurationsKey("beauty");
    private static final CameraCharacteristics.Key<int[]> BOKEH_CONFIGURATIONS =
            createConfigurationsKey("bokeh");
    private static final CameraCharacteristics.Key<int[]> HDR_CONFIGURATIONS =
            createConfigurationsKey("hdr");
    private static final CameraCharacteristics.Key<int[]> NIGHT_CONFIGURATIONS =
            createConfigurationsKey("night");

    private static final CaptureRequest.Key<Byte> CAMERAX_CONNECTION =
            new CaptureRequest.Key<>("com.xiaomi.sessionparams.cameraxConnection", Byte.class);

    private record Configuration(int format, Size size, Range<Long> latency) {}

    private final List<Configuration> mConfigurations;

    private MiviExtensionInterface(List<Configuration> configurations, int operation,
            String... algorithms) {
        super(operation, algorithms);
        mConfigurations = configurations;
    }

    static boolean isPresent(CameraCharacteristics characteristics) {
        try {
            characteristics.get(HDR_CONFIGURATIONS);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static MiviInterface create(MiviMode mode, CameraCharacteristics characteristics) {
        final List<Configuration> configurations = parseConfigurations(
                get(characteristics, switch (mode) {
                    case AUTO -> AUTO_CONFIGURATIONS;
                    case BEAUTY -> BEAUTY_CONFIGURATIONS;
                    case BOKEH -> BOKEH_CONFIGURATIONS;
                    case HDR -> HDR_CONFIGURATIONS;
                    case NIGHT -> NIGHT_CONFIGURATIONS;
                }));
        if (configurations.isEmpty()) {
            return null;
        }
        return switch (mode) {
            case AUTO -> new MiviExtensionInterface(configurations, OPERATION_AUTO);
            case BEAUTY -> new MiviExtensionInterface(
                    configurations, OPERATION_BEAUTY, ALGORITHM_BEAUTY);
            case BOKEH -> new MiviExtensionInterface(
                    configurations, OPERATION_BOKEH, ALGORITHM_BOKEH);
            case HDR -> new MiviExtensionInterface(
                    configurations, OPERATION_HDR, ALGORITHM_HDR);
            case NIGHT -> new MiviExtensionInterface(
                    configurations, OPERATION_NIGHT, ALGORITHM_NIGHT);
        };
    }

    private static CameraCharacteristics.Key<int[]> createConfigurationsKey(String mode) {
        return new CameraCharacteristics.Key<>(
                "com.xiaomi.camera.extension." + mode + "_availableStreamConfigurations",
                int[].class);
    }

    /** @param values format, width, height, minimum and maximum latency of each configuration */
    private static List<Configuration> parseConfigurations(int[] values) {
        final List<Configuration> configurations = new ArrayList<>();
        for (int i = 0; values != null && i + 5 <= values.length; i += 5) {
            // Unused entries are zero
            if (values[i + 1] <= 0 || values[i + 2] <= 0) {
                continue;
            }
            final int format =
                    values[i] == HAL_PIXEL_FORMAT_BLOB ? ImageFormat.JPEG : values[i];
            final long minLatency = (long) values[i + 3] * LATENCY_UNIT_MS;
            final long maxLatency = (long) values[i + 4] * LATENCY_UNIT_MS;
            configurations.add(new Configuration(format, new Size(values[i + 1], values[i + 2]),
                    minLatency <= maxLatency ? new Range<>(minLatency, maxLatency) : null));
        }
        return configurations;
    }

    @Override
    Map<CaptureRequest.Key<?>, Object> getSessionParameters() {
        final Map<CaptureRequest.Key<?>, Object> parameters = super.getSessionParameters();
        parameters.put(CAMERAX_CONNECTION, (byte) 1);
        return parameters;
    }

    @Override
    boolean isZslCaptureEnabled() {
        return true;
    }

    @Override
    boolean needsFullSizeOutput() {
        return false;
    }

    @Override
    List<Size> getOutputSizes(int format) {
        return mConfigurations.stream()
                .filter(configuration -> configuration.format() == format)
                .map(Configuration::size)
                .toList();
    }

    @Override
    Range<Long> getCaptureLatency(Size size, int format) {
        for (Configuration configuration : mConfigurations) {
            if (configuration.format() == format && configuration.size().equals(size)) {
                return configuration.latency();
            }
        }
        return null;
    }
}
