package modder.hub.dexeditor.smali;

import android.content.Context;

import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import dalvik.system.DexClassLoader;

/**
 * Optional full Java-to-Smali compile pipeline (ECJ -> .class -> D8 -> .dex -> Baksmali -> Smali).
 *
 * <p>Keeps the base APK small by loading {@code ecj.jar} and {@code r8.jar} (or {@code d8.jar})
 * dynamically from {@code <filesDir>/tools/} or {@code <externalFilesDir>/tools/} if installed.
 * Output is ALWAYS disassembled back into Smali so callers save through the normal Smali pipeline
 * (diffable, undoable, and never blindly overwriting classes.dex).</p>
 */
public final class JavaToSmaliCompiler {

    public static final class CompileResult {
        public final boolean available;
        public final boolean compiled;
        public final String smali;
        public final String error;

        private CompileResult(boolean available, boolean compiled, String smali, String error) {
            this.available = available;
            this.compiled = compiled;
            this.smali = smali;
            this.error = error;
        }

        static CompileResult unavailable(String message) {
            return new CompileResult(false, false, null, message);
        }

        static CompileResult success(String smali) {
            return new CompileResult(true, true, smali, null);
        }

        static CompileResult fail(String error) {
            return new CompileResult(true, false, null, error);
        }
    }

    private JavaToSmaliCompiler() {}

    public static boolean isToolchainAvailable(Context context) {
        return findToolFile(context, "ecj.jar") != null
                && (findToolFile(context, "r8.jar") != null || findToolFile(context, "d8.jar") != null);
    }

    public static File toolsDir(Context context) {
        return new File(context.getFilesDir(), "tools");
    }

    private static File findToolFile(Context context, String name) {
        if (context == null) return null;
        File internal = new File(new File(context.getFilesDir(), "tools"), name);
        if (internal.isFile() && internal.length() > 0) return internal;
        File ext = context.getExternalFilesDir(null);
        if (ext != null) {
            File external = new File(new File(ext, "tools"), name);
            if (external.isFile() && external.length() > 0) return external;
        }
        return null;
    }

