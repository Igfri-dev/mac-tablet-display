package com.mactablet.display;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;


public final class MainActivity extends Activity implements Connection.Listener {

    private static final int BACKGROUND = 0xff101923;
    private static final int MUTED = 0xffb7c7d6;
    private static final int ACCENT = 0xffb5e6dc;
    private static final String USB_HOST = "127.0.0.1";
    private static final String DEFAULT_PORT = "47774";

    private record Destination(String host, int port, String pairing, boolean smoothVideo) {}

    private static final int MAX_RETRIES = 5;
    private static final long BOOT_TIMEOUT_MS = 12_000;
    private static final String BOOT_STATUS = "FileVault desbloqueado. Esperando el escritorio del Mac…";
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable reconnect = this::startConnection;
    private final Runnable bootSignIn = this::enterBootSignIn;
    private Destination destination;
    private boolean foreground;
    private boolean directVideoFailed;
    private int retries;
    private long firstFrameAt;
    private long bootDeadline;
    private Connection session;
    private RemoteView remoteView;
    private FrameLayout viewer;
    private TextView waiting;
    private TextView status;
    private EditText address;
    private EditText port;
    private EditText code;
    private Button networkButton;
    private Button usbButton;
    private Button fileVaultButton;
    private Button cancelButton;
    private CheckBox smoothVideo;
    private SharedPreferences settings;
    private FileVaultDialog fileVaultDialog;
    private RemoteSignInDialog remoteSignIn;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        settings = getSharedPreferences("connection", MODE_PRIVATE);
        showForm("", settings.getString("host", ""), settings.getString("port", DEFAULT_PORT),
                settings.getString("pairing", ""));
    }

    private void showForm(String message, String host, String portNumber, String pairing) {
        viewer = null;
        remoteView = null;
        waiting = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        FrameLayout center = new FrameLayout(this);
        scroll.addView(center, new ScrollView.LayoutParams(-1, -1));
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(28), dp(28), dp(28), dp(30));
        FrameLayout.LayoutParams card = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        center.addView(form, card);
        center.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int width = Math.min(r - l, dp(560));
            if (width > 0 && card.width != width) {
                card.width = width;
                form.setLayoutParams(card);
            }
        });
        form.setFocusableInTouchMode(true);

        TextView title = label("Mac Tablet Display Audio", 29, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        form.addView(title);
        addSpacing(form, 7);
        form.addView(label("Conecta la tablet a tu Mac.", 17, MUTED));
        addSpacing(form, 24);

        address = edit(form, "Dirección del Mac", "IP o nombre del Mac", host,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        port = edit(form, "Puerto", DEFAULT_PORT, portNumber, InputType.TYPE_CLASS_NUMBER);
        code = edit(form, "Código de conexión", "Código que aparece en el Mac", pairing,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        addSpacing(form, 7);

        networkButton = button("Conectar por red", true);
        networkButton.setOnClickListener(v -> connect(false));
        form.addView(networkButton, new LinearLayout.LayoutParams(-1, dp(52)));
        usbButton = button("Conectar por USB", false);
        usbButton.setOnClickListener(v -> connect(true));
        form.addView(usbButton, new LinearLayout.LayoutParams(-1, dp(52)));
        fileVaultButton = button("Desbloquear FileVault", false);
        fileVaultButton.setOnClickListener(v -> showFileVault(false));
        form.addView(fileVaultButton, new LinearLayout.LayoutParams(-1, dp(52)));
        cancelButton = button("Cancelar", false);
        cancelButton.setOnClickListener(v -> disconnect("Conexión cancelada."));
        cancelButton.setVisibility(View.GONE);
        form.addView(cancelButton, new LinearLayout.LayoutParams(-1, dp(52)));
        smoothVideo = null;
        if (Build.VERSION.SDK_INT >= DirectVideoSurface.MIN_API) {
            smoothVideo = new CheckBox(this);
            smoothVideo.setText("Priorizar fluidez de vídeo");
            smoothVideo.setTextColor(Color.WHITE);
            smoothVideo.setButtonTintList(ColorStateList.valueOf(ACCENT));
            smoothVideo.setChecked(settings.getBoolean("smoothVideo", false));
            smoothVideo.setOnCheckedChangeListener((button, checked) ->
                    settings.edit().putBoolean("smoothVideo", checked).apply());
            form.addView(smoothVideo);
            form.addView(label("Puede aumentar los FPS con mucho movimiento y sumar unos milisegundos de latencia.", 14, MUTED));
        }
        addSpacing(form, 6);
        form.addView(label("Para USB, configura adb reverse en el Mac. Por red puedes usar Wi‑Fi o una VPN.", 14, MUTED));
        addSpacing(form, 6);
        form.addView(label("Para desconectar, usa Atrás de Android o Ctrl + Alt + Esc.", 14, MUTED));
        addSpacing(form, 12);
        status = label(message, 15, Color.WHITE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(status);
        setContentView(scroll);
        WindowInsetsController controller = scroll.getWindowInsetsController();
        if (controller != null) {
            controller.show(WindowInsets.Type.systemBars());
        }
        form.requestFocus();
    }

    private void connect(boolean usb) {
        connect(usb, 0);
    }

    private void showFileVault(boolean desktopOnly) {
        fileVaultDialog = new FileVaultDialog(this, settings, address.getText().toString().trim(),
                desktopOnly,
                (host, result) -> {
                    address.setText(host);
                    if (result == FileVaultSsh.Result.UNLOCKED) {
                        connect(false, SystemClock.elapsedRealtime() + BOOT_TIMEOUT_MS);
                    } else {
                        connect(false);
                    }
                }, this::openRemoteSignIn);
        fileVaultDialog.show();
    }

    private void enterBootSignIn() {
        if (!foreground || isFinishing()) return;
        disconnect("FileVault desbloqueado. El Mac está listo para iniciar sesión.");
        showFileVault(true);
    }

    private void openRemoteSignIn(FileVaultSsh.Target target, byte[] password) {
        int displayPort = Integer.parseInt(DEFAULT_PORT);
        try {
            int requested = Integer.parseInt(port.getText().toString().trim());
            if (requested > 0 && requested <= 65535) displayPort = requested;
        } catch (NumberFormatException ignored) {}
        remoteSignIn = new RemoteSignInDialog(this, target, displayPort, () -> {
            address.setText(target.host());
            connect(false);
        });
        remoteSignIn.show(password);
    }

    private void connect(boolean usb, long deadline) {
        if (session != null) {
            return;
        }
        String host = usb ? USB_HOST : address.getText().toString().trim();
        String portNumber = port.getText().toString().trim();
        String pairing = code.getText().toString().replaceAll("\\s+", "");
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        int localPort;
        try {
            localPort = Integer.parseInt(portNumber);
            if (localPort < 1 || localPort > 65535 || host.isEmpty()) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException error) {
            if (deadline != 0) {
                enterBootSignIn();
                return;
            }
            status.setText(R.string.invalid_address);
            return;
        }
        if (!pairing.matches("[A-Za-z0-9_-]{43}")) {
            if (deadline != 0) {
                enterBootSignIn();
                return;
            }
            status.setText(R.string.invalid_pairing);
            return;
        }
        destination = new Destination(host, localPort, pairing, smoothVideo != null && smoothVideo.isChecked());
        bootDeadline = deadline;
        directVideoFailed = false;
        retries = 0;
        startConnection();
    }

    private void startConnection() {
        if (!foreground || destination == null || session != null) {
            return;
        }
        if (bootDeadline != 0) {
            long remaining = bootDeadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) {
                enterBootSignIn();
                return;
            }
            mainHandler.removeCallbacks(bootSignIn);
            mainHandler.postDelayed(bootSignIn, remaining);
        }
        firstFrameAt = -1;
        Connection connection = new Connection(destination.host(), destination.port(), destination.pairing(), this);
        session = connection;
        if (bootDeadline == 0 || !BOOT_STATUS.contentEquals(status.getText())) {
            showConnecting(bootDeadline == 0 ? getString(R.string.connecting) : BOOT_STATUS);
        }
        connection.start();
    }

    private void showConnecting(String message) {
        View focused = getCurrentFocus();
        if (focused != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focused.getWindowToken(), 0);
        }
        networkButton.setEnabled(false);
        usbButton.setEnabled(false);
        fileVaultButton.setEnabled(bootDeadline != 0);
        if (bootDeadline != 0) {
            fileVaultButton.setText("Iniciar sesión en el Mac");
            fileVaultButton.setOnClickListener(v -> enterBootSignIn());
        }
        address.setEnabled(false);
        port.setEnabled(false);
        code.setEnabled(false);
        if (smoothVideo != null) {
            smoothVideo.setEnabled(false);
        }
        cancelButton.setVisibility(View.VISIBLE);
        status.setText(message);
    }

    private void showViewer(Connection connection, int width, int height) {
        settings.edit().putString("host", address.getText().toString().trim())
                .putString("port", port.getText().toString().trim())
                .putString("pairing", code.getText().toString().replaceAll("\\s+", "")).apply();
        viewer = new FrameLayout(this);
        viewer.setBackgroundColor(0xff070b11);
        remoteView = new RemoteView(this, connection, width, height,
                destination.smoothVideo() && !directVideoFailed, () -> retryWithStandardVideo(connection));
        viewer.addView(remoteView, new FrameLayout.LayoutParams(-1, -1));
        waiting = label("Esperando la primera imagen del Mac…", 18, Color.WHITE);
        FrameLayout.LayoutParams waitingLayout = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        viewer.addView(waiting, waitingLayout);
        setContentView(viewer);
        remoteView.requestFocus();
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars());
        }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void retryWithStandardVideo(Connection connection) {
        runOnUiThread(() -> {
            if (session == connection && !directVideoFailed) {
                directVideoFailed = true;
                connection.directVideoFailed();
            }
        });
    }

    private void disconnect(String message) {
        destination = null;
        bootDeadline = 0;
        mainHandler.removeCallbacks(reconnect);
        mainHandler.removeCallbacks(bootSignIn);
        showDisconnected(message);
    }

    private void showDisconnected(String message) {
        if (remoteView != null && remoteView.hasPointerCapture()) {
            remoteView.releasePointerCapture();
        }
        Connection connection = session;
        session = null;
        if (connection != null) {
            connection.close();
        }
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showForm(message, address.getText().toString(), port.getText().toString(), code.getText().toString());
    }

    @Override
    public void connected(Connection connection, int width, int height) {
        runOnUiThread(() -> {
            if (session == connection) {
                bootDeadline = 0;
                mainHandler.removeCallbacks(bootSignIn);
                showViewer(connection, width, height);
            }
        });
    }

    @Override
    public void firstFrame(Connection connection) {
        runOnUiThread(() -> {
            if (session == connection && waiting != null) {
                waiting.setVisibility(View.GONE);
                firstFrameAt = SystemClock.elapsedRealtime();
            }
        });
    }

    @Override
    public void audioFailed(Connection connection, String reason) {
        runOnUiThread(() -> {
            if (session == connection) {
                Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void disconnected(Connection connection, String reason, boolean retry) {
        runOnUiThread(() -> {
            if (session != connection || isFinishing()) {
                return;
            }
            if (connection.shouldRetryWithStandardVideo()) {
                directVideoFailed = true;
            }
            if (firstFrameAt >= 0 && SystemClock.elapsedRealtime() - firstFrameAt >= 10_000) {
                retries = 0;
            }
            if (retry && foreground && destination != null && bootDeadline != 0) {
                session = null;
                if (SystemClock.elapsedRealtime() >= bootDeadline) {
                    enterBootSignIn();
                } else {
                    mainHandler.postDelayed(reconnect, 3_000);
                }
            } else if (retry && foreground && destination != null && bootDeadline == 0 && retries < MAX_RETRIES) {
                retries++;
                String message = reason + " Reconectando (" + retries + "/" + MAX_RETRIES + ")…";
                showDisconnected(message);
                showConnecting(message);
                mainHandler.postDelayed(reconnect, 500L * retries);
            } else {
                disconnect(reason);
            }
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (destination != null && event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE
                && event.isCtrlPressed() && event.isAltPressed()) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                disconnect("Conexión cerrada.");
            }
            return true;
        }
        Connection connection = session;
        int key = KeyMap.macCode(event.getKeyCode());
        int action = event.getAction();
        if (remoteView != null && connection != null && key != -1
                && (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP)) {
            try {
                connection.send(new JSONObject().put("type", "key").put("key", key)
                        .put("action", action == KeyEvent.ACTION_DOWN ? "down" : "up")
                        .put("mods", KeyMap.modifiers(event)));
            } catch (JSONException error) {
                throw new IllegalStateException(error);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && session != null && remoteView != null) {
            remoteView.resetLocalState();
            try {
                session.send(new JSONObject().put("type", "reset"));
            } catch (JSONException error) {
                throw new IllegalStateException(error);
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (destination != null) {
            disconnect("Conexión cerrada.");
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        startConnection();
    }

    @Override
    protected void onStop() {
        foreground = false;
        if (fileVaultDialog != null) {
            fileVaultDialog.dismiss();
            fileVaultDialog = null;
        }
        if (remoteSignIn != null) {
            remoteSignIn.dismiss();
            remoteSignIn = null;
        }
        mainHandler.removeCallbacks(reconnect);
        mainHandler.removeCallbacks(bootSignIn);
        if (destination != null) {
            showDisconnected("Sesión en pausa.");
        }
        super.onStop();
    }

    private EditText edit(LinearLayout form, String caption, String hint, String value, int type) {
        TextView fieldLabel = label(caption, 14, ACCENT);
        form.addView(fieldLabel);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        fieldLabel.setLabelFor(field.getId());
        field.setSingleLine();
        field.setInputType(type);
        field.setHint(hint);
        field.setText(value);
        form.addView(field, new LinearLayout.LayoutParams(-1, dp(51)));
        addSpacing(form, 9);
        return field;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        return label;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(primary ? BACKGROUND : Color.WHITE);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? ACCENT : 0xff334558));
        return button;
    }

    private void addSpacing(LinearLayout form, int amount) {
        form.addView(new View(this), new LinearLayout.LayoutParams(1, dp(amount)));
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
