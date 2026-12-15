package dev.posedmcp.xposed;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dalvik.system.InMemoryDexClassLoader;
import de.robv.android.xposed.XposedHelpers;
import dev.posedmcp.Logx;
import dev.posedmcp.ipc.BridgeClient;
import dev.posedmcp.ipc.BridgeAuth;
import dev.posedmcp.ipc.Wire;
import dev.posedmcp.plugin.HookApi;
import dev.posedmcp.plugin.PluginContext;
import dev.posedmcp.plugin.PluginEntry;
import dev.posedmcp.state.HookMirror;
import dev.posedmcp.state.SavedHook;

/**
 * Lives inside each scoped application's process.
 *
 * <p>It does two things: keeps a bridge connection open so the app process can
 * be reached, and loads plugins into itself on request. Plugins arrive as DEX
 * bytes over that connection and are handed to an {@link InMemoryDexClassLoader},
 * so nothing has to be written to disk - which matters because the target app's
 * data directory is not writable by the module and pushing files would require
 * a confirmed root shell for every injection.
 */
public final class AppHost {

    private static final Map<String, Loaded> LOADED = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean INSTALLED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** Guards the one arming from the library that is worth doing. */
    private static final java.util.concurrent.atomic.AtomicBoolean ARMED_FROM_LIBRARY =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static volatile BridgeClient client;
    private static final Object BOOTSTRAP_LOCK = new Object();
    /** What the framework said this package is, before an Application exists. */
    private static volatile Boolean declaredSystemApp;
    /** The package this host was installed into, for contexts without an Application. */
    private static volatile String hostPackage = "";
    /** The library that arrived with the credentials, waiting for a Context. */
    private static volatile String pendingLibrary;

    private AppHost() {
    }

    private static final class Loaded {
        final String className;
        final Class<?> clazz;
        final Object instance;
        /** Non-null when the plugin implements {@link PluginEntry}. */
        final PluginEntry entry;
        final PluginContextImpl context;

        Loaded(String className, Class<?> clazz, Object instance, PluginEntry entry,
                PluginContextImpl context) {
            this.className = className;
            this.clazz = clazz;
            this.instance = instance;
            this.entry = entry;
            this.context = context;
        }
    }

    /**
     * Called from {@code handleLoadPackage} for every non-system scoped package.
     *
     * <p>The network bridge is asynchronous. Kept hooks get a bounded early
     * Binder lookup at Application.attach, before app startup code can use them.
     */
    public static void install(String packageName, ClassLoader appClassLoader) {
        install(packageName, appClassLoader, null);
    }

    public static void install(String packageName, ClassLoader appClassLoader,
            android.content.pm.ApplicationInfo applicationInfo) {
        if ("dev.posedmcp".equals(packageName)) return;
        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }
        hostPackage = packageName;
        dev.posedmcp.HiddenApi.exempt();
        if (applicationInfo != null) {
            declaredSystemApp = (applicationInfo.flags
                    & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
        }
        BridgeAuth.setOnResolved(values -> {
            synchronized (BOOTSTRAP_LOCK) {
                NativeRuntime.setModuleApk(values.get("module_apk"));
                configureBuiltins(packageName, appClassLoader, values.get(
                        dev.posedmcp.state.RuntimePolicy.KEY));
                String blob = values.get(HookMirror.KEY);
                if (blob != null) pendingLibrary = blob;
                maybeArmFromLibrary(packageName, appClassLoader);
            }
        });
        // Framework preferences do not need an application Context or visibility
        // of the module package, so they are tried first and need no hook at all.
        BridgeAuth.resolveFramework();
        // The old path hooked Application.attach to get a Context early. That put
        // one visible hook into every scoped process before the app had even
        // started, and hardened apps (ijiami and friends) treat an unexpected
        // hook as tampering and kill the process before its first screen. A short
        // poll achieves the same bounded lookup without touching the application.
        Thread bootstrap = new Thread(() -> bootstrapEarly(packageName, appClassLoader),
                "posedmcp-bootstrap-" + packageName);
        bootstrap.setDaemon(true);
        bootstrap.start();
        Thread t = new Thread(() -> installBlocking(packageName, appClassLoader),
                "posedmcp-apphost-" + packageName);
        t.setDaemon(true);
        t.start();
    }

