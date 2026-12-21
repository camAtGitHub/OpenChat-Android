package au.org.openchat.voice;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Android document picker and dialogs. File I/O and key derivation run off the UI thread. */
final class BackupControls {
    private static final int EXPORT = 71, IMPORT = 72;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private final Activity activity;
    private final Ui ui;
    private final ExecutorService workers;
    private final AppStore store;
    private final Consumer<Boolean> busy;
    private final Consumer<Backup> restored;
    interface Snapshot {
        Callable<Backup> captureFields() throws Exception;
    }
    private final Snapshot snapshot;
    private final Button exportButton, importButton;
    private final TextView progress;
    private AlertDialog dialog;
    private boolean closed;
    private byte[] pendingExport;
    private int pendingRequest;

    BackupControls(Activity activity, Ui ui, LinearLayout page, ExecutorService workers, AppStore store,
            Consumer<Boolean> busy, Consumer<Backup> restored, Snapshot snapshot) {
        this.activity = activity;
        this.ui = ui;
        this.workers = workers;
        this.store = store;
        this.busy = busy;
        this.restored = restored;
        this.snapshot = snapshot;
        LinearLayout row = ui.row();
        exportButton = ui.button("Export backup", false, this::startExport);
        importButton = ui.button("Import backup", false, () -> pick(IMPORT));
        row.addView(exportButton, new LinearLayout.LayoutParams(0, WRAP, 1));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, WRAP, 1);
        right.leftMargin = ui.dp(8);
        row.addView(importButton, right);
        page.addView(row, ui.spaced(MATCH, WRAP, 0, 10, 0, 0));
        progress = ui.text("", 14, Ui.ACCENT);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress.setVisibility(View.GONE);
        page.addView(progress, ui.spaced(MATCH, WRAP, 0, 6, 0, 0));
    }

    void setEnabled(boolean enabled) {
        exportButton.setEnabled(enabled);
        importButton.setEnabled(enabled);
    }

    void close() {
        closed = true;
        pendingExport = null;
        if (dialog != null) dialog.dismiss();
    }

    private void startExport() {
        try {
            // Read controls on the main thread, then load slots and chat on the worker.
            Callable<Backup> data = snapshot.captureFields();
            password(true, pass -> work("Encrypting backup…", "Couldn’t prepare the backup. Check the saved slots and API key.",
                    () -> {
                        try {
                            return BackupFile.seal(data.call(), pass);
                        } finally {
                            Arrays.fill(pass, '\0');
                        }
                    }, file -> {
                        pendingExport = file;
                        pick(EXPORT);
                    }));
        } catch (Exception failure) {
            alert("Check settings", failure.getMessage());
        }
    }

    private void pick(int request) {
        Intent intent = new Intent(request == EXPORT ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(request == EXPORT ? "application/octet-stream" : "*/*");
        if (request == EXPORT) {
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            intent.putExtra(Intent.EXTRA_TITLE, "OpenChat-" + stamp + ".openchat");
        }
        pendingRequest = request;
        busy.accept(true);
        try {
            activity.startActivityForResult(intent, request);
        } catch (RuntimeException unavailable) {
            pendingRequest = 0;
            pendingExport = null;
            busy.accept(false);
            alert("File picker unavailable", "Couldn’t open Android’s file picker.");
        }
    }

    static boolean handles(int code) { return code == EXPORT || code == IMPORT; }

    void onResult(int request, int result, Intent intent) {
        if (closed || !handles(request) || request != pendingRequest) return;
        pendingRequest = 0;
        byte[] file = pendingExport;
        pendingExport = null;
        busy.accept(false);
        if (result != Activity.RESULT_OK) return;
        Uri uri = intent == null ? null : intent.getData();
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            alert("File unavailable", "Choose a document using Android’s file picker.");
            return;
        }
        if (request == EXPORT) {
            work("Saving backup…", "Couldn’t save the backup. Try a different location.", () -> {
                try (OutputStream out = activity.getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null || file == null) throw new IOException();
                    out.write(file);
                }
                return true;
            }, ok -> alert("Backup saved", "Keep your password somewhere safe. OpenChat can’t recover it."));
        } else {
            work("Reading backup…", "Couldn’t read this file. Try another location.", () -> {
                try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                    return BackupFile.read(in);
                }
            }, this::unlock);
        }
    }

    private void unlock(byte[] file) {
        password(false, pass -> work("Checking backup…",
                "Incorrect password, damaged file or unsupported backup. Nothing was changed.",
                () -> {
                    try {
                        return BackupFile.open(file, pass);
                    } catch (GeneralSecurityException wrongPasswordOrDamagedFile) {
                        return null;
                    } finally {
                        Arrays.fill(pass, '\0');
                    }
                }, backup -> {
                    if (backup != null) {
                        confirmRestore(backup);
                        return;
                    }
                    dialog = new AlertDialog.Builder(activity).setTitle("Couldn’t unlock backup")
                            .setMessage("The password is incorrect or the file is damaged. Nothing was changed.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Try again", (d, which) -> unlock(file)).create();
                    showDialog();
                }));
    }

    private void confirmRestore(Backup backup) {
        String summary = backup.slotCount() + " saved slots · " + backup.conversation.transcript().length()
                + " chat messages\n" + (backup.apiKey.isEmpty() ? "No OpenRouter key" : "OpenRouter key included");
        dialog = new AlertDialog.Builder(activity).setTitle("Replace all OpenChat data?")
                .setMessage(summary + "\n\nThis replaces settings, API key, all ten slots, chat, summaries and draft. "
                        + "Empty slots in the backup clear existing slots. Unsaved edits will be lost.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Replace and restore", (d, which) ->
                    work("Restoring backup…", "Restore failed. Check device storage and try again.", () -> {
                        store.restore(backup);
                        return backup;
                    }, restored)).create();
        showDialog();
    }

    private EditText secret(String hint) {
        EditText field = ui.input(hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, "");
        field.setContentDescription(hint);
        field.setSingleLine(true);
        field.setSaveEnabled(false);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return field;
    }

    private void password(boolean exporting, Consumer<char[]> submit) {
        LinearLayout panel = ui.column();
        panel.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4));
        panel.addView(ui.text(exporting
                ? "Choose a long, unique password of at least 12 characters. You’ll need it to restore this backup."
                : "Enter the password you used to export this backup.", 15, Ui.TEXT));
        EditText first = secret("Backup password");
        EditText second = secret("Confirm password");
        panel.addView(first, ui.spaced(MATCH, WRAP, 0, 12, 0, 0));
        if (exporting) panel.addView(second, ui.spaced(MATCH, WRAP, 0, 8, 0, 0));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        AlertDialog prompt = new AlertDialog.Builder(activity)
                .setTitle(exporting ? "Encrypt backup" : "Unlock backup").setView(scroll)
                .setNegativeButton("Cancel", null).setPositiveButton(exporting ? "Choose location" : "Unlock", null)
                .create();
        dialog = prompt;
        showDialog(() -> {
            first.getText().clear();
            second.getText().clear();
        });
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (first.length() == 0 || (exporting && Character.codePointCount(first.getText(), 0, first.length()) < 12)) {
                first.setError(exporting ? "Use at least 12 characters." : "Enter the backup password.");
                return;
            }
            if (exporting && !android.text.TextUtils.equals(first.getText(), second.getText())) {
                second.setError("Passwords don’t match.");
                return;
            }
            char[] pass = new char[first.length()];
            first.getText().getChars(0, pass.length, pass, 0);
            prompt.dismiss();
            submit.accept(pass);
        });
    }

    private void showDialog() { showDialog(null); }

    private void showDialog(Runnable cleanup) {
        AlertDialog current = dialog;
        current.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        current.setOnDismissListener(d -> {
            if (cleanup != null) cleanup.run();
            if (dialog == current) dialog = null;
        });
        current.show();
    }

    private void alert(String title, String message) {
        dialog = new AlertDialog.Builder(activity).setTitle(title).setMessage(message)
                .setPositiveButton("OK", null).create();
        showDialog();
    }

    private <T> void work(String label, String error, Callable<T> task, Consumer<T> done) {
        busy.accept(true);
        progress.setText(label);
        progress.setVisibility(View.VISIBLE);
        workers.execute(() -> {
            try {
                T result = task.call();
                activity.runOnUiThread(() -> {
                    if (closed) return;
                    finish();
                    done.accept(result);
                });
            } catch (Exception failure) {
                // Provider and parser exceptions can include private file contents.
                boolean tooLarge = failure instanceof BackupFile.TooLarge;
                activity.runOnUiThread(() -> {
                    if (closed) return;
                    finish();
                    alert("Backup unavailable", tooLarge ? "Backup data exceeds the 8 MiB limit." : error);
                });
            }
        });
    }

    private void finish() {
        progress.setVisibility(View.GONE);
        busy.accept(false);
    }
}
