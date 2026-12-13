package com.mactablet.display;

import android.annotation.SuppressLint;
import android.os.SystemClock;
import android.view.Surface;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayDeque;
import java.util.Arrays;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class Connection {
    interface Listener {
        void connected(Connection connection, int width, int height);
        void firstFrame(Connection connection);
        void audioFailed(Connection connection, String reason);
        void disconnected(Connection connection, String reason, boolean retry);
    }

    private static final int MAX_FRAME = 8 * 1024 * 1024;
    private static final int MAX_AUDIO = 8197;
    private static final int PCM_AUDIO = 2;
    private static final byte[] AUDIO_ENABLE = "{\"type\":\"audio_enable\"}\n".getBytes(StandardCharsets.UTF_8);
    private static final int MAX_EVENTS = 96;
    private static final int VIDEO_MAGIC = 0x4d544431;
    private static final byte[] VIDEO_ACK = "{\"type\":\"video_ack\"}\n".getBytes(StandardCharsets.UTF_8);

    private record Event(byte[] bytes, boolean move) {}

    private final String host;
    private final int port;
    private final byte[] pairing;
    private final Listener listener;
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private final Object surfaces = new Object();
    private Surface surface;
    private int credits;
    private boolean playing;
    private volatile String videoError;
    private volatile boolean surfaceLost;
    private volatile boolean directSurface;
    private volatile boolean closed;
    private volatile Socket socket;

    Connection(String host, int port, String code, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
        pairing = Base64.decode(code, Base64.URL_SAFE | Base64.NO_WRAP);
        if (pairing.length != 32) {
            throw new IllegalArgumentException("El código debe tener 43 caracteres.");
        }
    }

    void start() {
        new Thread(this::receive, "Mac display receiver").start();
    }

    void close() {
        closed = true;
        Socket current = socket;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ignored) {
            }
        }
        synchronized (events) {
            events.clear();
            credits = 0;
            events.notifyAll();
        }
        synchronized (surfaces) {
            surface = null;
            surfaces.notifyAll();
        }
    }

    void send(JSONObject json) {
        byte[] payload = (json.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        boolean move = json.optString("type").equals("pointer") && json.optString("action").equals("move");
        enqueue(new Event(payload, move));
    }

    private void enqueue(Event next) {
        synchronized (events) {
            if (closed) {
                return;
            }
            Event previous = events.peekLast();
            if (next.move() && previous != null && previous.move()) {
                events.removeLast();
            }
            if (events.size() >= MAX_EVENTS) {
                close();
                return;
            }
            events.addLast(next);
            events.notifyAll();
        }
    }

    private void receive() {
        String reason = "La conexión con el Mac se interrumpió.";
        boolean retry = true;
        boolean authenticated = false;
        try (Socket transport = new Socket()) {
            socket = transport;
            if (closed) {
                return;
            }
            transport.connect(new InetSocketAddress(host, port), 7000);
            transport.setTcpNoDelay(true);
            transport.setSoTimeout(9000);
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(null, new TrustManager[]{pinnedTrust()}, null);
            try (SSLSocket tls = (SSLSocket) context.getSocketFactory()
                    .createSocket(transport, host, port, true)) {
                tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                tls.startHandshake();
                BufferedOutputStream output = new BufferedOutputStream(tls.getOutputStream());
                DataInputStream input = new DataInputStream(new BufferedInputStream(tls.getInputStream()));
                output.write(pairing, 16, 16);
                output.flush();
                int status = input.readUnsignedByte();
                if (status != 0) {
                    retry = status == 2;
                    reason = retry ? "El Mac ya tiene una tablet conectada." : "Código rechazado por el Mac.";
                    return;
                }
                authenticated = true;
                if (input.readInt() != VIDEO_MAGIC) {
                    throw new ProtocolException("El servidor del Mac usa otra versión del protocolo.");
                }
                int width = input.readUnsignedShort();
                int height = input.readUnsignedShort();
                if (width < 2 || width > 2960 || height < 2 || height > 2960) {
                    throw new ProtocolException("Tamaño de imagen inválido.");
                }
                listener.connected(this, width, height);
                new Thread(() -> writeEvents(output), "Mac display input").start();
                Surface target = waitForSurface();
                enqueue(new Event(AUDIO_ENABLE, false));
                receiveMedia(input, width, height, target);
            }
        } catch (javax.net.ssl.SSLException error) {
            retry = authenticated;
            if (!authenticated) {
                reason = "No se pudo verificar el Mac. Revisa la dirección y el código.";
            }
        } catch (ProtocolException error) {
            retry = false;
            reason = error.getMessage();
        } catch (java.net.SocketTimeoutException error) {
            reason = "El Mac tardó en responder. Revisa la conexión y el puerto.";
        } catch (Exception error) {
            if (!closed) {
                reason = error.getMessage() == null ? reason : error.getMessage();
            }
        } finally {
            close();
            if (surfaceLost) {
                reason = "Se perdió temporalmente la superficie de vídeo.";
            } else if (videoError != null) {
                reason = videoError;
            }
            listener.disconnected(this, reason, retry);
        }
    }

    void surfaceLost() {
        surfaceLost = true;
        close();
    }

    void directVideoFailed() {
        videoFailed("La presentación directa falló. Se volverá a usar el modo estándar.");
    }

    boolean shouldRetryWithStandardVideo() {
        return directSurface && videoError != null;
    }

    void attachSurface(Surface ready, boolean direct) {
        synchronized (surfaces) {
            directSurface = direct;
            surface = ready;
            surfaces.notifyAll();
        }
    }

    private Surface waitForSurface() throws IOException, InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        synchronized (surfaces) {
            while (!closed && surface == null && SystemClock.elapsedRealtime() < deadline) {
                surfaces.wait(Math.max(1, deadline - SystemClock.elapsedRealtime()));
            }
            if (closed || surface == null || !surface.isValid()) {
                throw new IOException("La superficie de vídeo no está disponible.");
            }
            return surface;
        }
    }

    private void receiveMedia(DataInputStream input, int width, int height, Surface surface) throws IOException {
        VideoDecoder decoder = null;
        try (AudioPlayback audio = new AudioPlayback(reason -> listener.audioFailed(this, reason))) {
            while (!closed) {
                int size = input.readInt();
                if (size == 0) {
                    continue;
                }
                if (size < 2 || size > MAX_FRAME) {
                    throw new ProtocolException("Tamaño de vídeo inválido.");
                }
                int flags = input.readUnsignedByte();
                if (flags == PCM_AUDIO) {
                    receiveAudio(input, size, audio);
                    continue;
                }
                if (flags > 1) {
                    throw new ProtocolException("El cuadro tiene un formato desconocido.");
                }
                byte[] bytes = new byte[size - 1];
                input.readFully(bytes);
                boolean keyframe = flags == 1;
                if (decoder == null) {
                    if (!keyframe) {
                        throw new ProtocolException("El vídeo del Mac no empieza en un cuadro clave.");
                    }
                    decoder = new VideoDecoder(width, height, surface, bytes, this::frameDecoded,
                            this::decoderAcceptedInput, this::videoFailed);
                }
                decoder.submit(bytes, keyframe);
            }
        } finally {
            if (decoder != null) {
                decoder.close();
            }
        }
    }

    private void receiveAudio(DataInputStream input, int size, AudioPlayback audio) throws IOException {
        if (size < 9 || size > MAX_AUDIO || (size - 5) % 4 != 0) {
            throw new ProtocolException("Tamaño de audio inválido.");
        }
        int rate = input.readInt();
        if (rate < 8000 || rate > 192000) {
            throw new ProtocolException("Frecuencia de audio inválida.");
        }
        byte[] samples = new byte[size - 5];
        input.readFully(samples);
        audio.submit(rate, samples);
    }

    private void decoderAcceptedInput() {
        synchronized (events) {
            if (!closed) {
                credits++;
                events.notifyAll();
            }
        }
    }

    private void frameDecoded() {
        if (!closed && !playing) {
            playing = true;
            listener.firstFrame(this);
        }
    }

    private void videoFailed(String message) {
        videoError = message;
        close();
    }

    private void writeEvents(BufferedOutputStream output) {
        try {
            while (true) {
                byte[] message;
                synchronized (events) {
                    while (!closed && events.isEmpty() && credits == 0) {
                        events.wait();
                    }
                    if (closed) {
                        return;
                    }
                    Event event = events.pollFirst();
                    if (event != null) {
                        message = event.bytes();
                    } else {
                        credits--;
                        message = VIDEO_ACK;
                    }
                }
                output.write(message);
                output.flush();
            }
        } catch (IOException error) {
            close();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            close();
        }
    }

    // The pairing code pins this installation's private certificate before sending the token.
    @SuppressLint("CustomX509TrustManager")
    private X509TrustManager pinnedTrust() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("Se esperaba un certificado del Mac.");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) {
                    throw new CertificateException("Falta el certificado del Mac.");
                }
                chain[0].checkValidity();
                try {
                    byte[] digest = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(Arrays.copyOf(digest, 16), Arrays.copyOf(pairing, 16))) {
                        throw new CertificateException("Certificado de Mac desconocido.");
                    }
                } catch (java.security.NoSuchAlgorithmException error) {
                    throw new CertificateException(error);
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }
}
