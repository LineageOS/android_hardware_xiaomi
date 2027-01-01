/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.camera.extensions.xiaomi;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.util.Pair;

import androidx.camera.extensions.impl.advanced.Camera2OutputConfigImpl;
import androidx.camera.extensions.impl.advanced.Camera2OutputConfigImplBuilder;
import androidx.camera.extensions.impl.advanced.Camera2SessionConfigImpl;
import androidx.camera.extensions.impl.advanced.Camera2SessionConfigImplBuilder;
import androidx.camera.extensions.impl.advanced.OutputSurfaceConfigurationImpl;
import androidx.camera.extensions.impl.advanced.OutputSurfaceImpl;
import androidx.camera.extensions.impl.advanced.RequestProcessorImpl;
import androidx.camera.extensions.impl.advanced.SessionProcessorImpl;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Passes the output surfaces to the camera HAL and requests its processing with vendor tags. */
class MiviSessionProcessor implements SessionProcessorImpl {
    // Same as ImageCaptureLatencyEstimate.UNDEFINED_PROCESSING_LATENCY of CameraX
    private static final long UNDEFINED_PROCESSING_LATENCY = -1;

    private final MiviInterface mInterface;
    private final List<CaptureResult.Key> mResultKeys;
    private final AtomicInteger mNextSequenceId = new AtomicInteger();
    private final Map<CaptureRequest.Key<?>, Object> mParameters = new HashMap<>();

    private Camera2OutputConfigImpl mPreviewConfig;
    private Camera2OutputConfigImpl mCaptureConfig;
    private volatile RequestProcessorImpl mRequestProcessor;
    private volatile Long mCaptureLatency;

    MiviSessionProcessor(MiviInterface miviInterface, List<CaptureResult.Key> resultKeys) {
        mInterface = miviInterface;
        mResultKeys = resultKeys;
    }

    @Override
    public Camera2SessionConfigImpl initSession(String cameraId,
            Map<String, CameraCharacteristics> characteristicsMap, Context context,
            OutputSurfaceConfigurationImpl surfaceConfigs,
            Map<CaptureRequest.Key<?>, Object> sessionParameters) {
        return initSession(cameraId, characteristicsMap, context, surfaceConfigs);
    }

    @Override
    public Camera2SessionConfigImpl initSession(String cameraId,
            Map<String, CameraCharacteristics> characteristicsMap, Context context,
            OutputSurfaceConfigurationImpl surfaceConfigs) {
        return initSession(cameraId, characteristicsMap, context,
                surfaceConfigs.getPreviewOutputSurface(),
                surfaceConfigs.getImageCaptureOutputSurface(),
                surfaceConfigs.getImageAnalysisOutputSurface());
    }

    @Override
    public Camera2SessionConfigImpl initSession(String cameraId,
            Map<String, CameraCharacteristics> characteristicsMap, Context context,
            OutputSurfaceImpl previewSurface, OutputSurfaceImpl captureSurface,
            OutputSurfaceImpl analysisSurface) {
        final Camera2SessionConfigImplBuilder builder = new Camera2SessionConfigImplBuilder()
                .setSessionTemplateId(CameraDevice.TEMPLATE_PREVIEW);
        mPreviewConfig = addOutput(builder, previewSurface);
        mCaptureConfig = addOutput(builder, captureSurface);
        mInterface.getSessionParameters().forEach((key, value) ->
                builder.addSessionParameter((CaptureRequest.Key<Object>) key, value));
        return builder.build();
    }

    private static Camera2OutputConfigImpl addOutput(Camera2SessionConfigImplBuilder builder,
            OutputSurfaceImpl surface) {
        if (surface == null || surface.getSurface() == null) {
            return null;
        }
        final Camera2OutputConfigImpl config =
                Camera2OutputConfigImplBuilder.newSurfaceConfig(surface.getSurface()).build();
        builder.addOutputConfig(config);
        return config;
    }

    @Override
    public void deInitSession() {}

    @Override
    public void setParameters(Map<CaptureRequest.Key<?>, Object> parameters) {
        synchronized (mParameters) {
            mParameters.putAll(parameters);
        }
    }

    @Override
    public void onCaptureSessionStart(RequestProcessorImpl requestProcessor) {
        mRequestProcessor = requestProcessor;
    }

    @Override
    public void onCaptureSessionEnd() {
        mRequestProcessor = null;
        mCaptureLatency = null;
    }

    @Override
    public int startTrigger(Map<CaptureRequest.Key<?>, Object> triggers,
            CaptureCallback callback) {
        final Map<CaptureRequest.Key<?>, Object> parameters = createParameters();
        parameters.putAll(triggers);
        return submit(mPreviewConfig, CameraDevice.TEMPLATE_PREVIEW, parameters, callback);
    }

    @Override
    public int startRepeating(CaptureCallback callback) {
        final int sequenceId = mNextSequenceId.getAndIncrement();
        final RequestProcessorImpl processor = mRequestProcessor;
        if (processor != null && mPreviewConfig != null) {
            processor.setRepeating(
                    new Request(mPreviewConfig, CameraDevice.TEMPLATE_PREVIEW, createParameters()),
                    new RequestCallback(sequenceId, callback));
        } else {
            callback.onCaptureFailed(sequenceId);
        }
        return sequenceId;
    }