    /**
     * Waits for the Application without hooking it, then resolves credentials.
     *
     * <p>Bounded on purpose: if the app never exposes an Application (or the
     * framework's snapshot already answered), the ordinary bridge connection
     * still arms hooks a few milliseconds later. A missed early lookup is a
     * delay, not a failure.
     */
    private static void bootstrapEarly(String packageName, ClassLoader appClassLoader) {
        long deadline = SystemClock.elapsedRealtime() + 1_500L;
        while (SystemClock.elapsedRealtime() < deadline) {
            Context base = currentApplication();
            if (base != null) {
                BridgeAuth.resolveEarly(base);
                synchronized (BOOTSTRAP_LOCK) {
                    maybeArmFromLibrary(packageName, appClassLoader);
                }
                return;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        Logx.i("no Application context within 1500ms in " + packageName
                + "; the bridge will arm hooks when it connects");
    }

    /**
     * Arms the mirrored library once a Context exists.
     *
     * <p>A Lua hook can ask for {@code app.context()}; running it before the
     * Application exists would fail that hook and then mark the library as
     * armed, so the retry from the bridge would never happen. Instead the blob
     * waits here until the bootstrap thread has an Application, or until the
     * ordinary bridge push delivers it again.
     */
    private static void maybeArmFromLibrary(String packageName, ClassLoader appClassLoader) {
        String blob = pendingLibrary;
        if (blob == null || currentApplication() == null) {
            return;
        }
        if (ARMED_FROM_LIBRARY.compareAndSet(false, true)) {
            armFromLibrary(packageName, appClassLoader, blob);
        }
    }

    private static void installBlocking(String packageName, ClassLoader appClassLoader) {
        try {
            dev.posedmcp.HiddenApi.exempt();
            // The hooks are armed the instant the app hands the library over,
            // which is the earliest that is possible: nothing can be read before
            // the service answers, and the service answers as soon as this
            // process has an Application - well before the app has finished
            // starting and opened a socket. Registered before the client is
            // built, so the first lookup that carries the library arms them.
            BridgeClient bridge = new BridgeClient(Wire.ROLE_APP, packageName,
                    BridgeAuth.bridgePort());
            bridge.registerHandler("load_plugin", args -> loadPlugin(packageName, appClassLoader, args));
            bridge.registerHandler("invoke_plugin",
                    args -> invokePlugin(packageName, appClassLoader, args));
            bridge.registerHandler("list_plugins", args -> listPlugins());
            bridge.registerHandler("unload_plugin", args -> unloadPlugin(args));
            bridge.registerHandler("deploy_load_native", args -> NativeLibraryLoader.load(packageName, args));
            bridge.registerHandler("deploy_read_memory", args -> NativeMemoryOps.read(packageName, args));
            bridge.registerHandler("deploy_patch_memory", args -> NativeMemoryOps.patch(packageName, args));
            // Runtime observation and alteration: the dynamic half of static
            // analysis. No plugin DEX involved - the module installs the hook
            // directly, so an agent can go from a smali listing to changing what
            // a method does without compiling anything.
            bridge.registerHandler("hook_method", args -> HookRegistry.install(
                    args.optString("class", ""),
                    args.optString("method", ""),
                    args.optString("params", ""),
                    args.optInt("max_records", 200),
                    args,
                    appClassLoader));
            bridge.registerHandler("hook_records", args -> HookRegistry.records(
                    args.optString("subject", ""), args.optInt("limit", 100)));
            bridge.registerHandler("hook_clear", args -> HookRegistry.clear(
                    args.optString("subject", "")));
            bridge.registerHandler("special_hook_clear", args -> HookRegistry.clear(
                    args.optString("subject", ""), args.getString("special")));
            // The other half of injection: make a call as the application, with
            // its class loader and its privileges, so private and unexported
            // methods are reachable without a plugin DEX.
            bridge.registerHandler("invoke_method", args -> MethodInvoker.invoke(
                    args.optString("class", ""),
                    args.optString("method", ""),
                    args.optString("params", ""),
                    args.optJSONArray("args"),
                    args.optString("instance_class", ""),
                    args.optString("instance_field", ""),
                    args.optString("instance_method", ""),
                    appClassLoader));
            // Logic, rather than a single call. The interpreter is part of this
            // module, so it is already here in the target process - nothing is
            // compiled and nothing is pushed over the bridge.
            bridge.registerHandler("special_hook", args -> LuaRuntime.exec(
                    packageName, appClassLoader, currentApplication(), args.getString("source"),
                    LuaRuntime.DEFAULT_MAX_INSTRUCTIONS, args.getString("special")));
            bridge.registerHandler("lua_exec", args -> {
                // Only the app it belongs to knows where the module APK is, and
                // only the module needs it - to load its own native library from
                // inside someone else's process.
                NativeRuntime.setModuleApk(args.optString("module_apk", ""));
                return LuaRuntime.exec(
                        packageName,
                        appClassLoader,
                        currentApplication(),
                        args.optString("source", ""),
                        args.optLong("max_instructions", LuaRuntime.DEFAULT_MAX_INSTRUCTIONS));
            });
            bridge.registerHandler("lua_clean_exec", args -> {
                NativeRuntime.setModuleApk(args.optString("module_apk", ""));
                return HookRegistry.callBypassed(() -> LuaRuntime.exec(
                        packageName,
                        appClassLoader,
                        currentApplication(),
                        args.optString("source", ""),
                        args.optLong("max_instructions", LuaRuntime.DEFAULT_MAX_INSTRUCTIONS)));
            });
            // The probe's in-process half: threads read from inside the process,
            // which is the one stack source that works where SIGQUIT is
            // swallowed. Asked for by the app in the moment before it freezes
            // this process - a frozen process answers nothing.
            bridge.registerHandler("probe_snapshot", args -> ProbeOps.threadSnapshot());
            bridge.registerHandler("diagnostics", args -> new JSONObject()
                    .put("framework", Framework.describe()).put("log", Logx.recent())
                    .put("builtins", builtinStatus()).put("adDns", AdDnsPolicy.status()));
            bridge.registerHandler("ping", args -> new JSONObject().put("pong", true)
                    .put("moduleVersion", dev.posedmcp.BuildConfig.VERSION_NAME)
                    // Which hook framework loaded us, and therefore which HookApi
                    // every hook in this process is built on. Read here rather
                    // than in the app process on purpose: this class runs inside
                    // the injected process, where the framework's own classes
                    // exist. The app process has neither API on its classpath, so
                    // asking it would mean loading classes that are not there.
                    .put("framework", Framework.describe())
                    .put("hooks", HookRegistry.snapshot().size())
                    .put("builtins", builtinStatus())
                    .put("adDns", AdDnsPolicy.status()));
            bridge.start();
            client = bridge;
            // Records are pushed out as they are made rather than read back on
            // demand: this app may be reclaimed seconds from now, and a record
            // that only exists inside it is a record nobody will ever see.
            HookRegistry.setRecordSink(
                    new RecordFeed("posedmcp-hook-feed-" + packageName,
                            record -> emit(Wire.HOOK_RECORD_EVENT, record)));
        } catch (Throwable t) {
            Logx.e("AppHost.install failed for " + packageName, t);
        }
    }

    private static void configureBuiltins(String pkg, ClassLoader loader, String raw) {
        // Legacy credential mirrors carry no policy. They must not reset a
        // policy already obtained from the bootstrap snapshot during attach.
        if (raw == null) return;
        // Do not alter system apps or framework processes. The ordinary bridge
        // and explicit user hooks still work in those scopes. Without the old
        // attach hook the Application may still be null here, so the framework's
        // declaration and this process's uid are the fallback answer.
        Boolean declared = declaredSystemApp;
        if (declared != null && declared) return;
        Context context = currentApplication();
        if (context != null && (context.getApplicationInfo().flags
                & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) return;
        if (context == null && android.os.Process.myUid() % 100000 < 10000) return;
        try {
            JSONObject policy = new JSONObject(raw);
            boolean conceal = policy.optBoolean("concealment", true);
            ScopeConcealment.configure(loader, conceal, pkg);
            boolean extended = conceal && policy.optBoolean("concealment_extended", false)
                    && dev.posedmcp.state.PackageTargets.includes(policy.optJSONArray("concealment_extended_packages"), pkg);
            ExtendedConcealment.configure(loader, extended);
            DexPathConcealment.configure(loader, conceal);
            FrameworkFileConcealment.configure(loader, conceal);
            PackageConcealment.configure(loader, conceal, pkg);
            // Global libc trampolines can conflict with an app's native loader/protector.
            // Keep the Java policies usable without installing these experimental hooks.
            NativeFileConcealment.configure(conceal
                    && policy.optBoolean("concealment_native_files", false), pkg);
            NativeMountConcealment.configure(extended && policy.optBoolean("concealment_native_mount", false), pkg);
            AdDnsPolicy.configure(policy);
        } catch (Throwable t) {
            Logx.w("built-in scope policy failed for " + pkg + ": " + t);
        }
    }

    private static JSONObject builtinStatus() throws org.json.JSONException {
        return ScopeConcealment.status().put("packages", PackageConcealment.status())
                .put("extended", ExtendedConcealment.status())
                .put("dexPaths", DexPathConcealment.status())
                .put("frameworkFiles", FrameworkFileConcealment.status())
                .put("nativeMount", NativeMountConcealment.status())
                .put("files", NativeFileConcealment.status());
    }

    public static void emit(String type, JSONObject data) {
        BridgeClient bridge = client;
        if (bridge != null) {
            bridge.emit(type, data);
        }
    }

    // ---- arming without the app -------------------------------------------

    /**
     * Arms this package's kept hooks, from the library that arrives with the
     * bridge credentials.
     *
     * <p>The definitions are the same ones the app would push over the bridge,
     * and the two calls below are the same ones its bridge handlers make - a Lua
     * hook is a script that registers itself, and a rule hook is data. What
     * changes is only when: here, as soon as the app has answered at all,
     * rather than after it has started, opened a listening socket, accepted a
     * connection and been asked. Between the two sits the connection, which is
     * the part that has been measured taking thirty-five seconds while a target
     * ran unhooked and showed what the hook was for.
     *
     * <p>Failing is not fatal and not silent. The app pushes the same library
     * into every process that connects, so a hook missed here still arrives -
     * later, which is the whole thing this is for, but not never.
     */
    private static void armFromLibrary(String packageName, ClassLoader appClassLoader, String blob) {
        List<JSONObject> hooks;
        try {
            hooks = HookMirror.forPackage(blob, packageName);
        } catch (Throwable t) {
            Logx.w("could not read the hook library for " + packageName + ": " + t);
            return;
        }
        if (hooks.isEmpty()) {
            return;
        }
        long started = System.currentTimeMillis();
        int armed = 0;
        for (JSONObject hook : hooks) {
            try {
                armOne(hook, packageName, appClassLoader);
                armed++;
            } catch (Throwable t) {
                Logx.w("could not arm " + hook.optString("className") + "#"
                        + hook.optString("methodName") + " from the library: " + t);
            }
        }
        Logx.i("armed " + armed + "/" + hooks.size() + " hook(s) from the library in "
                + (System.currentTimeMillis() - started) + "ms");
    }

    /** One mirrored definition, through the same calls the bridge handlers use. */
    private static void armOne(JSONObject hook, String packageName, ClassLoader appClassLoader)
            throws Exception {
        if (SavedHook.BODY_LUA.equals(hook.optString("body", SavedHook.BODY_RULE))) {
            LuaRuntime.exec(packageName, appClassLoader, currentApplication(),
                    hook.optString("source", ""), LuaRuntime.DEFAULT_MAX_INSTRUCTIONS,
                    hook.optString("special", ""));
            return;
        }
        JSONObject spec = new JSONObject(hook.optString("spec", "{}"));
        HookRegistry.install(
                spec.optString("class", ""),
                spec.optString("method", ""),
                spec.optString("params", ""),
                spec.optInt("max_records", 200),
                spec,
                appClassLoader);
    }

    /**
     * The target application's own Context, or {@code null} while it is still
     * starting.
     *
     * <p>Asked of the platform first, and of the hook framework second. The
     * framework route is the obvious one - it is what the API is for - but it is
     * also the one that varies: on Vector, which loads classic modules through a
     * compatibility bridge, {@code AndroidAppHelper.currentApplication()}
     * returns null, so every script that needed a Context found nil here. The
     * platform route has no such dependency: the Application is a public object
     * that {@code ActivityThread} has been willing to hand out since forever.
     * Measured working under both frameworks.
     *
     * <p>No caching. It is null before the Application exists, and the module is
     * often loaded before that; a cached null would be permanent.
     */
    static Context currentApplication() {
        Context context = applicationFromActivityThread();
        if (context != null) return context;
        context = applicationFromAppGlobals();
        if (context != null) return context;
        context = applicationFromAppHelper();
        if (context != null) return context;
        return applicationFromSystemPackageContext();
    }

    /** The Application straight out of the platform's own activity thread. */
    private static Context applicationFromActivityThread() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            if (thread == null) {
                return null;
            }
            Object application = thread.getClass().getMethod("getApplication").invoke(thread);
            return application instanceof Context ? (Context) application : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * AppGlobals' initial Application. A process created from a sub-process
     * entry (or one whose ActivityThread has not bound an Application yet) can
     * still have it populated where {@code ActivityThread.getApplication()}
     * returns null.
     */
    private static Context applicationFromAppGlobals() {
        try {
            Object app = Class.forName("android.app.AppGlobals")
                    .getDeclaredMethod("getInitialApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * A Context for this application built from the system Context.
     *
     * <p>Some app sub-processes never get a normal Application object - the
     * agent found {@code getApplication()} nil there while the app's own
     * runtime was reachable only through an instance accessor. A package
     * Context from the system Context still gives scripts the app's package
     * name, data dirs, resources and system services, which is what
     * {@code app.context()} is for. No code loading: the app has its own
     * class loader already.
     */
    private static Context applicationFromSystemPackageContext() {
        String pkg = hostPackage;
        if (pkg == null || pkg.isEmpty()) return null;
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Context system = null;
            for (String method : new String[]{"getSystemContext", "getSystemUiContext"}) {
                try {
                    Object candidate = thread.getClass().getMethod(method).invoke(thread);
                    if (candidate instanceof Context) {
                        system = (Context) candidate;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (system == null) return null;
            return system.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The framework's helper, for frameworks where it works. */
    private static Context applicationFromAppHelper() {
        try {
            return (Context) XposedHelpers.callStaticMethod(
                    Class.forName("android.app.AndroidAppHelper"), "currentApplication");
        } catch (Throwable t) {
            return null;
        }
    }

    // ---- ops --------------------------------------------------------------

    private static JSONObject loadPlugin(String packageName, ClassLoader appClassLoader,
            JSONObject args) throws Exception {
        String className = args.optString("class_name", "");
        String base64 = args.optString("dex_base64", "");
        if (className.isEmpty() || base64.isEmpty()) {
            throw new IllegalArgumentException("class_name and dex_base64 are required");
        }

        byte[] dex;
        try {
            dex = android.util.Base64.decode(base64, android.util.Base64.DEFAULT);
        } catch (Throwable t) {
            throw new IllegalArgumentException("dex_base64 is not valid base64");
        }
        if (dex.length < 8 || dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x') {
            throw new IllegalArgumentException("payload is not a DEX file");
        }

        // Parent is this module's loader, so a plugin can reference
        // dev.posedmcp.plugin.* without recompiling it into its own DEX.
        ClassLoader dexLoader = new InMemoryDexClassLoader(ByteBuffer.wrap(dex),
                AppHost.class.getClassLoader());

        Class<?> clazz = Class.forName(className, true, dexLoader);
        Object instance = clazz.getDeclaredConstructor().newInstance();

        PluginContextImpl context = new PluginContextImpl(packageName, appClassLoader, dexLoader);
        PluginEntry entry = instance instanceof PluginEntry ? (PluginEntry) instance : null;

        try {
            if (entry != null) {
                entry.onLoad(context);
            } else {
                invokeReflectively(instance, clazz, "onLoad",
                        new Class<?>[]{PluginContext.class}, new Object[]{context});
            }
        } catch (Throwable t) {
            throw new IllegalStateException("plugin onLoad() threw: " + t, t);
        }

        Loaded previous = LOADED.put(className,
                new Loaded(className, clazz, instance, entry, context));
        if (previous != null) {
            unloadQuietly(previous);
        }

        emit("plugin.loaded", new JSONObject()
                .put("package", packageName)
                .put("class", className)
                .put("dexBytes", dex.length));

        JSONObject out = new JSONObject();
        out.put("loaded", true);
        out.put("class", className);
        out.put("dexBytes", dex.length);
        out.put("api", entry != null ? "PluginEntry" : "reflection");
        return out;
    }

    private static JSONObject invokePlugin(String packageName, ClassLoader appClassLoader,
            JSONObject args) throws Exception {
        String className = args.optString("class_name", "");
        String method = args.optString("method", "");
        String argsJson = args.optString("args_json", "[]");

        Loaded loaded = LOADED.get(className);
        if (loaded == null) {
            throw new IllegalStateException("plugin '" + className + "' is not loaded in "
                    + packageName + "; call plugin_load first");
        }

        Object result;
        if (loaded.entry != null) {
            result = loaded.entry.invoke(method, argsJson);
        } else {
            result = invokeReflectively(loaded.instance, loaded.clazz, method,
                    new Class<?>[]{String.class, String.class}, new Object[]{method, argsJson});
        }

        JSONObject out = new JSONObject();
        out.put("class", className);
        out.put("method", method);
        out.put("result", result == null ? JSONObject.NULL : String.valueOf(result));
        return out;
    }

    private static JSONObject listPlugins() throws Exception {
        JSONArray array = new JSONArray();
        for (Loaded loaded : LOADED.values()) {
            JSONObject o = new JSONObject();
            o.put("class", loaded.className);
            o.put("api", loaded.entry != null ? "PluginEntry" : "reflection");
            array.put(o);
        }
        JSONObject out = new JSONObject();
        out.put("plugins", array);
        return out;
    }

    private static JSONObject unloadPlugin(JSONObject args) throws Exception {
        String className = args.optString("class_name", "");
        Loaded removed = LOADED.remove(className);
        if (removed != null) {
            unloadQuietly(removed);
        }
        JSONObject out = new JSONObject();
        out.put("unloaded", removed != null);
        return out;
    }

    private static void unloadQuietly(Loaded loaded) {
        try {
            if (loaded.entry != null) {
                loaded.entry.onUnload();
            }
        } catch (Throwable t) {
            Logx.w("plugin onUnload threw: " + t);
        }
    }

    private static Object invokeReflectively(Object instance, Class<?> clazz, String method,
            Class<?>[] parameterTypes, Object[] arguments) throws Exception {
        try {
            Method m = clazz.getMethod(method, parameterTypes);
            m.setAccessible(true);
            return m.invoke(instance, arguments);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("plugin '" + clazz.getName()
                    + "' has no method " + method + " with the expected signature");
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("plugin " + method + "() threw: " + cause, cause);
        }
    }

    /** The context handed to plugins. */
    private static final class PluginContextImpl implements PluginContext {
        private final String packageName;
        private final ClassLoader appClassLoader;
        private final ClassLoader pluginClassLoader;
        private final HookApi hooks;

        PluginContextImpl(String packageName, ClassLoader appClassLoader,
                ClassLoader pluginClassLoader) {
            this.packageName = packageName;
            this.appClassLoader = appClassLoader;
            this.pluginClassLoader = pluginClassLoader;
            this.hooks = new XposedHookApi(appClassLoader);
        }

        @Override
        public String packageName() {
            return packageName;
        }

        @Override
        public Context appContext() {
            return currentApplication();
        }

        @Override
        public ClassLoader appClassLoader() {
            return appClassLoader;
        }

        @Override
        public ClassLoader pluginClassLoader() {
            return pluginClassLoader;
        }

        @Override
        public void log(String message) {
            Logx.i("[" + packageName + "] " + message);
        }

        @Override
        public HookApi hooks() {
            return hooks;
        }
    }
}
