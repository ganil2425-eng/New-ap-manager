package io.github.abdurazaaqmohammed.util.nativecore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JNI bridge to {@code libap_fastcore.so} (Rust zero-copy mmap engine for hashing,
 * SIMD file search, ELF32/64 parsing, and DEX binary pre-indexing).
 *
 * <p>Every entrypoint returns {@code null} when the native library is absent (e.g., on JVM unit
 * tests) or on any error so callers fall back transparently to pure Java.</p>
 */
public final class RustFastCore {

    private static final boolean LOADED;

    static {
        boolean ok = false;
        try {
            System.loadLibrary("ap_fastcore");
            ok = true;
        } catch (Throwable ignored) {
        }
        LOADED = ok;
    }

    public static final class SearchHit {
        public final int lineNumber;
        public final String snippet;

        public SearchHit(int lineNumber, String snippet) {
            this.lineNumber = lineNumber;
            this.snippet = snippet;
        }
    }

    public static final class ApkDexSummary {
        public int dexCount;
        public int totalClasses;
        public int totalMethods;
        public int totalStrings;
        public final Set<String> billingHints = new LinkedHashSet<>();
        public final Set<String> drmIntegrityHints = new LinkedHashSet<>();
        public final Set<String> sslHints = new LinkedHashSet<>();
        public final Set<String> adHints = new LinkedHashSet<>();
        public final Set<String> tamperHints = new LinkedHashSet<>();
    }

    public static final class Elf16KbAuditResult {
        public final List<String> passed = new ArrayList<>();
        public final List<String> failed = new ArrayList<>();
    }

    private RustFastCore() {}

    public static boolean isAvailable() {
        return LOADED;
    }

    private static native String nativeHashAll(String path);

    private static native String nativeSearchFile(String path, String query, boolean matchCase, int maxHits);

    private static native String nativeInspectElf(String path, int maxSyms, int maxStrs);

    private static native String nativeScanApkDexSummary(String path, int maxPerKind);

    private static native String nativeAuditApk16KbElf(String path);

    /**
     * Computes MD5, SHA-1, SHA-256, SHA-512, and CRC32 in one mmap pass via Rust.
     * Returns {@code null} when native engine is unavailable or fails.
     */
    public static Map<String, String> hashAll(File file) {
        if (!LOADED || file == null || !file.isFile() || !file.canRead()) return null;
        try {
            String raw = nativeHashAll(file.getAbsolutePath());
            if (raw == null || raw.isEmpty()) return null;
            String[] parts = raw.split("\\|", -1);
            if (parts.length != 5) return null;
            Map<String, String> map = new LinkedHashMap<>();
            map.put("MD5", parts[1]);
            map.put("SHA-1", parts[2]);
            map.put("SHA-256", parts[3]);
            map.put("SHA-512", parts[4]);
            map.put("CRC32", parts[0]);
            return map;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * SIMD mmap byte search across text/smali/log files (<= 16 MiB).
     * Returns {@code null} when unavailable so Java BufferedReader handles fallback cleanly.
     */
    public static List<SearchHit> searchFile(File file, String query, boolean matchCase, int maxHits) {
        if (!LOADED || file == null || !file.isFile() || query == null || query.isEmpty() || maxHits <= 0) {
            return null;
        }
        try {
            String raw = nativeSearchFile(file.getAbsolutePath(), query, matchCase, maxHits);
            if (raw == null) return null;
            if (raw.isEmpty()) return Collections.emptyList();
            String[] lines = raw.split("\n");
            List<SearchHit> hits = new ArrayList<>(lines.length);
            for (String line : lines) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                int ln = Integer.parseInt(line.substring(0, tab));
                hits.add(new SearchHit(ln, line.substring(tab + 1)));
            }
            return hits;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Zero-copy Rust ELF parser output or {@code null} on failure. */
    public static String inspectElfRaw(File file, int maxSyms, int maxStrs) {
        if (!LOADED || file == null || !file.isFile()) return null;
        try {
            return nativeInspectElf(file.getAbsolutePath(), maxSyms, maxStrs);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Zero-copy Rust multi-DEX APK pre-scanner or {@code null} on failure. */
    public static ApkDexSummary scanApkDex(File apkOrDex, int maxPerKind) {
        if (!LOADED || apkOrDex == null || !apkOrDex.isFile()) return null;
        try {
            String raw = nativeScanApkDexSummary(apkOrDex.getAbsolutePath(), maxPerKind);
            if (raw == null || raw.isEmpty()) return null;
            ApkDexSummary s = new ApkDexSummary();
            for (String line : raw.split("\n")) {
                if (line.startsWith("DEX_COUNT=")) s.dexCount = parseInt(line.substring(10));
                else if (line.startsWith("CLASSES=")) s.totalClasses = parseInt(line.substring(8));
                else if (line.startsWith("METHODS=")) s.totalMethods = parseInt(line.substring(8));
                else if (line.startsWith("STRINGS=")) s.totalStrings = parseInt(line.substring(8));
                else {
                    int tab = line.indexOf('\t');
                    if (tab <= 0) continue;
                    String tag = line.substring(0, tab);
                    String val = line.substring(tab + 1);
                    switch (tag) {
                        case "BILLING": s.billingHints.add(val); break;
                        case "DRM_INT": s.drmIntegrityHints.add(val); break;
                        case "SSL": s.sslHints.add(val); break;
                        case "ADS": s.adHints.add(val); break;
                        case "TAMPER": s.tamperHints.add(val); break;
                        default: break;
                    }
                }
            }
            return s;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Zero-copy Rust 16 KB ELF PT_LOAD alignment audit for an APK without writing temporary files.
     * Returns {@code null} when native engine is unavailable or fails so caller falls back to Java.
     */
    public static Elf16KbAuditResult auditApk16KbElf(File apk) {
        if (!LOADED || apk == null || !apk.isFile()) return null;
        try {
            String raw = nativeAuditApk16KbElf(apk.getAbsolutePath());
            if (raw == null) return null;
            Elf16KbAuditResult res = new Elf16KbAuditResult();
            if (!raw.isEmpty()) {
                for (String line : raw.split("\n")) {
                    int tab = line.indexOf('\t');
                    if (tab <= 0) continue;
                    String status = line.substring(0, tab);
                    String msg = line.substring(tab + 1);
                    if ("PASS".equals(status)) res.passed.add(msg);
                    else if ("FAIL".equals(status)) res.failed.add(msg);
                }
            }
            return res;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception ignored) {
            return 0;
        }
    }
}
