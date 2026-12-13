package com.mactablet.display;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;

final class FileVaultSsh implements AutoCloseable {
    record Target(String host, String user, String fingerprint) {}

    enum Result {
        UNLOCKED, ALREADY_BOOTED, WRONG_HOST, REJECTED, UNREACHABLE, INTERRUPTED
    }

    private static final int TIMEOUT_MS = 8_000;
    private static final String UNLOCKED_NOTICE = "System successfully unlocked.";

    private Socket transport;
    private boolean closed;

    Result unlock(Target target, byte[] password) {
        Fingerprint hostKey = new Fingerprint(target.fingerprint());
        UnlockPrompt prompt = new UnlockPrompt();
        Session connecting = null;
        try {
            connecting = new JSch().getSession(target.user(), target.host(), 22);
            connecting.setHostKeyRepository(hostKey);
            connecting.setConfig("StrictHostKeyChecking", "yes");
            connecting.setConfig("server_host_key", "ssh-ed25519");
            connecting.setConfig("PreferredAuthentications", "keyboard-interactive,password");
            connecting.setConfig("MaxAuthTries", "1");
            connecting.setUserInfo(prompt);
            connecting.setSocketFactory(new Transport());
            connecting.setPassword(password);
            Arrays.fill(password, (byte) 0);
            connecting.connect(TIMEOUT_MS);
            return prompt.unlocked ? Result.UNLOCKED : Result.ALREADY_BOOTED;
        } catch (JSchException error) {
            if (prompt.unlocked) {
                return Result.UNLOCKED;
            }
            if (hostKey.mismatch) {
                return Result.WRONG_HOST;
            }
            String detail = error.getMessage();
            if (detail != null && detail.startsWith("Auth fail")) {
                return Result.REJECTED;
            }
            return hostKey.verified ? Result.INTERRUPTED : Result.UNREACHABLE;
        } finally {
            Arrays.fill(password, (byte) 0);
            if (connecting != null) {
                connecting.disconnect();
            }
            close();
        }
    }

    @Override
    public void close() {
        Socket current;
        synchronized (this) {
            closed = true;
            current = transport;
            transport = null;
        }
        if (current != null) {
            try {
                current.close();
            } catch (IOException ignored) {}
        }
    }

    private final class Transport implements SocketFactory {
        @Override public Socket createSocket(String host, int port) throws IOException {
            Socket socket;
            synchronized (FileVaultSsh.this) {
                if (closed) {
                    throw new IOException("Connection cancelled");
                }
                socket = new Socket();
                transport = socket;
            }
            socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            socket.setSoTimeout(TIMEOUT_MS);
            return socket;
        }

        @Override public InputStream getInputStream(Socket socket) throws IOException {
            return socket.getInputStream();
        }

        @Override public OutputStream getOutputStream(Socket socket) throws IOException {
            return socket.getOutputStream();
        }
    }

    private static final class Fingerprint implements HostKeyRepository {
        private final byte[] expected;
        private boolean verified;
        private boolean mismatch;

        Fingerprint(String expected) {
            this.expected = Base64.getDecoder().decode(expected.substring("SHA256:".length()));
        }

        @Override public int check(String host, byte[] key) {
            try {
                verified = MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(key));
            } catch (NoSuchAlgorithmException error) {
                throw new AssertionError(error);
            }
            mismatch = !verified;
            return verified ? OK : CHANGED;
        }

        @Override public void add(HostKey key, UserInfo info) {}
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
        @Override public String getKnownHostsRepositoryID() { return "FileVault"; }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return getHostKey(); }
    }

    private static final class UnlockPrompt implements UserInfo, UIKeyboardInteractive {
        private boolean unlocked;

        @Override public void showMessage(String message) {
            for (String line : message.split("\\r?\\n")) {
                if (line.trim().equals(UNLOCKED_NOTICE)) {
                    unlocked = true;
                    return;
                }
            }
        }

        @Override public String[] promptKeyboardInteractive(String destination, String name,
                String instruction, String[] prompts, boolean[] echo) {
            showMessage(instruction);
            return prompts.length == 0 ? new String[0] : null;
        }

        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return null; }
        @Override public boolean promptPassword(String message) { return false; }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return false; }
    }
}
