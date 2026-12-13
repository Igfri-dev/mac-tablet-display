package com.mactablet.display;

import android.annotation.TargetApi;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceView;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

@TargetApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
final class DirectVideoSurface implements AutoCloseable {
    static final int MIN_API = Build.VERSION_CODES.VANILLA_ICE_CREAM;
    private static final String TAG = "MacDisplayVideo";
    private static final int MAX_SUBMITTED = 2;
    private static final long FIRST_IMAGE_TIMEOUT_MS = 4_000;

    private final ImageReader reader;
    private final SurfaceControl layer;
    private final SurfaceControl.Transaction transaction;
    private final HandlerThread thread = new HandlerThread("Mac video presentation");
    private final Handler handler;
    private final Runnable onFailure;
    private final Runnable firstImageTimeout;
    private final Set<Image> submitted = new HashSet<>();

    private int width;
    private int height;
    private Rect crop;
    private int dataSpace;
    private boolean closing;
    private boolean failed;

    DirectVideoSurface(SurfaceView view, int videoWidth, int videoHeight, Runnable onFailure) {
        this.onFailure = onFailure;
        firstImageTimeout = () -> fail(new IllegalStateException("No decoded image reached SurfaceControl"));
        width = view.getWidth();
        height = view.getHeight();
        SurfaceControl parent = view.getSurfaceControl();
        if (parent == null || !parent.isValid()) {
            throw new IllegalStateException("The viewer has no compositor layer");
        }
        reader = ImageReader.newInstance(videoWidth, videoHeight, ImageFormat.PRIVATE, MAX_SUBMITTED + 2,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_COMPOSER_OVERLAY);
        SurfaceControl createdLayer = null;
        SurfaceControl.Transaction setup = null;
        try {
            createdLayer = new SurfaceControl.Builder().setName("Mac Tablet Direct Video")
                    .setParent(parent).setBufferSize(videoWidth, videoHeight).build();
            setup = new SurfaceControl.Transaction();
            setup.setLayer(createdLayer, 1).setVisibility(createdLayer, true).setFrameRate(createdLayer, 120,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS).apply();
        } catch (RuntimeException error) {
            if (setup != null) setup.close();
            if (createdLayer != null) createdLayer.release();
            reader.close();
            throw error;
        }
        layer = createdLayer;
        transaction = setup;
        thread.start();
        handler = new Handler(thread.getLooper());
        reader.setOnImageAvailableListener(source -> submitLatest(), handler);
        handler.postDelayed(firstImageTimeout, FIRST_IMAGE_TIMEOUT_MS);
    }

    Surface surface() {
        return reader.getSurface();
    }

    void resize(int width, int height) {
        handler.post(() -> {
            if (closing || failed || width <= 0 || height <= 0
                    || (width == this.width && height == this.height)) {
                return;
            }
            this.width = width;
            this.height = height;
            if (crop == null) {
                submitLatest();
                return;
            }
            try {
                setGeometry(crop);
                transaction.apply();
            } catch (RuntimeException error) {
                fail(error);
            }
        });
    }

    private void setGeometry(Rect rect) {
        float scaleX = width / (float) rect.width();
        float scaleY = height / (float) rect.height();
        transaction.setCrop(layer, rect).setScale(layer, scaleX, scaleY)
                .setPosition(layer, -rect.left * scaleX, -rect.top * scaleY);
    }

    private void submitLatest() {
        if (closing || failed || width <= 0 || height <= 0 || submitted.size() >= MAX_SUBMITTED) {
            return;
        }
        Image image;
        try {
            image = reader.acquireLatestImage();
        } catch (RuntimeException error) {
            fail(error);
            return;
        }
        if (image == null) {
            return;
        }
        try (HardwareBuffer buffer = image.getHardwareBuffer(); SyncFence acquire = image.getFence()) {
            Rect frameCrop = image.getCropRect();
            if (buffer == null || frameCrop.isEmpty()) {
                throw new IllegalStateException("Invalid decoded hardware buffer");
            }
            if (!frameCrop.equals(crop)) {
                setGeometry(frameCrop);
                crop = frameCrop;
            }
            int frameDataSpace = image.getDataSpace();
            if (frameDataSpace != dataSpace) {
                transaction.setDataSpace(layer, frameDataSpace);
                dataSpace = frameDataSpace;
            }

            // Keep the ImageReader slot leased until the compositor returns its release fence.
            submitted.add(image);
            transaction.setDesiredPresentTimeNanos(image.getTimestamp()).setBuffer(layer, buffer, acquire,
                    release -> {
                        if (!handler.post(() -> retire(image, release))) {
                            release.close();
                        }
                    }).apply();
            handler.removeCallbacks(firstImageTimeout);
        } catch (IOException | RuntimeException error) {
            submitted.remove(image);
            image.close();
            fail(error);
        }
    }

    private void retire(Image image, SyncFence release) {
        try (release) {
            if (!submitted.remove(image)) {
                return;
            }
            try {
                if (release.isValid()) image.setFence(release);
            } catch (IOException | IllegalStateException error) {
                Log.w(TAG, "Unable to pass the release fence back to ImageReader", error);
                release.awaitForever();
            } finally {
                image.close();
            }
        }
        if (closing) {
            finishWhenEmpty();
        } else {
            submitLatest();
        }
    }

    private void fail(Exception error) {
        if (!closing && !failed) {
            failed = true;
            handler.removeCallbacks(firstImageTimeout);
            Log.w(TAG, "Direct presentation failed", error);
            onFailure.run();
        }
    }

    private void finishWhenEmpty() {
        if (submitted.isEmpty()) {
            reader.close();
            thread.quitSafely();
        }
    }

    @Override public void close() {
        handler.post(() -> {
            if (closing) {
                return;
            }
            closing = true;
            handler.removeCallbacks(firstImageTimeout);
            reader.setOnImageAvailableListener(null, null);
            try {
                transaction.setBuffer(layer, null).reparent(layer, null).apply();
            } catch (RuntimeException error) {
                // Destroying the parent SurfaceView also releases the child buffers.
                Log.w(TAG, "Unable to detach the direct presentation layer", error);
            } finally {
                transaction.close();
                layer.release();
            }
            finishWhenEmpty();
        });
    }
}
