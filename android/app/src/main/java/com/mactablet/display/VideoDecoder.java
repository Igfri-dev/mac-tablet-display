package com.mactablet.display;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

final class VideoDecoder implements AutoCloseable {
    private record Frame(byte[] bytes, boolean keyframe, boolean localCopy) {}
    private static final int MAX_QUEUED_FRAMES = 4;
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final String TAG = "MacDisplayVideo";
    private static final String QTI_DECODE_ORDER = "vendor.qti-ext-dec-picture-order.enable";
    private static final Set<String> REJECTED_DECODE_ORDER = ConcurrentHashMap.newKeySet();

    private final HandlerThread thread = new HandlerThread("Mac display video");
    private final Handler handler;
    private MediaCodec codec;
    private boolean decodeOrder;
    private final Runnable onFrame;
    private final Runnable onInput;
    private final Consumer<String> onError;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private final ArrayDeque<Integer> inputs = new ArrayDeque<>();
    private long sequence;
    private int receivedFrames;
    private boolean presented;
    private volatile boolean closed;

    VideoDecoder(int width, int height, Surface surface, byte[] firstFrame,
                 Runnable onFrame, Runnable onInput, Consumer<String> onError) throws IOException {
        this.onFrame = onFrame;
        this.onInput = onInput;
        this.onError = onError;
        MediaFormat format = MediaFormat.createVideoFormat(MIME, width, height);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 120);
        format.setFloat(MediaFormat.KEY_OPERATING_RATE, 120);
        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        setCodecData(format, firstFrame);
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> startDecoder(format, surface, width, height));
    }

    private void startDecoder(MediaFormat format, Surface surface, int width, int height) {
        if (closed) {
            return;
        }
        try {
            MediaCodec candidate = createCodec(width, height);
            if (supportsDecodeOrder(candidate)) {
                // The Mac encodes H.264 with frame reordering disabled. Qualcomm can
                // emit decoded pictures directly instead of waiting for display reordering.
                MediaFormat tuned = new MediaFormat(format);
                tuned.setInteger(QTI_DECODE_ORDER, 1);
                String name = candidate.getName();
                try {
                    configure(candidate, tuned, surface);
                    decodeOrder = true;
                    Log.i(TAG, "Decode order enabled for " + name);
                    return;
                } catch (RuntimeException error) {
                    if (closed) {
                        return;
                    }
                    if (!surface.isValid()) {
                        onError.accept("Se perdió la superficie de vídeo.");
                        return;
                    }
                    REJECTED_DECODE_ORDER.add(name);
                    Log.w(TAG, "Retrying the decoder with its default picture order", error);
                    candidate = createCodec(width, height);
                }
            }
            configure(candidate, format, surface);
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Unable to start the H.264 decoder", error);
            onError.accept("La tablet no pudo iniciar el decodificador H.264.");
        }
    }

    private static boolean supportsDecodeOrder(MediaCodec candidate) {
        String name = candidate.getName();
        if (!name.startsWith("c2.qti.") || REJECTED_DECODE_ORDER.contains(name)) {
            return false;
        }
        try {
            return candidate.getSupportedVendorParameters().contains(QTI_DECODE_ORDER);
        } catch (IllegalStateException error) {
            return false;
        }
    }

    private void configure(MediaCodec candidate, MediaFormat format, Surface surface) {
        try {
            candidate.setCallback(new MediaCodec.Callback() {
                @Override public void onInputBufferAvailable(MediaCodec source, int index) {
                    if (isCurrent(source)) {
                        inputs.addLast(index);
                        feed();
                    }
                }

                @Override public void onOutputBufferAvailable(MediaCodec source, int index, MediaCodec.BufferInfo info) {
                    if (isCurrent(source)) {
                        try {
                            source.releaseOutputBuffer(index, true);
                            if (!presented) {
                                presented = true;
                                onFrame.run();
                            }
                        } catch (IllegalStateException error) {
                            onError.accept("Se perdió la superficie de vídeo.");
                        }
                    }
                }

                @Override public void onOutputFormatChanged(MediaCodec source, MediaFormat format) {}

                @Override public void onError(MediaCodec source, MediaCodec.CodecException error) {
                    if (isCurrent(source)) {
                        if (decodeOrder) {
                            REJECTED_DECODE_ORDER.add(source.getName());
                        }
                        onError.accept("Falló el decodificador H.264.");
                    }
                }
            }, handler);
            candidate.configure(format, surface, null, 0);
            candidate.start();
            codec = candidate;
        } catch (RuntimeException error) {
            try {
                candidate.release();
            } catch (RuntimeException releaseError) {
                error.addSuppressed(releaseError);
            }
            throw error;
        }
    }

    private boolean isCurrent(MediaCodec source) {
        return !closed && source == codec;
    }

    private static MediaCodec createCodec(int width, int height) throws IOException {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() || !info.isHardwareAccelerated()) {
                continue;
            }
            for (String type : info.getSupportedTypes()) {
                if (MIME.equals(type) && info.getCapabilitiesForType(type).getVideoCapabilities().isSizeSupported(width, height)) {
                    return MediaCodec.createByCodecName(info.getName());
                }
            }
        }
        return MediaCodec.createDecoderByType(MIME);
    }

    private static void setCodecData(MediaFormat format, byte[] frame) throws IOException {
        // The Mac emits four-byte Annex B start codes and prefixes its keyframes with SPS and PPS.
        int start = annexBStart(frame, 0);
        while (start >= 0 && start + 4 < frame.length) {
            int next = annexBStart(frame, start + 4);
            int end = next < 0 ? frame.length : next;
            int nalType = frame[start + 4] & 31;
            if (nalType == 7 || nalType == 8) {
                format.setByteBuffer(nalType == 7 ? "csd-0" : "csd-1",
                        ByteBuffer.wrap(frame, start, end - start).slice());
            }
            if (format.containsKey("csd-0") && format.containsKey("csd-1")) {
                return;
            }
            start = next;
        }
        throw new IOException("Falta la configuración de vídeo H.264 del Mac.");
    }

    private static int annexBStart(byte[] packet, int offset) {
        for (int i = offset; i + 4 < packet.length; i++) {
            if (packet[i] == 0 && packet[i + 1] == 0 && packet[i + 2] == 0 && packet[i + 3] == 1) {
                return i;
            }
        }
        return -1;
    }

    void submit(byte[] bytes, boolean keyframe) {
        handler.post(() -> {
            if (!closed) {
                if (frames.size() == MAX_QUEUED_FRAMES) {
                    onError.accept("La tablet no pudo seguir el ritmo del vídeo.");
                    return;
                }
                boolean first = receivedFrames++ == 0;
                frames.addLast(new Frame(bytes, keyframe, false));
                feed();
                if (first) {
                    // Some decoders wait for another access unit before presenting a static desktop.
                    handler.postDelayed(() -> primeStaticFrame(bytes), 30);
                }
            }
        });
    }

    private void primeStaticFrame(byte[] keyframe) {
        if (!closed && receivedFrames == 1 && !presented) {
            frames.addLast(new Frame(keyframe, true, true));
            frames.addLast(new Frame(keyframe, true, true));
            feed();
        }
    }

    private void feed() {
        try {
            while (!inputs.isEmpty() && !frames.isEmpty()) {
                int index = inputs.removeFirst();
                Frame frame = frames.removeFirst();
                ByteBuffer buffer = codec.getInputBuffer(index);
                if (buffer == null || frame.bytes().length > buffer.remaining()) {
                    onError.accept("El cuadro supera el búfer de vídeo de la tablet.");
                    return;
                }
                buffer.put(frame.bytes());
                int flags = frame.keyframe() ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                long presentation = Math.max(sequence + 1, System.nanoTime() / 1000);
                sequence = presentation;
                codec.queueInputBuffer(index, 0, frame.bytes().length, presentation, flags);
                // Return credit when an input slot accepts the access unit. Some codecs
                // hold the last output during a static desktop until more input arrives.
                if (!frame.localCopy()) {
                    onInput.run();
                }
            }
        } catch (IllegalStateException error) {
            onError.accept("El decodificador H.264 dejó de responder.");
        }
    }

    @Override public void close() {
        closed = true;
        handler.post(() -> {
            frames.clear();
            inputs.clear();
            if (codec != null) {
                codec.release();
            }
        });
        thread.quitSafely();
    }
}
