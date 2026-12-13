package com.mactablet.display;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Process;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.Consumer;

final class AudioPlayback implements AutoCloseable {
    private record Chunk(int rate, byte[] pcm) {}

    private final ArrayBlockingQueue<Chunk> incoming = new ArrayBlockingQueue<>(4);
    private final Consumer<String> onError;
    private Thread worker;
    private volatile boolean closed;

    AudioPlayback(Consumer<String> onError) {
        this.onError = onError;
    }

    void submit(int rate, byte[] data) {
        if (closed) {
            return;
        }
        if (worker == null) {
            worker = new Thread(this::play, "Mac tablet audio");
            worker.start();
        }
        Chunk chunk = new Chunk(rate, data);
        while (!incoming.offer(chunk)) {
            incoming.poll(); // An underrun is preferable to a growing playback delay.
        }
    }

    private void play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        AudioTrack track = null;
        int rate = 0;
        try {
            while (!closed) {
                Chunk chunk = incoming.take();
                if (track == null || rate != chunk.rate()) {
                    if (track != null) {
                        track.release();
                        track = null;
                    }
                    rate = chunk.rate();
                    track = open(rate);
                }
                long deadline = System.nanoTime() + 30_000_000;
                int offset = 0;
                while (!closed && offset < chunk.pcm().length && System.nanoTime() < deadline) {
                    int written = track.write(chunk.pcm(), offset, chunk.pcm().length - offset,
                            AudioTrack.WRITE_NON_BLOCKING);
                    if (written < 0) {
                        throw new IllegalStateException("AudioTrack write failed: " + written);
                    }
                    if (written == 0) {
                        Thread.sleep(2);
                    } else {
                        offset += written;
                    }
                }
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException error) {
            closed = true;
            incoming.clear();
            onError.accept("La tablet no pudo reproducir el audio del Mac.");
        } finally {
            if (track != null) {
                track.release();
            }
        }
    }

    private AudioTrack open(int rate) {
        int channels = AudioFormat.CHANNEL_OUT_STEREO;
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        int minimum = AudioTrack.getMinBufferSize(rate, channels, encoding);
        if (minimum <= 0) {
            throw new IllegalStateException("Unsupported audio sample rate");
        }
        AudioFormat format = new AudioFormat.Builder().setSampleRate(rate)
                .setChannelMask(channels).setEncoding(encoding).build();
        AudioAttributes attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
        AudioTrack track = new AudioTrack.Builder().setAudioFormat(format).setAudioAttributes(attributes)
                .setBufferSizeInBytes(Math.max(minimum, rate * 4 / 50))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build();
        try {
            track.play();
            return track;
        } catch (RuntimeException error) {
            track.release();
            throw error;
        }
    }

    @Override public void close() {
        closed = true;
        incoming.clear();
        if (worker != null) {
            worker.interrupt();
        }
    }
}
