package com.mactablet.display;

import android.graphics.Bitmap;
import android.util.Log;

import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.JSchException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.interfaces.DHPublicKey;
import javax.crypto.spec.DHParameterSpec;
import javax.crypto.spec.DHPublicKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class MacLoginScreen implements AutoCloseable {
    interface Listener {
        void frame(Bitmap image);
        void failed(String message);
    }

    private static final int RAW = 0;
    private static final int DESKTOP_SIZE = -223;
    private static final int APPLE_ACCOUNT = 30;
    private static final String TAG = "MacTabletLogin";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final FileVaultSsh ssh = new FileVaultSsh();
    private final Listener listener;
    private volatile boolean closed;
    private volatile DataOutputStream output;
    private DataInputStream input;
    private Bitmap canvas;
    private boolean firstFrame;

    MacLoginScreen(Listener listener) {
        this.listener = listener;
    }

    void open(FileVaultSsh.Target target, byte[] password) {
        new Thread(() -> receive(target, password), "Mac login screen").start();
    }

    private void receive(FileVaultSsh.Target target, byte[] password) {
        try {
            ChannelDirectTCPIP channel = ssh.openScreen(target, password);
            input = new DataInputStream(new BufferedInputStream(channel.getInputStream()));
            output = new DataOutputStream(new BufferedOutputStream(channel.getOutputStream()));
            try {
                channel.connect(5_000);
            } catch (JSchException error) {
                throw new IOException("El Mac no aceptó la conexión a Compartir pantalla. Revisa el servicio y sus usuarios permitidos.", error);
            }
            try {
                authenticate(target.user(), password);
                Log.i(TAG, "Screen Sharing authenticated over SSH");
            } finally {
                Arrays.fill(password, (byte) 0);
            }
            initializeScreen();
            requestFrame(false);
            while (!closed) {
                switch (input.readUnsignedByte()) {
                    case 0 -> updateScreen();
                    case 2 -> { /* Bell */ }
                    case 3 -> {
                        skipBytes(3);
                        int size = input.readInt();
                        if (size < 0 || size > 1_048_576) throw new IOException("Mensaje de pantalla inválido.");
                        skipBytes(size);
                    }
                    default -> throw new IOException("El Mac envió un mensaje de pantalla incompatible.");
                }
            }
        } catch (IOException | GeneralSecurityException error) {
            if (!closed) {
                listener.failed(error.getMessage() == null ? "Se perdió la conexión con Compartir pantalla." : error.getMessage());
            }
        } finally {
            Arrays.fill(password, (byte) 0);
            ssh.close();
            if (canvas != null) canvas.recycle();
        }
    }

    private void authenticate(String user, byte[] password) throws IOException, GeneralSecurityException {
        String version = new String(readBytes(12), StandardCharsets.US_ASCII);
        if (!version.matches("RFB 003\\.(008|889)\n")) {
            throw new IOException("Compartir pantalla no ofrece un protocolo compatible.");
        }
        output.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        output.flush();
        byte[] securityTypes = readBytes(input.readUnsignedByte());
        boolean available = false;
        for (byte type : securityTypes) {
            available |= type == APPLE_ACCOUNT;
        }
        if (!available) {
            throw new IOException("Compartir pantalla no ofreció autenticación con la cuenta del Mac.");
        }
        output.writeByte(APPLE_ACCOUNT);
        output.flush();

        BigInteger generator = BigInteger.valueOf(input.readUnsignedShort());
        int keyBytes = input.readUnsignedShort();
        if (keyBytes < 128 || keyBytes > 512) throw new IOException("Clave de Compartir pantalla inválida.");
        BigInteger prime = new BigInteger(1, readBytes(keyBytes));
        BigInteger peer = new BigInteger(1, readBytes(keyBytes));
        if (prime.bitLength() < keyBytes * 8 - 1 || generator.compareTo(BigInteger.valueOf(2)) < 0
                || generator.compareTo(prime) >= 0) {
            throw new IOException("Parámetros de Compartir pantalla inválidos.");
        }
        byte[] account = user.getBytes(StandardCharsets.UTF_8);
        if (account.length >= 64 || password.length >= 64) {
            throw new IOException("Compartir pantalla admite hasta 63 bytes por credencial.");
        }
        byte[] credentials = new byte[128];
        byte[] shared = null;
        byte[] key = null;
        try {
            KeyPairGenerator keyGenerator = KeyPairGenerator.getInstance("DH");
            keyGenerator.initialize(new DHParameterSpec(prime, generator), RANDOM);
            KeyPair pair = keyGenerator.generateKeyPair();
            KeyAgreement agreement = KeyAgreement.getInstance("DH");
            agreement.init(pair.getPrivate());
            agreement.doPhase(KeyFactory.getInstance("DH").generatePublic(new DHPublicKeySpec(peer, prime, generator)), true);
            shared = pad(agreement.generateSecret(), keyBytes);
            // Apple's account handshake uses these primitives inside the authenticated SSH tunnel.
            key = MessageDigest.getInstance("MD5").digest(shared);
            RANDOM.nextBytes(credentials);
            System.arraycopy(account, 0, credentials, 0, account.length);
            credentials[account.length] = 0;
            System.arraycopy(password, 0, credentials, 64, password.length);
            credentials[64 + password.length] = 0;
            Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            output.write(cipher.doFinal(credentials));
            output.write(pad(((DHPublicKey) pair.getPublic()).getY().toByteArray(), keyBytes));
            output.flush();
            if (input.readInt() != 0) throw new IOException("Compartir pantalla rechazó la cuenta del Mac.");
        } finally {
            Arrays.fill(credentials, (byte) 0);
            if (shared != null) Arrays.fill(shared, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private static byte[] pad(byte[] value, int size) {
        byte[] padded = new byte[size];
        int take = Math.min(value.length, size);
        System.arraycopy(value, value.length - take, padded, size - take, take);
        return padded;
    }

    private byte[] readBytes(int size) throws IOException {
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return bytes;
    }

    private void skipBytes(int size) throws IOException {
        while (size > 0) {
            int skipped = input.skipBytes(size);
            if (skipped == 0) {
                input.readByte();
                skipped = 1;
            }
            size -= skipped;
        }
    }

    private void initializeScreen() throws IOException {
        output.writeByte(1);
        output.flush();
        resize(input.readUnsignedShort(), input.readUnsignedShort());
        skipBytes(16);
        int nameLength = input.readInt();
        if (nameLength < 0 || nameLength > 4096) throw new IOException("Nombre de pantalla inválido.");
        skipBytes(nameLength);
        output.write(new byte[] {0, 0, 0, 0, 32, 24, 0, 1, 0, (byte) 255, 0, (byte) 255,
                0, (byte) 255, 16, 8, 0, 0, 0, 0});
        output.writeByte(2);
        output.writeByte(0);
        output.writeShort(2);
        output.writeInt(RAW);
        output.writeInt(DESKTOP_SIZE);
        output.flush();
    }

    private void resize(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || (long) width * height > 8_847_360L) {
            throw new IOException("La resolución de Compartir pantalla excede la capacidad de este visor.");
        }
        if (canvas != null) canvas.recycle();
        canvas = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    }

    private void updateScreen() throws IOException {
        input.readUnsignedByte();
        int rectangles = input.readUnsignedShort();
        if (rectangles > 1024) throw new IOException("Actualización de pantalla inválida.");
        boolean resized = false;
        boolean changed = false;
        for (int i = 0; i < rectangles; i++) {
            int x = input.readUnsignedShort();
            int y = input.readUnsignedShort();
            int width = input.readUnsignedShort();
            int height = input.readUnsignedShort();
            int encoding = input.readInt();
            if (encoding == DESKTOP_SIZE) {
                resize(width, height);
                resized = true;
            } else if (encoding == RAW) {
                readRectangle(x, y, width, height);
                changed = true;
            } else {
                throw new IOException("Codificación de pantalla incompatible.");
            }
        }
        if (changed && !resized) {
            if (!firstFrame) {
                firstFrame = true;
                Log.i(TAG, "Received first Screen Sharing frame");
            }
            listener.frame(canvas.copy(Bitmap.Config.ARGB_8888, false));
        }
        requestFrame(!resized);
    }

    private void readRectangle(int x, int y, int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || x + width > canvas.getWidth() || y + height > canvas.getHeight()) {
            throw new IOException("Rectángulo de pantalla inválido.");
        }
        byte[] pixels = new byte[width * 4];
        int[] colors = new int[width];
        for (int row = 0; row < height; row++) {
            input.readFully(pixels);
            for (int column = 0; column < width; column++) {
                int index = column * 4;
                colors[column] = 0xff000000 | (pixels[index + 2] & 0xff) << 16
                        | (pixels[index + 1] & 0xff) << 8 | (pixels[index] & 0xff);
            }
            canvas.setPixels(colors, 0, width, x, y + row, width, 1);
        }
    }

    private synchronized void requestFrame(boolean incremental) throws IOException {
        output.writeByte(3);
        output.writeBoolean(incremental);
        output.writeInt(0);
        output.writeShort(canvas.getWidth());
        output.writeShort(canvas.getHeight());
        output.flush();
    }

    synchronized void click(int x, int y) throws IOException {
        for (int mask : new int[] {1, 0}) {
            output.writeByte(5);
            output.writeByte(mask);
            output.writeShort(x);
            output.writeShort(y);
        }
        output.flush();
    }

    synchronized void sendText(char[] text) throws IOException {
        for (int index = 0; index < text.length;) {
            int point = Character.codePointAt(text, index);
            sendKey(point <= 0xff ? point : 0x01000000 | point);
            index += Character.charCount(point);
        }
        sendKey(0xff0d);
        output.flush();
    }

    private void sendKey(int key) throws IOException {
        for (int down : new int[] {1, 0}) {
            output.writeByte(4);
            output.writeByte(down);
            output.writeShort(0);
            output.writeInt(key);
        }
    }

    @Override public void close() {
        closed = true;
        ssh.close();
    }
}
