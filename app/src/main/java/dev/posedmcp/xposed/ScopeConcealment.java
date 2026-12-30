package dev.posedmcp.xposed;

import dev.posedmcp.Logx;
import dev.posedmcp.plugin.HookApi;
import java.io.BufferedReader;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONObject;

/** Internal hooks. They never register ordinary user hooks or capture arguments. */
final class ScopeConcealment {
    private static final List<HookApi.Unhook> HANDLES = new ArrayList<>();
    private static final Map<Object, MountViews.Format> PROC_READERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    /**
     * Per-thread nesting count for callbacks that are reading their own truth.
     * A boolean cannot survive nesting: an inner cleanup clearing it exposes the
     * outer callback to its own hooks again. Every use saves and restores this
     * count in a finally block.
     */
    private static final ThreadLocal<Integer> BYPASS = ThreadLocal.withInitial(() -> 0);
    private static volatile boolean enabled;
    private static volatile ClassLoader moduleLoader;
    /** The scoped application itself; its own classes are never hidden from it. */
    private static volatile String hostPackage = "";
    private static int failures;
    private static boolean installed;

    private ScopeConcealment() {}

    private static boolean bypassed() {
        return BYPASS.get() > 0;
    }

    private static int enterBypass() {
        int previous = BYPASS.get();
        BYPASS.set(previous + 1);
        return previous;
    }

    private static void leaveBypass(int previous) {
        if (previous == 0) BYPASS.remove();
        else BYPASS.set(previous);
    }

