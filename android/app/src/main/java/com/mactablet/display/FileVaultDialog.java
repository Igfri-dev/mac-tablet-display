package com.mactablet.display;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.BiConsumer;

final class FileVaultDialog {
    private final Activity activity;
    private final SharedPreferences settings;
    private final AlertDialog dialog;
    private final EditText host;
    private final EditText user;
    private final EditText fingerprint;
    private final EditText password;
    private final TextView status;
    private final BiConsumer<String, FileVaultSsh.Result> onUnlocked;
    private final BiConsumer<FileVaultSsh.Target, byte[]> onScreenLogin;
    private final boolean desktopOnly;
    private FileVaultSsh pending;

    FileVaultDialog(Activity activity, SharedPreferences settings, String displayHost, boolean desktopOnly,
            BiConsumer<String, FileVaultSsh.Result> onUnlocked,
            BiConsumer<FileVaultSsh.Target, byte[]> onScreenLogin) {
        this.activity = activity;
        this.settings = settings;
        this.onUnlocked = onUnlocked;
        this.onScreenLogin = onScreenLogin;
        this.desktopOnly = desktopOnly;
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        form.setPadding(padding, padding / 2, padding, padding / 2);
        scroll.addView(form);

        TextView instructions = new TextView(activity);
        instructions.setText("Conecta la tablet al Wi‑Fi del router. Usa la IP del Mac en esa red.");
        form.addView(instructions);
        host = field(form, "IP del Mac por Ethernet", settings.getString("fileVaultHost", displayHost),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        user = field(form, "Usuario del Mac", settings.getString("fileVaultUser", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fingerprint = field(form, "Huella SSH del Mac (SHA256:…)", settings.getString("fileVaultFingerprint", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        password = field(form, "Contraseña del usuario del Mac", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        status = new TextView(activity);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(status);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(desktopOnly ? "Iniciar sesión en el Mac" : "Desbloquear FileVault")
                .setView(scroll).setNegativeButton("Cancelar", null)
                .setPositiveButton(desktopOnly ? "Conectar pantalla" : "Desbloquear", null);
        if (!desktopOnly) builder.setNeutralButton("Pantalla de inicio", null);
        dialog = builder.create();
        dialog.setOnDismissListener(ignored -> {
            password.getText().clear();
            if (pending != null) {
                pending.close();
                pending = null;
            }
        });
    }

    void show() {
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> submit(desktopOnly));
        if (!desktopOnly) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(ignored -> submit(true));
        }
    }

    void dismiss() {
        dialog.dismiss();
    }

    private EditText field(LinearLayout form, String caption, String initial, int type) {
        TextView label = new TextView(activity);
        form.addView(label);
        EditText input = new EditText(activity);
        input.setId(View.generateViewId());
        label.setText(caption);
        label.setLabelFor(input.getId());
        input.setSingleLine(true);
        input.setInputType(type);
        input.setText(initial);
        form.addView(input);
        return input;
    }

    private void submit(boolean screenLogin) {
        if (pending != null) return;
        String address = host.getText().toString().trim();
        if (address.startsWith("[") && address.endsWith("]")) {
            address = address.substring(1, address.length() - 1);
        }
        String account = user.getText().toString().trim();
        String pin = fingerprint.getText().toString().trim();
        if (address.isEmpty() || account.isEmpty() || !pin.matches("SHA256:[A-Za-z0-9+/]{43}")
                || password.length() == 0) {
            status.setText("Completa la dirección, el usuario, la huella SSH y la contraseña.");
            return;
        }
        FileVaultSsh.Target target = new FileVaultSsh.Target(address, account, pin);
        Editable text = password.getText();
        char[] characters = new char[text.length()];
        text.getChars(0, characters.length, characters, 0);
        text.clear();
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(characters));
        byte[] secret = new byte[encoded.remaining()];
        encoded.get(secret);
        Arrays.fill(characters, '\0');
        Arrays.fill(encoded.array(), (byte) 0);
        if (screenLogin) {
            dialog.dismiss();
            onScreenLogin.accept(target, secret);
            return;
        }

        Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        submit.setEnabled(false);
        status.setText("Conectando con el inicio seguro del Mac…");
        FileVaultSsh request = new FileVaultSsh();
        pending = request;
        new Thread(() -> {
            FileVaultSsh.Result result = request.unlock(target, secret);
            activity.runOnUiThread(() -> {
                if (pending != request || !dialog.isShowing() || activity.isFinishing()) {
                    return;
                }
                pending = null;
                submit.setEnabled(true);
                switch (result) {
                    case UNLOCKED, ALREADY_BOOTED -> {
                        settings.edit().putString("fileVaultHost", target.host())
                                .putString("fileVaultUser", target.user())
                                .putString("fileVaultFingerprint", target.fingerprint()).apply();
                        dialog.dismiss();
                        onUnlocked.accept(target.host(), result);
                    }
                    case WRONG_HOST -> status.setText("La huella SSH no coincide. Verifícala en el Mac.");
                    case REJECTED -> status.setText("El Mac rechazó el usuario o la contraseña.");
                    case UNREACHABLE -> status.setText("La conexión SSH no se pudo establecer. Revisa la IP, la red y el Inicio de sesión remoto.");
                    case INTERRUPTED -> status.setText("La conexión se interrumpió antes de confirmar el desbloqueo.");
                }
            });
        }, "FileVault SSH").start();
    }
}
