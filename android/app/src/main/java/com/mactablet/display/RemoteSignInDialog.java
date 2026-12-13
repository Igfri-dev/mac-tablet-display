package com.mactablet.display;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;

final class RemoteSignInDialog implements MacLoginScreen.Listener {
    private final Activity activity;
    private final Dialog dialog;
    private final ImageView preview;
    private final TextView status;
    private final Button keyboard;
    private final MacLoginScreen screen = new MacLoginScreen(this);
    private final FileVaultSsh.Target target;
    private final int videoPort;
    private final Runnable openViewer;
    private volatile boolean active;
    private boolean checkingViewer;
    private int frameWidth;
    private int frameHeight;
    private AlertDialog typing;

    RemoteSignInDialog(Activity activity, FileVaultSsh.Target target, int videoPort, Runnable openViewer) {
        this.activity = activity;
        this.target = target;
        this.videoPort = videoPort;
        this.openViewer = openViewer;
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.BLACK);
        LinearLayout controls = new LinearLayout(activity);
        Button cancel = new Button(activity);
        cancel.setText("Volver");
        cancel.setOnClickListener(v -> dialog.dismiss());
        controls.addView(cancel);
        keyboard = new Button(activity);
        keyboard.setText("Teclado");
        keyboard.setEnabled(false);
        keyboard.setOnClickListener(v -> typeInMac());
        controls.addView(keyboard);
        content.addView(controls);
        status = new TextView(activity);
        status.setText("Abriendo la pantalla de inicio de sesión del Mac…");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        preview = new ImageView(activity);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("Pantalla de inicio de sesión del Mac");
        preview.setOnTouchListener(this::touchMac);
        content.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(content);
        dialog.setOnDismissListener(ignored -> {
            active = false;
            if (typing != null) typing.dismiss();
            preview.setImageDrawable(null);
            screen.close();
        });
    }

    void show(byte[] password) {
        active = true;
        dialog.show();
        screen.open(target, password);
    }

    void dismiss() {
        dialog.dismiss();
    }

    @Override public void frame(Bitmap image) {
        activity.runOnUiThread(() -> {
            if (!active) return;
            frameWidth = image.getWidth();
            frameHeight = image.getHeight();
            preview.setImageBitmap(image);
            keyboard.setEnabled(true);
            if (!checkingViewer) {
                status.setText("Selecciona tu cuenta en la pantalla del Mac y usa «Teclado» para escribir.");
                checkingViewer = true;
                new Thread(this::waitForViewer, "Mac desktop availability").start();
            }
        });
    }

    private void waitForViewer() {
        while (active) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(target.host(), videoPort), 800);
                activity.runOnUiThread(() -> {
                    if (!active) return;
                    dialog.dismiss();
                    openViewer.run();
                });
                return;
            } catch (IOException ignored) {
                try {
                    Thread.sleep(2_000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Override public void failed(String message) {
        activity.runOnUiThread(() -> {
            if (!active) return;
            status.setText(message);
            keyboard.setEnabled(false);
        });
    }

    private boolean touchMac(View image, MotionEvent event) {
        if (event.getAction() != MotionEvent.ACTION_UP || frameWidth == 0 || frameHeight == 0) {
            return true;
        }
        float scale = Math.min(image.getWidth() / (float) frameWidth, image.getHeight() / (float) frameHeight);
        int x = (int) ((event.getX() - (image.getWidth() - frameWidth * scale) / 2) / scale);
        int y = (int) ((event.getY() - (image.getHeight() - frameHeight * scale) / 2) / scale);
        if (x >= 0 && x < frameWidth && y >= 0 && y < frameHeight) {
            new Thread(() -> {
                try {
                    screen.click(x, y);
                } catch (IOException error) {
                    failed("No se pudo enviar el toque al Mac.");
                }
            }, "Mac login touch").start();
        }
        return true;
    }

    private void typeInMac() {
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        typing = new AlertDialog.Builder(activity).setTitle("Escribir en el Mac")
                .setView(field).setNegativeButton("Cancelar", null)
                .setPositiveButton("Enviar y pulsar Intro", (ignored, button) -> {
                    char[] value = new char[field.length()];
                    field.getText().getChars(0, value.length, value, 0);
                    field.getText().clear();
                    new Thread(() -> {
                        try {
                            screen.sendText(value);
                        } catch (IOException error) {
                            failed("No se pudo enviar el texto al Mac.");
                        } finally {
                            Arrays.fill(value, '\0');
                        }
                    }, "Mac login keyboard").start();
                }).create();
        typing.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        typing.setOnDismissListener(ignored -> field.getText().clear());
        typing.show();
    }
}