    @Override
    public void stopRepeating() {
        final RequestProcessorImpl processor = mRequestProcessor;
        if (processor != null) {
            processor.stopRepeating();
        }
    }

    @Override
    public int startCapture(CaptureCallback callback) {
        final Map<CaptureRequest.Key<?>, Object> parameters = createParameters();
        parameters.put(CaptureRequest.CONTROL_ENABLE_ZSL, mInterface.isZslCaptureEnabled());
        return submit(
                mCaptureConfig, CameraDevice.TEMPLATE_STILL_CAPTURE, parameters, callback);
    }

    @Override
    public int startCaptureWithPostview(CaptureCallback callback) {
        return startCapture(callback);
    }

    @Override
    public void abortCapture(int captureSequenceId) {
        final RequestProcessorImpl processor = mRequestProcessor;
        if (processor != null) {
            processor.abortCaptures();
        }
    }

    @Override
    public Pair<Long, Long> getRealtimeCaptureLatency() {
        final Long captureLatency = mCaptureLatency;
        return captureLatency != null
                ? new Pair<>(captureLatency, UNDEFINED_PROCESSING_LATENCY) : null;
    }

    private Map<CaptureRequest.Key<?>, Object> createParameters() {
        final Map<CaptureRequest.Key<?>, Object> parameters;
        synchronized (mParameters) {
            parameters = new HashMap<>(mParameters);
        }
        parameters.putAll(mInterface.getRequestParameters());
        return parameters;
    }

    private int submit(Camera2OutputConfigImpl target, int templateId,
            Map<CaptureRequest.Key<?>, Object> parameters, CaptureCallback callback) {
        final int sequenceId = mNextSequenceId.getAndIncrement();
        final RequestProcessorImpl processor = mRequestProcessor;
        if (processor != null && target != null) {
            processor.submit(new Request(target, templateId, parameters),
                    new RequestCallback(sequenceId, callback));
        } else {
            callback.onCaptureFailed(sequenceId);
        }
        return sequenceId;
    }

    private static final class Request implements RequestProcessorImpl.Request {
        private final Camera2OutputConfigImpl mTarget;
        private final int mTemplateId;
        private final Map<CaptureRequest.Key<?>, Object> mParameters;

        Request(Camera2OutputConfigImpl target, int templateId,
                Map<CaptureRequest.Key<?>, Object> parameters) {
            mTarget = target;
            mTemplateId = templateId;
            mParameters = parameters;
        }

        @Override
        public List<Integer> getTargetOutputConfigIds() {
            return List.of(mTarget.getId());
        }

        @Override
        public Map<CaptureRequest.Key<?>, Object> getParameters() {
            return mParameters;
        }

        @Override
        public Integer getTemplateId() {
            return mTemplateId;
        }
    }

    private final class RequestCallback implements RequestProcessorImpl.Callback {
        private final int mSequenceId;
        private final CaptureCallback mCallback;

        RequestCallback(int sequenceId, CaptureCallback callback) {
            mSequenceId = sequenceId;
            mCallback = callback;
        }

        @Override
        public void onCaptureStarted(RequestProcessorImpl.Request request, long frameNumber,
                long timestamp) {
            mCallback.onCaptureStarted(mSequenceId, timestamp);
        }

        @Override
        public void onCaptureProgressed(RequestProcessorImpl.Request request,
                CaptureResult partialResult) {}

        @Override
        public void onCaptureCompleted(RequestProcessorImpl.Request request,
                TotalCaptureResult result) {
            final Long captureLatency = mInterface.getRealtimeCaptureLatency(result);
            if (captureLatency != null) {
                mCaptureLatency = captureLatency;
            }
            final Long timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP);
            if (timestamp != null) {
                final Map<CaptureResult.Key, Object> values = new HashMap<>();
                for (CaptureResult.Key<?> key : mResultKeys) {
                    final Object value = result.get(key);
                    if (value != null) {
                        values.put(key, value);
                    }
                }
                mCallback.onCaptureCompleted(timestamp, mSequenceId, values);
            }
            mCallback.onCaptureProcessStarted(mSequenceId);
        }

        @Override
        public void onCaptureFailed(RequestProcessorImpl.Request request,
                CaptureFailure failure) {
            mCallback.onCaptureFailed(mSequenceId, failure.getReason());
        }

        @Override
        public void onCaptureBufferLost(RequestProcessorImpl.Request request, long frameNumber,
                int outputStreamId) {
            mCallback.onCaptureFailed(mSequenceId, CaptureFailure.REASON_ERROR);
        }

        @Override
        public void onCaptureSequenceCompleted(int sequenceId, long frameNumber) {
            mCallback.onCaptureSequenceCompleted(mSequenceId);
        }

        @Override
        public void onCaptureSequenceAborted(int sequenceId) {
            mCallback.onCaptureSequenceAborted(mSequenceId);
        }
    }
}
