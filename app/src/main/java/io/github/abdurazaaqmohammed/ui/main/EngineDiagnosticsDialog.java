package io.github.abdurazaaqmohammed.ui.main;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.Locale;

import io.github.abdurazaaqmohammed.feature.dex.OfflineReAiEngine;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.text.FileSize;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.nativecore.RustFastCore;
import io.github.codehasan.colorpicker.extensions.Extensions;
import modder.hub.dexeditor.smali.JavaToSmaliCompiler;

/**
 * Modern Material 3 status card showing runtime engine availability (Rust Core, Java-to-Smali
 * compiler toolchain, local loopback LLM, heap usage, and cache size) with safe fallbacks.
 */
public final class EngineDiagnosticsDialog {

    private EngineDiagnosticsDialog() {}

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        float d = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(16 * d);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Math.round(8 * d), pad, Math.round(8 * d));
        scroll.addView(root);

        boolean rustActive = RustFastCore.isAvailable();
        root.addView(buildCard(activity, d,
                "Rust FastCore",
                rustActive ? "ACTIVE" : "JAVA FALLBACK",
                rustActive ? 0xFF22C55E : 0xFFF59E0B,
                rustActive
                        ? "Native libap_fastcore.so loaded (fast hashing, SIMD search, DEX/ELF scan, ZipAlign)."
                        : "Running safe Java fallback (zero errors). To enable native speed, build libap_fastcore.so with tools/build-rust-core.sh."));

        boolean javaCompilerReady = JavaToSmaliCompiler.isToolchainAvailable(activity);
        File toolsDir = JavaToSmaliCompiler.toolsDir(activity);
        root.addView(buildCard(activity, d,
                "Java → Smali Compiler",
                javaCompilerReady ? "ECJ + D8 READY" : "BRIDGE MODE",
                javaCompilerReady ? 0xFF22C55E : 0xFF38BDF8,
                javaCompilerReady
                        ? "Simple edits use fast JavaPatchBridge; complex edits compile via ECJ+D8 and save as Smali."
                        : "Simple Java edits work now. For full Java compile, place ecj.jar + r8.jar (+ android.jar) in:\n" + toolsDir.getAbsolutePath()));

        final TextView llmStatusTv = new TextView(activity);
        final TextView llmBodyTv = new TextView(activity);
        root.addView(buildDynamicCard(activity, d, "Local Offline LLM", "CHECKING…", 0xFF94A3B8,
                "Probing " + OfflineReAiEngine.DEFAULT_LOCAL_ENDPOINT + " (loopback only, no internet).",
                llmStatusTv, llmBodyTv));

        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long maxMb = rt.maxMemory() / (1024 * 1024);
        int pct = maxMb > 0 ? Math.round((usedMb * 100f) / maxMb) : 0;
        root.addView(buildCard(activity, d,
                "App Memory (Heap)",
                usedMb + " / " + maxMb + " MB",
                pct > 80 ? 0xFFEF4444 : (pct > 60 ? 0xFFF59E0B : 0xFF22C55E),
                String.format(Locale.ROOT, "Current heap usage: %d%%. Icon/thumbnail caches are byte-bounded to prevent OOM.", pct)));

        final TextView cacheStatusTv = new TextView(activity);
        final TextView cacheBodyTv = new TextView(activity);
        root.addView(buildDynamicCard(activity, d, "App Cache", "MEASURING…", 0xFF94A3B8,
                "Calculating cache folder size…", cacheStatusTv, cacheBodyTv));

        MaterialButton copyPathBtn = new MaterialButton(activity, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        copyPathBtn.setText("Copy tools/ Path");
        copyPathBtn.setAllCaps(false);
        copyPathBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Tools path", toolsDir.getAbsolutePath()));
            Extensions.showMessage(activity, "Copied: " + toolsDir.getAbsolutePath());
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = Math.round(6 * d);
        root.addView(copyPathBtn, btnLp);

        AppExecutors.io().execute(() -> {
            String endpoint = activity.getSharedPreferences("editor_prefs", Context.MODE_PRIVATE)
                    .getString("local_gguf_endpoint", OfflineReAiEngine.DEFAULT_LOCAL_ENDPOINT);
            boolean online;
            String msg;
            try {
                OfflineReAiEngine.probeLocalLoopbackLlm(endpoint);
                online = true;
                msg = "Connected to loopback server at " + endpoint;
            } catch (Exception e) {
                online = false;
                msg = "No local llama-server running on " + endpoint + ". Built-in offline AI advisor still works instantly.";
            }
            long cacheBytes = dirSize(activity.getCacheDir());
            final boolean fOnline = online;
            final String fMsg = msg;
            final String fCache = FileSize.getHumanReadableFileSize(cacheBytes);
            AppExecutors.runOnUiIfAlive(activity, () -> {
                llmStatusTv.setText(fOnline ? "ONLINE" : "OFFLINE");
                styleBadge(llmStatusTv, fOnline ? 0xFF22C55E : 0xFF94A3B8, d);
                llmBodyTv.setText(fMsg);

                cacheStatusTv.setText(fCache);
                styleBadge(cacheStatusTv, cacheBytes > 150L * 1024 * 1024 ? 0xFFF59E0B : 0xFF38BDF8, d);
                cacheBodyTv.setText("Temporary extracted archives, thumbnails, and staging cache.");
            });
        });

        new MaterialAlertDialogBuilder(activity)
                .setTitle("Engine Status & Diagnostics")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .show();
    }

    private static View buildCard(Context ctx, float d, String title, String badge, int badgeColor, String body) {
        TextView badgeTv = new TextView(ctx);
        TextView bodyTv = new TextView(ctx);
        return buildDynamicCard(ctx, d, title, badge, badgeColor, body, badgeTv, bodyTv);
    }

    private static View buildDynamicCard(Context ctx, float d, String title, String badge, int badgeColor,
                                         String body, TextView badgeTv, TextView bodyTv) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(12 * d);
        card.setPadding(p, Math.round(10 * d), p, Math.round(10 * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(14 * d);
        bg.setColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainer, 0xFF1F2937));
        bg.setStroke(Math.max(1, Math.round(d)),
                MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutlineVariant, 0xFF334155));
        card.setBackground(bg);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFFFFFFFF));
        top.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        badgeTv.setText(badge);
        badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        badgeTv.setTypeface(Typeface.DEFAULT_BOLD);
        styleBadge(badgeTv, badgeColor, d);
        top.addView(badgeTv);
        card.addView(top);

        bodyTv.setText(body);
        bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        bodyTv.setTextColor(MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF94A3B8));
        bodyTv.setPadding(0, Math.round(5 * d), 0, 0);
        card.addView(bodyTv);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(8 * d);
        card.setLayoutParams(lp);
        return card;
    }

    private static void styleBadge(TextView tv, int color, float d) {
        tv.setTextColor(color);
        tv.setPadding(Math.round(8 * d), Math.round(3 * d), Math.round(8 * d), Math.round(3 * d));
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(10 * d);
        pill.setColor((color & 0x00FFFFFF) | 0x22000000);
        tv.setBackground(pill);
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists() || FileUtils.isSymlink(f)) return 0L;
        if (f.isFile()) return f.length();
        File[] kids = f.listFiles();
        if (kids == null) return 0L;
        long total = 0L;
        for (File k : kids) total += dirSize(k);
        return total;
    }
}