    static boolean hiddenClass(String name) {
        if (name == null) return false;
        String host = hostPackage;
        if (!host.isEmpty() && (name.equals(host) || name.startsWith(host + "."))) return false;
        if (name.equals("dev.posedmcp") || name.startsWith("dev.posedmcp.")
                || name.equals("dev.deploy") || name.startsWith("dev.deploy.")
                || name.equals("dev.display") || name.startsWith("dev.display.")) {
            return true;
        }
        for (String prefix : HIDDEN_PREFIXES) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Framework and root-manager names an app may look for.
     *
     * <p>Each entry is a package prefix, not a substring: hiding every class
     * whose name merely contains "xposed" would reach into unrelated apps. The
     * list is broader than LSPosed alone because hardened apps enumerate the
     * whole family (Riru, Zygisk, KernelSU, APatch, LSPatch, SandHook) and a
     * single hit is enough for them to refuse to start.
     */
    private static final String[] HIDDEN_PREFIXES = {
            "de.robv.android.xposed.",
            "io.github.libxposed.",
            "org.lsposed.",
            "com.elderdrivers.riru.",
            "me.weishu.",
            "com.topjohnwu.magisk.",
            "io.github.vvb2060.magisk.",
            "com.saurik.substrate.",
            "org.meowcat.edxposed.",
            "com.solohsu.android.edxp.",
            "top.canyie.dreamland.",
            "com.kingroot.",
            "eu.chainfire.supersu.",
            "com.noshufou.android.su.",
    };

    /**
     * The narrower set hidden from ClassLoader and resource lookups.
     *
     * <p>Hiding a framework name from {@code loadClass} can break the framework
     * loading itself; these three packages are ours and no legitimate code in
     * the host app has any business asking for them. Framework detection still
     * sees nothing in stack traces, package queries, maps, or {@code Class.forName}.
     */
    static boolean hiddenLookupName(String name) {
        if (name == null) return false;
        String host = hostPackage;
        if (!host.isEmpty() && (name.equals(host) || name.startsWith(host + "."))) return false;
        return name.equals("dev.posedmcp") || name.startsWith("dev.posedmcp.")
                || name.equals("dev.deploy") || name.startsWith("dev.deploy.")
                || name.equals("dev.display") || name.startsWith("dev.display.");
    }

    /**
     * Why a class lookup must not be hidden even though the name is ours.
     *
     * <p>The module's own classes, and anything loaded by their class loader or
     * a child of it, are how our hooks and callbacks are linked. Hiding those
     * from ourselves turns a lazy ART verification into a ClassNotFoundException
     * inside class linking, which is fatal to the host application.
     */
    private static boolean moduleLoader(ClassLoader loader) {
        ClassLoader ours = moduleLoader;
        if (ours == null) return loader == ScopeConcealment.class.getClassLoader();
        for (ClassLoader current = loader; current != null; current = current.getParent()) {
            if (current == ours) return true;
        }
        return false;
    }

    static boolean hiddenMap(String line) {
        if (line == null) return false;
        String value = line.toLowerCase(java.util.Locale.ROOT);
        if (value.contains("/dev.posedmcp-") || value.contains("/dev.posedmcp/")
                || value.contains("/dev.deploy-") || value.contains("/dev.deploy/")
                || value.contains("/dev.display-") || value.contains("/dev.display/")
                || mappedFile(value, "libposednative.so") || mappedFile(value, "libxposed_art.so")
                || mappedFile(value, "liblspd.so") || mappedFile(value, "xposedbridge.jar")
                || value.contains("/data/adb/lspd/") || value.contains("/data/adb/lsposed/")
                || value.contains("/data/adb/ksu/") || value.contains("/data/adb/ksud")
                || value.contains("/data/adb/ap/") || value.contains("/data/adb/apatch")
                || value.contains("/org.lsposed.lspd-") || value.contains("/org.lsposed.lspd/")
                || value.contains("memfd:posedmcp") || value.contains("memfd:lspd")) {
            return true;
        }
        for (String marker : MAP_MARKERS) {
            if (scopedMapPath(value) && pathContains(value, marker)) return true;
        }
        return false;
    }

    /**
     * Restricts marker matching to locations root managers and frameworks own.
     *
     * <p>An app is allowed to have a file called {@code lsposed-notes.txt} in its
     * own data directory; hiding that would be a false positive and, worse, a
     * behaviour change in code that has nothing to do with us.
     */
    private static boolean scopedMapPath(String value) {
        return value.contains("/data/adb/") || value.contains("/debug_ramdisk/")
                || value.contains("/sbin/") || value.contains("/system/")
                || value.contains("/system_ext/") || value.contains("/vendor/")
                || value.contains("/data/misc/") || value.contains("memfd:");
    }

    /** Paths and filenames, not arbitrary prose: a hit must look like a path segment. */
    private static boolean pathContains(String value, String marker) {
        int at = 0;
        while ((at = value.indexOf(marker, at)) >= 0) {
            char before = at == 0 ? '/' : value.charAt(at - 1);
            int end = at + marker.length();
            char after = end >= value.length() ? '/' : value.charAt(end);
            if ((before == '/' || before == '[' || before == ' ' || before == '_' || before == '-')
                    && (after == '/' || after == '.' || after == '-' || after == '_'
                            || after == ']' || after == '(' || after == ' ')) {
                return true;
            }
            at = end;
        }
        return false;
    }

    private static final String[] MAP_MARKERS = {
            "posedmcp", "posednative",
            "magisk", "kernelsu", "ksud", "apatch", "riru", "zygisk",
            "lsposed", "lspd", "xposed", "edxposed", "lspatch",
            "sandhook", "libpine", "libwhale", "frida",
    };

    /** A thread the module or its framework created, which an app must not see. */
    static boolean hiddenThreadName(String name) {
        if (name == null) return false;
        String value = name.toLowerCase(java.util.Locale.ROOT);
        return value.contains("posedmcp") || value.startsWith("libsu")
                || value.contains("lspd") || value.contains("lsposed")
                || value.contains("xposed") || value.contains("edxposed")
                || value.contains("magisk") || value.contains("kernelsu")
                || value.startsWith("ksu") || value.contains("zygisk")
                || value.contains("riru") || value.contains("lspatch")
                || value.contains("sandhook") || value.contains("frida");
    }

    /** Removes module/framework frames without touching the app's own stack. */
    static StackTraceElement[] filterTrace(StackTraceElement[] original) {
        if (original == null || !enabled || bypassed()) return original;
        // Read the original class names, not this module's filtered view of
        // them. Without the guard the getClassName hook rewrites a hidden frame
        // to android.os.Handler before this loop sees it, so the loop decides
        // it is ordinary and keeps it.
        int previous = enterBypass();
        try {
            java.util.List<StackTraceElement> kept =
                    new java.util.ArrayList<>(original.length);
            boolean changed = false;
            for (StackTraceElement frame : original) {
                if (frame != null && hiddenStackClass(frame.getClassName())) {
                    changed = true;
                } else {
                    kept.add(frame);
                }
            }
            return changed ? kept.toArray(new StackTraceElement[0]) : original;
        } finally {
            leaveBypass(previous);
        }
    }

    private static boolean mappedFile(String line, String name) {
        int at = line.lastIndexOf('/');
        if (at < 0) return false;
        String leaf = line.substring(at + 1);
        if (leaf.startsWith("memfd:")) leaf = leaf.substring(6);
        return leaf.equals(name) || leaf.equals(name + " (deleted)");
    }

    // ZygoteInit is a real platform class. Restrict this rule to stack views;
    // hiding it from ClassLoader would break legitimate framework code.
    static boolean hiddenStackClass(String name) {
        return hiddenClass(name) || "LSPHooker_".equals(name)
                || "com.android.internal.os.ZygoteInit".equals(name)
                || (name != null && name.startsWith("com.android.internal.os.ZygoteInit$"));
    }

    static boolean externalCaller() {
        return enabled && !bypassed() && !internalCaller();
    }

    static <T> T internalView(java.util.function.Supplier<T> operation) {
        int previous = enterBypass();
        try { return operation.get(); }
        finally { leaveBypass(previous); }
    }

    private static boolean hiddenFrame(Object value) {
        if (!(value instanceof StackTraceElement)) return false;
        int previous = enterBypass();
        try { return hiddenStackClass(((StackTraceElement) value).getClassName()); }
        finally { leaveBypass(previous); }
    }

    static boolean mapsPath(Object arg) {
        String path = ConcealmentPaths.normalized(arg);
        if ("/proc/self/maps".equals(path) || "/proc/thread-self/maps".equals(path)
                || ("/proc/" + android.os.Process.myPid() + "/maps").equals(path)) return true;
        String[] parts = path.split("/");
        if (parts.length != 6 || !parts[0].isEmpty() || !parts[1].equals("proc") || !parts[3].equals("task")
                || !parts[5].equals("maps") || !(parts[2].equals("self")
                || parts[2].equals(String.valueOf(android.os.Process.myPid()))) || parts[4].isEmpty()) return false;
        for (int i = 0; i < parts[4].length(); i++) {
            char digit = parts[4].charAt(i);
            if (digit < '0' || digit > '9') return false;
        }
        return true;
    }

    static synchronized void configure(ClassLoader loader, boolean active) {
        configure(loader, active, "");
    }

    static synchronized void configure(ClassLoader loader, boolean active, String target) {
        enabled = active;
        moduleLoader = ScopeConcealment.class.getClassLoader();
        hostPackage = target == null ? "" : target;
        if (installed || !active) return;
        installed = true;
        enabled = false;
        // Installing a boot-class hook invokes reflection and class loading in
        // the framework itself. Do not inspect those calls while its installer
        // is still holding its own locks.
        int bypass = enterBypass();
        try {
            HookApi api = Framework.hookApi(loader);
            install(api, BufferedReader.class, "readLine", new Class<?>[0], new HookApi.Callback() {
                @Override public void after(HookApi.HookParam p) throws Exception {
                    if (!enabled || bypassed() || p.throwable() != null) return;
                    MountViews.Format view = PROC_READERS.get(p.thisObject());
                    if (view == null || (view != MountViews.Format.MAPS && !ExtendedConcealment.isEnabled())) return;
                    String line = (String) p.result();
                    if (!MountViews.hidden(line, view) || internalCaller()) return;
                    int readerBypass = enterBypass();
                    try {
                        BufferedReader reader = (BufferedReader) p.thisObject();
                        do { line = reader.readLine(); } while (MountViews.hidden(line, view));
                        // Includes EOF: no fabricated lines, and no recursion on a run
                        // of hidden mappings. Unrelated readers are never rewritten.
                        p.setResult(line);
                    } finally { leaveBypass(readerBypass); }
                }
            });
            for (String type : new String[]{"java.io.FileInputStream", "java.io.FileReader",
                    "java.io.InputStreamReader", "java.io.BufferedReader"}) {
                try {
                    keep(api.hookAllConstructors(type, new HookApi.Callback() {
                        @Override public void after(HookApi.HookParam p) {
                            if (!enabled || bypassed() || p.throwable() != null || p.args().length == 0) return;
                            Object source = p.args()[0];
                            MountViews.Format view = source instanceof String || source instanceof File
                                    ? MountViews.proc(source) : PROC_READERS.get(source);
                            if (view != null && (view == MountViews.Format.MAPS || ExtendedConcealment.isEnabled())) {
                                PROC_READERS.put(p.thisObject(), view);
                            }
                        }
                    }), type + "#<init>");
                } catch (Throwable t) { failed(type, t); }
            }
            install(api, StackTraceElement.class, "getClassName", new Class<?>[0],
                    new HookApi.Callback() {
                        @Override public void after(HookApi.HookParam p) {
                            if (enabled && !bypassed() && p.throwable() == null
                                    && hiddenStackClass((String) p.result()) && !internalCaller()) {
                                p.setResult("android.os.Handler");
                            }
                        }
                    });
            for (String name : new String[]{"getMethodName", "getFileName", "toString"}) {
                final String replacement = name.equals("getMethodName") ? "dispatchMessage"
                        : name.equals("getFileName") ? "Handler.java"
                        : "android.os.Handler.dispatchMessage(Handler.java)";
                install(api, StackTraceElement.class, name, new Class<?>[0], new HookApi.Callback() {
                    @Override public void after(HookApi.HookParam p) {
                        if (enabled && !bypassed() && p.throwable() == null
                                && hiddenFrame(p.thisObject()) && !internalCaller()) {
                            p.setResult(name.equals("toString") ? new StackTraceElement(
                                    "android.os.Handler", "dispatchMessage", "Handler.java",
                                    ((StackTraceElement) p.thisObject()).getLineNumber()).toString() : replacement);
                        }
                    }
                });
            }
            install(api, ClassLoader.class, "loadClass", new Class<?>[]{String.class}, classLookup());
            install(api, ClassLoader.class, "loadClass", new Class<?>[]{String.class, boolean.class},
                    classLookup());
            // Do not hook Method.getModifiers on libxposed. That API calls the
            // target's modifiers while installing a hooker; once this hook is
            // installed, the installer re-enters the same dispatch chain and a
            // 512-frame stack overflow kills every scoped process, even with
            // every callback bypassed. The classic backend does not use this
            // reflective install path, so keep the cosmetic native-bit view
            // there; hiding a synthetic flag is never worth an app crash.
            if (Framework.backend() == Framework.Backend.CLASSIC) {
                install(api, Method.class, "getModifiers", new Class<?>[0], new HookApi.Callback() {
                    @Override public void after(HookApi.HookParam p) {
                        if (!enabled || bypassed() || p.throwable() != null) return;
                        Method method = (Method) p.thisObject();
                        // Preserve genuine JNI methods. Only methods we installed
                        // hooks on have the framework's synthetic native bit.
                        if (HookVisibility.maskNative(method) && !internalCaller()) {
                            p.setResult(((Integer) p.result()) & ~Modifier.NATIVE);
                        }
                    }
                });
            }
            install(api, Class.class, "forName",
                    new Class<?>[]{String.class, boolean.class, ClassLoader.class}, classForName());
            install(api, ClassLoader.class, "findLoadedClass", new Class<?>[]{String.class},
                    new HookApi.Callback() {
                        @Override public void before(HookApi.HookParam p) {
                            if (!enabled || bypassed() || p.args().length == 0
                                    || !hiddenLookupName((String) p.args()[0])
                                    || moduleLoader((ClassLoader) p.thisObject())
                                    || frameworkCaller()
                                    || !ScopeConcealment.externalCaller()) return;
                            p.setResult(null);
                        }
                    });
            for (String name : new String[]{"getResource", "getResources", "getResourceAsStream"}) {
                install(api, ClassLoader.class, name, new Class<?>[]{String.class},
                        new HookApi.Callback() {
                            @Override public void before(HookApi.HookParam p) {
                                if (!enabled || bypassed() || p.args().length == 0
                                        || !moduleResource(p.args()[0])
                                        || moduleLoader((ClassLoader) p.thisObject())
                                        || frameworkCaller()
                                        || !ScopeConcealment.externalCaller()) return;
                                p.setResult(name.equals("getResources")
                                        ? java.util.Collections.emptyEnumeration() : null);
                            }
                        });
            }
            install(api, Thread.class, "getName", new Class<?>[0], new HookApi.Callback() {
                @Override public void after(HookApi.HookParam p) {
                    if (!enabled || bypassed() || p.throwable() != null
                            || !(p.result() instanceof String)
                            || !hiddenThreadName((String) p.result())
                            || !ScopeConcealment.externalCaller()) return;
                    Object self = p.thisObject();
                    p.setResult(self instanceof Thread
                            ? "Thread-" + ((Thread) self).getId() : "Thread");
                }
            });
            install(api, Thread.class, "getAllStackTraces", new Class<?>[0],
                    new HookApi.Callback() {
                        @Override public void after(HookApi.HookParam p) {
                            if (!enabled || bypassed() || p.throwable() != null
                                    || !(p.result() instanceof java.util.Map<?, ?>)
                                    || !ScopeConcealment.externalCaller()) return;
                            java.util.Map<?, ?> original = (java.util.Map<?, ?>) p.result();
                            java.util.LinkedHashMap<Object, Object> copy =
                                    new java.util.LinkedHashMap<>(original.size());
                            boolean changed = false;
                            for (java.util.Map.Entry<?, ?> entry : original.entrySet()) {
                                Object thread = entry.getKey();
                                if (!(thread instanceof Thread)
                                        || hiddenThreadName(internalName((Thread) thread))) {
                                    changed = true;
                                    continue;
                                }
                                Object value = entry.getValue();
                                Object filtered = value instanceof StackTraceElement[]
                                        ? filterTrace((StackTraceElement[]) value) : value;
                                copy.put(thread, filtered);
                                if (filtered != value) changed = true;
                            }
                            if (changed) p.setResult(copy);
                        }
                    });
            for (Class<?> owner : new Class<?>[]{Thread.class, Throwable.class}) {
                install(api, owner, "getStackTrace", new Class<?>[0], new HookApi.Callback() {
                    @Override public void after(HookApi.HookParam p) {
                        if (!enabled || bypassed() || p.throwable() != null
                                || !(p.result() instanceof StackTraceElement[])
                                || !ScopeConcealment.externalCaller()) return;
                        p.setResult(filterTrace((StackTraceElement[]) p.result()));
                    }
                });
            }
            // Environment and property views used to be the extended policy only.
            // They are read-only copies, and a hardened app checks Magisk/LSPosed
            // markers before its first screen, so they run with base concealment.
            install(api, System.class, "getenv", new Class<?>[]{String.class}, EnvironmentViews.ENV);
            install(api, System.class, "getenv", new Class<?>[0], EnvironmentViews.ENV);
            install(api, System.class, "getProperty", new Class<?>[]{String.class},
                    EnvironmentViews.PROPERTY);
            install(api, System.class, "getProperty", new Class<?>[]{String.class, String.class},
                    EnvironmentViews.PROPERTY);
            Logx.i("scope concealment installed (" + failures + " failed hooks)");
        } finally {
            leaveBypass(bypass);
            enabled = active;
        }
    }

    private static HookApi.Callback classLookup() {
        return new HookApi.Callback() {
            @Override public void before(HookApi.HookParam p) {
                if (enabled && !bypassed() && p.args().length > 0
                        && hiddenLookupName((String) p.args()[0])
                        && !moduleLoader((ClassLoader) p.thisObject())
                        && !frameworkCaller() && !internalCaller()) {
                    // Replacing the requested name could accidentally load a real
                    // class. ClassNotFoundException preserves loadClass's contract.
                    p.setThrowable(new ClassNotFoundException((String) p.args()[0]));
                }
            }
        };
    }

    private static HookApi.Callback classForName() {
        return new HookApi.Callback() {
            @Override public void before(HookApi.HookParam p) {
                if (!enabled || bypassed() || p.args().length < 3
                        || !(p.args()[0] instanceof String)
                        || !hiddenClass((String) p.args()[0])) return;
                Object loader = p.args()[2];
                if (loader instanceof ClassLoader && moduleLoader((ClassLoader) loader)) return;
                if (frameworkCaller() || !ScopeConcealment.externalCaller()) return;
                p.setThrowable(new ClassNotFoundException((String) p.args()[0]));
            }
        };
    }

    /** {@code /dev/posedmcp/Foo.class} style resource names for our own packages. */
    private static boolean moduleResource(Object value) {
        if (!(value instanceof String)) return false;
        String name = (String) value;
        if (!name.endsWith(".class")) return false;
        if (name.startsWith("/")) name = name.substring(1);
        return hiddenLookupName(name.substring(0, name.length() - 6).replace('/', '.'));
    }

    /** The thread's real name, read without tripping our own getName hook. */
    private static String internalName(Thread thread) {
        return internalView(thread::getName);
    }

    /** Whether the base (non-extended) read views are active. */
    static boolean viewsEnabled() {
        return enabled;
    }

    private static boolean internalCaller() {
        if (bypassed()) return true;
        int bypass = enterBypass();
        try {
            for (StackTraceElement frame : new Throwable().getStackTrace()) {
                String name = frame.getClassName();
                if (name.equals(ScopeConcealment.class.getName())
                        || name.startsWith(ScopeConcealment.class.getName() + "$")
                        || name.startsWith("dev.posedmcp.xposed.PackageConcealment")
                        || name.startsWith("dev.posedmcp.xposed.PackageListFilter")
                        || name.startsWith("dev.posedmcp.xposed.DexPathConcealment")
                        || name.startsWith("dev.posedmcp.xposed.ExtendedConcealment")
                        || name.startsWith("dev.posedmcp.xposed.EnvironmentViews")
                        || name.startsWith("dev.posedmcp.xposed.FrameworkFileConcealment")) continue;
                // Framework adapters are on every call; find the actual caller.
                if (name.startsWith("dev.posedmcp.xposed.XposedHookApi")
                        || name.startsWith("dev.posedmcp.xposed.LibXposedHookApi")
                        || name.startsWith("de.robv.android.xposed.")
                        || name.startsWith("org.lsposed.") || name.startsWith("io.github.libxposed.")
                        || name.startsWith("java.") || name.startsWith("dalvik.")
                        || name.startsWith("android.") || name.startsWith("com.android.internal.")) continue;
                return name.startsWith("dev.posedmcp.");
            }
            return false;
        } finally { leaveBypass(bypass); }
    }

    /**
     * Whether this class lookup is part of framework or module loading.
     *
     * <p>Different question from {@link #internalCaller()}: that one asks who
     * the outermost interesting caller is, and deliberately looks past the
     * framework to find it. For a lookup we cannot afford to look past: the
     * framework may be loading one of our own classes lazily, and answering
     * "not found" to that is a fatal linkage error in the host app. So any
     * framework or module frame on the stack makes this a no-op.
     */
    private static boolean frameworkCaller() {
        if (bypassed()) return true;
        int bypass = enterBypass();
        try {
            for (StackTraceElement frame : new Throwable().getStackTrace()) {
                String name = frame.getClassName();
                if (name.startsWith("de.robv.android.xposed.")
                        || name.startsWith("org.lsposed.")
                        || name.startsWith("io.github.libxposed.")) {
                    return true;
                }
            }
            return false;
        } finally { leaveBypass(bypass); }
    }

    private static void install(HookApi api, Class<?> type, String name, Class<?>[] params,
            HookApi.Callback callback) {
        try {
            Method method = type.getDeclaredMethod(name, params);
            keep(api.hook(method, callback), type.getName() + "#" + name);
        } catch (Throwable t) { failed(type.getName() + "#" + name, t); }
    }

    private static void keep(HookApi.Unhook handle, String subject) {
        if (handle == null || !handle.isActive()) {
            failed(subject, new IllegalStateException("hook backend declined installation"));
        } else HANDLES.add(handle);
    }

    private static void failed(String subject, Throwable t) {
        failures++;
        Logx.w("scope concealment: " + subject + " failed: " + t);
    }

    static synchronized JSONObject status() {
        JSONObject out = new JSONObject();
        try { out.put("enabled", enabled).put("installed", installed)
                .put("failed", failures).put("registered", HANDLES.size()); }
        catch (Exception ignored) {}
        return out;
    }
}
