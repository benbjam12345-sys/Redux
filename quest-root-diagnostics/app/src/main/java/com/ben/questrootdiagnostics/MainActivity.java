package com.ben.questrootdiagnostics;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Read-only Quest root, connectivity, app-installation, and error diagnostics.
 * This app does not patch firmware, spoof OS versions, or defeat game attestation.
 */
public class MainActivity extends Activity {
    private static final int BG = Color.rgb(9, 10, 13);
    private static final int PANEL = Color.rgb(22, 24, 31);
    private static final int PANEL_ALT = Color.rgb(29, 31, 40);
    private static final int RED = Color.rgb(232, 61, 80);
    private static final int WHITE = Color.rgb(241, 243, 248);
    private static final int MUTED = Color.rgb(151, 158, 174);
    private static final int GREEN = Color.rgb(64, 205, 133);
    private static final String SINGULARITY_PACKAGE = "com.lumi.singularity";
    private static final String SINGULARITY_ACTIVITY = "com.lumi.singularity.ui.activities.MainActivity";
    private static final String GORILLA_PACKAGE = "com.AnotherAxiom.GorillaTag";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView rootValue, osValue, networkValue, gameValue, logView;
    private Button checkRootButton, runCompatButton;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildUi();
        renderOs();
        renderNetwork();
        log("Ready. This build checks status only; it does not bypass authorization.");
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22), dp(22), dp(22), dp(26));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));

        page.addView(text("QUEST ROUTE CHECK", 15, RED, true));
        TextView title = text("Root & game diagnostics", 27, WHITE, true);
        LinearLayout.LayoutParams titleLp = params(-1, -2);
        titleLp.topMargin = dp(4);
        page.addView(title, titleLp);
        TextView subtitle = text("META QUEST 3S  •  READ-ONLY CHECKS", 12, MUTED, true);
        LinearLayout.LayoutParams subLp = params(-1, -2);
        subLp.topMargin = dp(5);
        page.addView(subtitle, subLp);

        TextView notice = text("This app can request root permission to read diagnostic logs. It cannot defeat Gorilla Tag's attestation or authorization checks, and it will not change firmware or fake an OS version.", 13, MUTED, false);
        notice.setPadding(dp(14), dp(12), dp(14), dp(12));
        notice.setBackground(round(PANEL_ALT, dp(12)));
        LinearLayout.LayoutParams noticeLp = params(-1, -2);
        noticeLp.topMargin = dp(18);
        page.addView(notice, noticeLp);

        rootValue = addStatusCard(page, "ROOT ACCESS", "Not checked yet");
        osValue = addStatusCard(page, "INSTALLED OS", "Reading device information…");
        networkValue = addStatusCard(page, "NETWORK", "Checking connection…");
        gameValue = addStatusCard(page, "GORILLA TAG INSTALL", "Not checked yet");

        checkRootButton = button("CHECK ROOT", true);
        LinearLayout.LayoutParams rootLp = params(-1, 54);
        rootLp.topMargin = dp(17);
        page.addView(checkRootButton, rootLp);
        checkRootButton.setOnClickListener(v -> runRootCheck());

        runCompatButton = button("CHECK ROOT FIRST", false);
        runCompatButton.setEnabled(false);
        runCompatButton.setAlpha(0.55f);
        LinearLayout.LayoutParams compatLp = params(-1, 54);
        compatLp.topMargin = dp(9);
        page.addView(runCompatButton, compatLp);
        runCompatButton.setOnClickListener(v -> runCompatibilityCheck());

        Button logsButton = button("SCAN GAME ERROR LOGS", false);
        LinearLayout.LayoutParams logsLp = params(-1, 48);
        logsLp.topMargin = dp(9);
        page.addView(logsButton, logsLp);
        logsButton.setOnClickListener(v -> scanLogs());

        Button singularityButton = button("OPEN SINGULARITY", false);
        LinearLayout.LayoutParams singLp = params(-1, 48);
        singLp.topMargin = dp(9);
        page.addView(singularityButton, singLp);
        singularityButton.setOnClickListener(v -> openSingularity());

        Button settingsButton = button("OPEN SYSTEM SETTINGS", false);
        LinearLayout.LayoutParams settingsLp = params(-1, 48);
        settingsLp.topMargin = dp(9);
        page.addView(settingsButton, settingsLp);
        settingsButton.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
            catch (Exception e) { Toast.makeText(this, "Could not open Android Settings.", Toast.LENGTH_SHORT).show(); }
        });

        TextView logTitle = text("LOCAL DIAGNOSTIC LOG", 12, MUTED, true);
        LinearLayout.LayoutParams logTitleLp = params(-1, -2);
        logTitleLp.topMargin = dp(20);
        page.addView(logTitle, logTitleLp);

        logView = text("No output yet.", 12, WHITE, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(dp(13), dp(13), dp(13), dp(13));
        logView.setGravity(Gravity.TOP | Gravity.START);
        logView.setBackground(round(PANEL, dp(12)));
        logView.setMinHeight(dp(180));
        LinearLayout.LayoutParams logLp = params(-1, -2);
        logLp.topMargin = dp(9);
        page.addView(logView, logLp);

        TextView foot = text("v1.1  •  Local diagnostics only", 11, MUTED, false);
        LinearLayout.LayoutParams footLp = params(-1, -2);
        footLp.topMargin = dp(14);
        page.addView(foot, footLp);
        setContentView(scroll);
    }

    private TextView addStatusCard(LinearLayout parent, String label, String value) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(round(PANEL, dp(12)));
        LinearLayout.LayoutParams cardLp = params(-1, -2);
        cardLp.topMargin = dp(9);
        parent.addView(card, cardLp);
        card.addView(text(label, 11, MUTED, true));
        TextView result = text(value, 14, WHITE, true);
        LinearLayout.LayoutParams resultLp = params(-1, -2);
        resultLp.topMargin = dp(5);
        card.addView(result, resultLp);
        return result;
    }

    private void runRootCheck() {
        checkRootButton.setEnabled(false);
        checkRootButton.setText("CHECKING ROOT…");
        log("Requesting root access to verify the current root manager grant…");
        worker.execute(() -> {
            String root = checkRoot();
            boolean ok = root.startsWith("ROOT AVAILABLE");
            runOnUiThread(() -> {
                rootValue.setText(root);
                rootValue.setTextColor(ok ? GREEN : RED);
                if (ok) {
                    runCompatButton.setEnabled(true);
                    runCompatButton.setAlpha(1.0f);
                    runCompatButton.setText("RUN COMPATIBILITY CHECK");
                    log("Root access confirmed. The next step checks game/network diagnostics; it does not bypass game security.");
                } else {
                    runCompatButton.setEnabled(false);
                    runCompatButton.setAlpha(0.55f);
                    runCompatButton.setText("CHECK ROOT FIRST");
                    log("Root was not confirmed. Approve the su request in your root manager, then press CHECK ROOT again.");
                }
                checkRootButton.setEnabled(true);
                checkRootButton.setText("CHECK ROOT");
            });
        });
    }

    private void runCompatibilityCheck() {
        if (!rootValue.getText().toString().startsWith("ROOT AVAILABLE")) {
            log("Run CHECK ROOT and approve its root-manager prompt first.");
            runCompatButton.setEnabled(false);
            runCompatButton.setAlpha(0.55f);
            runCompatButton.setText("CHECK ROOT FIRST");
            return;
        }
        runCompatButton.setEnabled(false);
        runCompatButton.setText("CHECKING…");
        renderOs();
        renderNetwork();
        log("Running compatibility diagnostics. No game files or authorization state will be modified.");
        worker.execute(() -> {
            String root = checkRoot();
            String game = getGameStatus();
            String errors = getMatchingLogs();
            boolean ok = root.startsWith("ROOT AVAILABLE");
            runOnUiThread(() -> {
                rootValue.setText(root);
                rootValue.setTextColor(ok ? GREEN : RED);
                gameValue.setText(game);
                gameValue.setTextColor(game.startsWith("Installed") ? GREEN : RED);
                log("Root: " + root.replace('\n', ' '));
                log("Game: " + game.replace('\n', ' '));
                if (errors.isEmpty()) {
                    log("No matching attestation/authorization lines found in recent accessible logs. This does not prove no error occurred.");
                } else {
                    log("Matching recent log lines:\n" + errors);
                    if (errors.toLowerCase(Locale.ROOT).contains("10022") ||
                        errors.toLowerCase(Locale.ROOT).contains("attest")) {
                        log("Interpretation: logs mention attestation. Root access alone does not make the game/device pass attestation.");
                    }
                    if (errors.toLowerCase(Locale.ROOT).contains("authoriz") ||
                        errors.toLowerCase(Locale.ROOT).contains("entitlement")) {
                        log("Interpretation: logs mention authorization/entitlement; use the game's supported installation/account path to resolve it.");
                    }
                }
                if (ok) {
                    runCompatButton.setEnabled(true);
                    runCompatButton.setAlpha(1.0f);
                    runCompatButton.setText("RUN COMPATIBILITY CHECK");
                } else {
                    runCompatButton.setEnabled(false);
                    runCompatButton.setAlpha(0.55f);
                    runCompatButton.setText("CHECK ROOT FIRST");
                }
            });
        });
    }

    private String checkRoot() {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "Timed out — check the root permission prompt";
            }
            String out = readAll(process).trim();
            if (out.contains("uid=0")) return "ROOT AVAILABLE — " + out;
            if (out.isEmpty()) return "No root response — check the Singularity/Magisk grant";
            return "ROOT NOT CONFIRMED — " + out;
        } catch (Exception e) {
            if (process != null) process.destroyForcibly();
            return "Root check failed: " + e.getClass().getSimpleName();
        }
    }

    private String getGameStatus() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(GORILLA_PACKAGE, 0);
            String version = info.versionName == null ? "unknown version" : info.versionName;
            return "Installed — version " + version + " (" + GORILLA_PACKAGE + ")";
        } catch (Exception e) {
            return "Not visible / not installed under " + GORILLA_PACKAGE;
        }
    }

    private String readAll(Process p) throws Exception {
        StringBuilder out = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) if (out.length() < 5000) out.append(line).append('\n');
        }
        return out.toString();
    }

    private void renderOs() {
        String version = Build.VERSION.RELEASE == null ? "unknown" : Build.VERSION.RELEASE;
        String display = Build.DISPLAY == null ? "unknown" : Build.DISPLAY;
        String device = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER) + " " +
                (Build.MODEL == null ? Build.DEVICE : Build.MODEL);
        osValue.setText(device.trim() + "\nAndroid " + version + " (API " + Build.VERSION.SDK_INT + ")\nBuild: " + display);
        osValue.setTextColor(WHITE);
    }

    private void renderNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            Network active = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = cm == null || active == null ? null : cm.getNetworkCapabilities(active);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                networkValue.setText("No internet-capable network detected");
                networkValue.setTextColor(RED);
            } else if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                networkValue.setText("Connected — Android reports internet access");
                networkValue.setTextColor(GREEN);
            } else {
                networkValue.setText("Connected — internet validation not confirmed");
                networkValue.setTextColor(WHITE);
            }
        } catch (Exception e) {
            networkValue.setText("Unable to read network status");
            networkValue.setTextColor(WHITE);
        }
    }

    private String getMatchingLogs() {
        return runRootCommand("logcat -d -t 1600 | grep -iE 'attest|10022|authoriz|entitlement|older os|os version|not supported|device integrity|not trusted' | tail -n 35").trim();
    }

    private void scanLogs() {
        log("Reading recent accessible logs for attestation, authorization, and OS-version clues…");
        worker.execute(() -> {
            String output = getMatchingLogs();
            runOnUiThread(() -> {
                if (output.isEmpty()) {
                    log("No matching lines found, or root/log access was denied. Reproduce the game error, then scan again.");
                } else {
                    log("Matching recent log lines:\n" + output);
                    if (output.contains("10022") || output.toLowerCase(Locale.ROOT).contains("attest")) {
                        log("The screenshot's error is an attestation failure. This app reports it but does not bypass it.");
                    }
                }
            });
        });
    }

    private String runRootCommand(String command) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "Timed out. Check whether root access was approved.";
            }
            return readAll(process);
        } catch (Exception e) {
            if (process != null) process.destroyForcibly();
            return "Could not read logs: " + e.getClass().getSimpleName();
        }
    }

    private void openSingularity() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(SINGULARITY_PACKAGE);
            if (launch == null) {
                // Singularity's published install guide documents this activity as its launch target.
                launch = new Intent(Intent.ACTION_MAIN);
                launch.setComponent(new ComponentName(SINGULARITY_PACKAGE, SINGULARITY_ACTIVITY));
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            startActivity(launch);
            log("Sent launch intent to Singularity.");
        } catch (Exception e) {
            String msg = "Could not open Singularity: " + e.getClass().getSimpleName() +
                    ". Confirm the installed app/package name and version.";
            log(msg);
            Toast.makeText(this, "Could not open Singularity. Check the local log.", Toast.LENGTH_LONG).show();
        }
    }

    private void log(String message) {
        if (logView == null) return;
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String previous = logView.getText().toString();
        if (previous.equals("No output yet.")) previous = "";
        String next = previous + (previous.isEmpty() ? "" : "\n") + "[" + time + "] " + message;
        if (next.length() > 12000) next = next.substring(next.length() - 12000);
        logView.setText(next);
    }

    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(WHITE);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setBackground(round(primary ? RED : PANEL_ALT, dp(12)));
        b.setStateListAnimator(null);
        return b;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private GradientDrawable round(int fill, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        return d;
    }

    private LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width < 0 ? width : dp(width), height < 0 ? height : dp(height));
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
