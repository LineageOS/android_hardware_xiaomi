/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.camera.extensions.xiaomi;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.util.Pair;
import android.util.Range;
import android.util.Size;

import androidx.camera.extensions.impl.advanced.AdvancedExtenderImpl;
import androidx.camera.extensions.impl.advanced.SessionProcessorImpl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Extender for which the camera HAL does all the processing. */
public abstract class MiviExtender implements AdvancedExtenderImpl {
    private static final List<CameraCharacteristics.Key<?>> CHARACTERISTICS_KEYS = List.of(
            CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES,
            CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);

    private static final List<CaptureRequest.Key<?>> REQUEST_KEYS = List.of(
            CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
            CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
            CaptureRequest.CONTROL_AE_LOCK,
            CaptureRequest.CONTROL_AE_MODE,
            CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
            CaptureRequest.CONTROL_AE_REGIONS,
            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
            CaptureRequest.CONTROL_AF_MODE,
            CaptureRequest.CONTROL_AF_REGIONS,
            CaptureRequest.CONTROL_AF_TRIGGER,
            CaptureRequest.CONTROL_AWB_LOCK,
            CaptureRequest.CONTROL_AWB_MODE,
            CaptureRequest.CONTROL_AWB_REGIONS,
            CaptureRequest.CONTROL_ZOOM_RATIO,
            CaptureRequest.FLASH_MODE,
            CaptureRequest.JPEG_ORIENTATION,
            CaptureRequest.JPEG_QUALITY,
            CaptureRequest.SCALER_CROP_REGION);

    private static final List<CaptureResult.Key<?>> RESULT_KEYS = List.of(
            CaptureResult.CONTROL_AE_ANTIBANDING_MODE,
            CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION,
            CaptureResult.CONTROL_AE_LOCK,
            CaptureResult.CONTROL_AE_MODE,
            CaptureResult.CONTROL_AE_PRECAPTURE_TRIGGER,
            CaptureResult.CONTROL_AE_REGIONS,
            CaptureResult.CONTROL_AE_STATE,
            CaptureResult.CONTROL_AE_TARGET_FPS_RANGE,
            CaptureResult.CONTROL_AF_MODE,
            CaptureResult.CONTROL_AF_REGIONS,
            CaptureResult.CONTROL_AF_STATE,
            CaptureResult.CONTROL_AF_TRIGGER,
            CaptureResult.CONTROL_AWB_LOCK,
            CaptureResult.CONTROL_AWB_MODE,
            CaptureResult.CONTROL_AWB_REGIONS,
            CaptureResult.CONTROL_AWB_STATE,
            CaptureResult.CONTROL_ZOOM_RATIO,
            CaptureResult.EXTENSION_NIGHT_MODE_INDICATOR,
            CaptureResult.FLASH_MODE,
            CaptureResult.FLASH_STATE,
            CaptureResult.JPEG_ORIENTATION,
            CaptureResult.JPEG_QUALITY,
            CaptureResult.LENS_STATE,
            CaptureResult.SCALER_CROP_REGION,
            CaptureResult.SENSOR_EXPOSURE_TIME,
            CaptureResult.SENSOR_SENSITIVITY);

    private final MiviMode mMode;
    private CameraCharacteristics mCharacteristics;
    private MiviInterface mInterface;

    protected MiviExtender(MiviMode mode) {
        mMode = mode;
    }

    @Override
    public boolean isExtensionAvailable(String cameraId,
            Map<String, CameraCharacteristics> characteristicsMap) {
        final CameraCharacteristics characteristics = characteristicsMap.get(cameraId);
        return characteristics != null
                && MiviInterface.create(mMode, characteristics) != null;
    }

    @Override
    public void init(String cameraId, Map<String, CameraCharacteristics> characteristicsMap) {
        mCharacteristics = characteristicsMap.get(cameraId);
        mInterface = MiviInterface.create(mMode, mCharacteristics);
    }

    @Override
    public Range<Long> getEstimatedCaptureLatencyRange(String cameraId, Size captureOutputSize,
            int imageFormat) {
        return mInterface.getCaptureLatency(captureOutputSize, imageFormat);
    }

    @Override
    public Map<Integer, List<Size>> getSupportedPreviewOutputResolutions(String cameraId) {
        return getOutputSizes(ImageFormat.PRIVATE, ImageFormat.YUV_420_888);
    }

    @Override
    public Map<Integer, List<Size>> getSupportedCaptureOutputResolutions(String cameraId) {
        return getOutputSizes(ImageFormat.JPEG, ImageFormat.YUV_420_888);
    }

    @Override
    public Map<Integer, List<Size>> getSupportedPostviewResolutions(Size captureSize) {
        return Collections.emptyMap();
    }

    @Override
    public List<Size> getSupportedYuvAnalysisResolutions(String cameraId) {
        return null;
    }

    @Override
    public SessionProcessorImpl createSessionProcessor() {
        return new MiviSessionProcessor(mInterface, getAvailableCaptureResultKeys());
    }

    @Override
    public List<CaptureRequest.Key> getAvailableCaptureRequestKeys() {
        final List<CaptureRequest.Key> keys = new ArrayList<>(REQUEST_KEYS);
        keys.retainAll(mCharacteristics.getAvailableCaptureRequestKeys());
        return keys;
    }

    @Override
    public List<CaptureResult.Key> getAvailableCaptureResultKeys() {
        final List<CaptureResult.Key> keys = new ArrayList<>(RESULT_KEYS);
        keys.retainAll(mCharacteristics.getAvailableCaptureResultKeys());
        return keys;
    }

    @Override
    public boolean isCaptureProcessProgressAvailable() {
        return false;
    }

    @Override
    public boolean isPostviewAvailable() {
        return false;
    }

    @Override
    public List<Pair<CameraCharacteristics.Key, Object>> getAvailableCharacteristicsKeyValues() {
        final List<Pair<CameraCharacteristics.Key, Object>> values = new ArrayList<>();
        for (CameraCharacteristics.Key<?> key : CHARACTERISTICS_KEYS) {
            final Object value = mCharacteristics.get(key);
            if (value != null) {
                values.add(Pair.create(key, value));
            }
        }
        return values;
    }

    private Map<Integer, List<Size>> getOutputSizes(int... formats) {
        final Map<Integer, List<Size>> sizes = new HashMap<>();
        for (int format : formats) {
            final List<Size> formatSizes = mInterface.getOutputSizes(format);
            if (!formatSizes.isEmpty()) {
                sizes.put(format, formatSizes);
            }
        }
        return sizes;
    }
}