    /**
     * Compiles {@code javaSource} into Smali for {@code targetClassDescriptor} (e.g. {@code Lcom/foo/Bar;}).
     * Never throws; returns a structured {@link CompileResult}.
     */
    public static CompileResult compileToSmali(
            Context context,
            String targetClassDescriptor,
            String javaSource,
            int dexVersion) {
        if (context == null) {
            return CompileResult.unavailable("Context unavailable.");
        }
        File ecjJar = findToolFile(context, "ecj.jar");
        File d8Jar = findToolFile(context, "r8.jar");
        if (d8Jar == null) d8Jar = findToolFile(context, "d8.jar");
        File androidJar = findToolFile(context, "android.jar");

        if (ecjJar == null || d8Jar == null) {
            File dir = toolsDir(context);
            return CompileResult.unavailable(
                    "Full Java compiler toolchain is not installed.\n\n"
                    + "To compile complex Java edits directly into Smali, place:\n"
                    + "• ecj.jar\n"
                    + "• r8.jar (or d8.jar)\n"
                    + "• android.jar (optional, recommended)\n\n"
                    + "inside:\n" + dir.getAbsolutePath());
        }

        if (javaSource == null || javaSource.trim().isEmpty()) {
            return CompileResult.fail("Java source is empty.");
        }

        String internalName = normalizeInternalName(targetClassDescriptor);
        File workDir = new File(context.getCacheDir(), "java2smali_" + System.nanoTime());
        File srcRoot = new File(workDir, "src");
        File clsDir = new File(workDir, "classes");
        File dexDir = new File(workDir, "dex");
        try {
            String relJava = internalName + ".java";
            File srcFile = new File(srcRoot, relJava);
            File srcParent = srcFile.getParentFile();
            if (srcParent != null && !srcParent.exists() && !srcParent.mkdirs()) {
                return CompileResult.fail("Could not create temp source directory.");
            }
            if (!clsDir.mkdirs() || !dexDir.mkdirs()) {
                return CompileResult.fail("Could not create temp compiler directories.");
            }
            try (FileOutputStream fos = new FileOutputStream(srcFile)) {
                fos.write(javaSource.getBytes(StandardCharsets.UTF_8));
            }

            // 1. Compile .java -> .class via ECJ
            List<String> ecjArgs = new ArrayList<>();
            ecjArgs.add("-1.8");
            ecjArgs.add("-proc:none");
            ecjArgs.add("-nowarn");
            ecjArgs.add("-d");
            ecjArgs.add(clsDir.getAbsolutePath());
            if (androidJar != null) {
                ecjArgs.add("-bootclasspath");
                ecjArgs.add(androidJar.getAbsolutePath());
            }
            ecjArgs.add(srcFile.getAbsolutePath());

            StringWriter outSw = new StringWriter();
            StringWriter errSw = new StringWriter();
            ClassLoader ecjLoader = buildLoader(context, ecjJar, workDir);
            Class<?> ecjMain = ecjLoader.loadClass("org.eclipse.jdt.internal.compiler.batch.Main");
            Method compile = ecjMain.getMethod("compile",
                    String[].class, PrintWriter.class, PrintWriter.class,
                    ecjLoader.loadClass("org.eclipse.jdt.core.compiler.CompilationProgress"));
            boolean ok = Boolean.TRUE.equals(compile.invoke(
                    null,
                    ecjArgs.toArray(new String[0]),
                    new PrintWriter(outSw),
                    new PrintWriter(errSw),
                    null));
            if (!ok) {
                String msg = (errSw.toString() + "\n" + outSw.toString()).trim();
                return CompileResult.fail(msg.isEmpty() ? "Java compilation failed." : msg);
            }

            List<File> classFiles = new ArrayList<>();
            collectFiles(clsDir, ".class", classFiles);
            if (classFiles.isEmpty()) {
                return CompileResult.fail("Compiler produced no .class files.");
            }

            // 2. Convert .class -> .dex via D8
            List<String> d8Args = new ArrayList<>();
            d8Args.add("--output");
            d8Args.add(dexDir.getAbsolutePath());
            if (androidJar != null) {
                d8Args.add("--lib");
                d8Args.add(androidJar.getAbsolutePath());
            }
            for (File cf : classFiles) {
                d8Args.add(cf.getAbsolutePath());
            }

            ClassLoader d8Loader = buildLoader(context, d8Jar, workDir);
            Class<?> d8Class = d8Loader.loadClass("com.android.tools.r8.D8");
            Method d8Main = d8Class.getMethod("main", String[].class);
            d8Main.invoke(null, (Object) d8Args.toArray(new String[0]));

            File outDex = new File(dexDir, "classes.dex");
            if (!outDex.isFile() || outDex.length() == 0) {
                return CompileResult.fail("D8 did not produce classes.dex.");
            }

            // 3. Disassemble target class back to Smali via Baksmali (SharedSmaliUtils)
            DexBackedDexFile dexFile = DexFileFactory.loadDexFile(outDex, Opcodes.forDexVersion(dexVersion));
            String wantedDesc = "L" + internalName + ";";
            ClassDef matched = null;
            for (ClassDef def : dexFile.getClasses()) {
                if (wantedDesc.equals(def.getType())) {
                    matched = def;
                    break;
                }
            }
            if (matched == null && !dexFile.getClasses().isEmpty()) {
                matched = dexFile.getClasses().iterator().next();
            }
            if (matched == null) {
                return CompileResult.fail("Compiled DEX contained no class definitions.");
            }
            String smali = SharedSmaliUtils.disassembleClass(matched);
            if (smali == null || smali.trim().isEmpty()) {
                return CompileResult.fail("Baksmali produced empty Smali output.");
            }
            return CompileResult.success(smali);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            String msg = cause.getMessage();
            return CompileResult.fail(msg != null && !msg.trim().isEmpty() ? msg : cause.toString());
        } finally {
            deleteQuietly(workDir);
        }
    }

    private static ClassLoader buildLoader(Context context, File jar, File workDir) throws Exception {
        ClassLoader parent = JavaToSmaliCompiler.class.getClassLoader();
        // On Android, DEX-based jars load via DexClassLoader; on JVM tests, URLClassLoader works.
        File optDir = new File(workDir, "opt");
        if (!optDir.exists()) //noinspection ResultOfMethodCallIgnored
            optDir.mkdirs();
        try {
            return new DexClassLoader(jar.getAbsolutePath(), optDir.getAbsolutePath(), null, parent);
        } catch (Throwable ignored) {
            return new URLClassLoader(new URL[]{jar.toURI().toURL()}, parent);
        }
    }

    private static String normalizeInternalName(String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) return "CompiledClass";
        String s = descriptor.trim().replace('.', '/');
        if (s.startsWith("L") && s.endsWith(";") && s.length() > 2) {
            s = s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static void collectFiles(File dir, String suffix, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) collectFiles(f, suffix, out);
            else if (f.getName().endsWith(suffix)) out.add(f);
        }
    }

    private static void deleteQuietly(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] kids = file.listFiles();
            if (kids != null) {
                for (File k : kids) deleteQuietly(k);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
