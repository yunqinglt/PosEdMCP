package dev.posedmcp.xposed;

import dev.posedmcp.plugin.HookApi;
import dev.posedmcp.state.HookMirror;
import dev.posedmcp.state.SavedHook;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.luaj.vm2.*;
import org.luaj.vm2.lib.*;
import org.luaj.vm2.lib.jse.JsePlatform;

/** Plain JVM behavioral regression against production HookRegistry and shipped Lua. */
public final class HooksRegression {
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    static final class FakeHooks implements HookApi {
        final List<Callback> callbacks = new java.util.concurrent.CopyOnWriteArrayList<>();
        final Map<String, Callback> byName = new java.util.concurrent.ConcurrentHashMap<>();
        public Unhook hookAllMethods(String c, String m, Callback cb) {
            callbacks.add(cb);
            byName.put(c + "#" + m, cb);
            return () -> { callbacks.remove(cb); byName.remove(c + "#" + m, cb); };
        }
        public Unhook hookMethod(String c, String m, Class<?>[] p, Callback cb) { return hookAllMethods(c,m,cb); }
        public Unhook hookAllConstructors(String c, Callback cb) { throw new UnsupportedOperationException(); }
        public Unhook hook(Member m, Callback cb) { throw new UnsupportedOperationException(); }
        public Unhook hook(Constructor<?> c, Callback cb) { throw new UnsupportedOperationException(); }
        public Method findMethod(Class<?> c, String n, Class<?>... p) { return null; }
    }
    static final class Param implements HookApi.HookParam {
        Object value; final Object[] arguments;
        Param(String arg) { arguments = new Object[]{arg}; }
        public Object thisObject() { return null; }
        public Object[] args() { return arguments; }
        public void setResult(Object r) { value=r; }
        public Object result() { return value; }
        public void setObjectField(String n,Object v) { throw new UnsupportedOperationException(); }
        public Object getObjectField(String n) { return null; }
        public Throwable throwable() { return null; }
    }
    static void install(String owner) throws Exception {
        HookRegistry.installCustom("test.AMS","forceStopPackage","",20,(p,after,target) -> {
            if (!after && owner.equals("deploy_powerkeeper")) { p.setResult("changed"); HookRegistry.markAltered(); }
        },owner,HooksRegression.class.getClassLoader(),owner);
    }
    static void registry() throws Throwable {
        FakeHooks hooks = new FakeHooks();
        Framework.adoptLibXposed(loader -> hooks,"regression");
        install("powerkeeper"); install("deploy_powerkeeper"); install("");
        check(hooks.callbacks.size()==3 && HookRegistry.snapshot().size()==3,"owners must coexist");
        install("deploy_powerkeeper");
        check(hooks.callbacks.size()==3,"reapply must replace only its owner");
        Param outer=new Param("outer"), inner=new Param("inner");
        for (HookApi.Callback c : hooks.callbacks) c.before(outer);
        for (HookApi.Callback c : hooks.callbacks) c.before(inner);
        for (int i=hooks.callbacks.size()-1;i>=0;i--) hooks.callbacks.get(i).after(inner);
        for (int i=hooks.callbacks.size()-1;i>=0;i--) hooks.callbacks.get(i).after(outer);
        JSONArray records=HookRegistry.records("",100).getJSONArray("records");
        check(records.length()==6,"nested calls must keep six independent records");
        Set<String> seen=new HashSet<>();
        for (int i=0;i<records.length();i++) {
            JSONObject r=records.getJSONObject(i);
            check(r.optBoolean("altered")==r.getString("target").endsWith("@special:deploy_powerkeeper"),"altered record belongs to wrong hook");
            seen.add(r.getString("target")+r.getJSONArray("args").getString(0));
        }
        check(seen.size()==6,"nested argument records were mixed");
        HookRegistry.clear("test.AMS");
        check(hooks.callbacks.size()==2,"ordinary clear must preserve specials");
        HookRegistry.clear("test.AMS","deploy_powerkeeper");
        check(hooks.callbacks.size()==1 && HookRegistry.snapshot().keySet().iterator().next().endsWith("@special:powerkeeper"),"pause must preserve original guard");
        install("deploy_powerkeeper");
        HookRegistry.installCustom("test.Hans","isImportantPkg","",20,(p,after,target) -> {},
                "importance",HooksRegression.class.getClassLoader(),"deploy_powerkeeper");
        check(hooks.callbacks.size()==3,"one special owner must support multiple methods");
        HookRegistry.clear("","powerkeeper");
        check(hooks.callbacks.size()==2,"original pause must preserve all Deploy methods");
        install("powerkeeper");
        HookRegistry.clear("","deploy_powerkeeper");
        check(hooks.callbacks.size()==1 && HookRegistry.snapshot().keySet().iterator().next().endsWith("@special:powerkeeper"),
                "special pause must clear all its methods and preserve the original guard");
        HookRegistry.clear("","powerkeeper");
        check(hooks.callbacks.isEmpty(),"cleanup");
        System.out.println("PASS independent owners, reapply, nested records, multi-method pause and ordinary clear");
    }
    static void lua(Path file, boolean hyper, String target) throws Exception {
        Globals globals=JsePlatform.standardGlobals();
        List<LuaValue> captured=new ArrayList<>();
        LuaTable app=new LuaTable();
        app.set("hook",new OneArgFunction(){public LuaValue call(LuaValue spec){captured.add(spec);return NIL;}});
        app.set("log",new OneArgFunction(){public LuaValue call(LuaValue text){return NIL;}});
        app.set("call",new VarArgFunction(){public Varargs invoke(Varargs a){
            check(a.arg(2).tojstring().equals("getPkgName()"),"unexpected ROM accessor");
            return a.arg(1).get("pkgName");
        }});
        globals.set("app",app);
        globals.load(Files.readString(file),file.toString()).call();
        String[] reasons={"OneKeyClean","SwipeUpClean: test","AutoIdleKill", "user request","shell","force-stop", ""};
        String[] packages={target,target+":bootstrap",target+".fixture",target+"evil",
                target.equals("dev.deploy")?"dev.posedmcp":"dev.deploy","example.app"};
        for(String pkg:packages) for(int r=0;r<reasons.length;r++) {
            boolean[] skipped={false}; LuaTable ctx=new LuaTable(), args=new LuaTable();
            args.set(1,pkg); args.set(hyper?4:5,reasons[r]); ctx.set("args",args);
            ctx.set("set_result",new ZeroArgFunction(){public LuaValue call(){skipped[0]=true;return NIL;}});
            captured.get(0).get("before").call(ctx);
            check(skipped[0]==((pkg.equals(target)||pkg.startsWith(target+":")) && (!hyper||r<3)),"script match: "+pkg+" / "+reasons[r]);
        }
        System.out.println("PASS "+file.getFileName()+" (42 package/reason cases)");
        check(captured.size()==(hyper?1:2),"expected ROM hook count");
        if (!hyper) {
            for (String pkg:packages) {
                LuaValue[] result={LuaValue.NIL};
                LuaTable ctx=new LuaTable(), args=new LuaTable(), hans=new LuaTable();
                hans.set("pkgName",pkg); args.set(1,hans); ctx.set("args",args);
                ctx.set("set_result",new OneArgFunction(){public LuaValue call(LuaValue value){result[0]=value;return NIL;}});
                captured.get(1).get("before").call(ctx);
                boolean match=pkg.equals(target)||pkg.startsWith(target+":");
                check(match?result[0]==LuaValue.TRUE:result[0].isnil(),"Hans exemption leaked: "+pkg);
            }
            System.out.println("PASS Hans importance matches "+target+" only (6 cases)");
        }
    }
    static void bypass() throws Throwable {
        FakeHooks hooks = new FakeHooks();
        Framework.adoptLibXposed(loader -> hooks, "regression");
        HookRegistry.installCustom("test.Bypass", "run", "", 20,
                (p, after, target) -> {
                    if (!after) {
                        p.setResult("changed");
                        HookRegistry.markAltered();
                    }
                }, null, HooksRegression.class.getClassLoader(), "");
        HookApi.Callback callback = hooks.callbacks.get(0);
        Param active = new Param("original");
        callback.before(active);
        check("changed".equals(active.value), "hook body must run normally");
        Param clean = new Param("original");
        HookRegistry.callBypassed(() -> {
            try {
                callback.before(clean);
                callback.after(clean);
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
            return null;
        });
        check(clean.value == null, "lua_clean_exec bypass must skip hook body");
        HookRegistry.clear("test.Bypass");
        System.out.println("PASS lua_clean_exec bypass");
    }
    static JSONObject rule(String id, String method, String result) throws Exception {
        JSONObject spec = new JSONObject().put("class", "test.Sync").put("method", method)
                .put("return_value", result);
        return new JSONObject().put("id", id).put("body", "rule")
                .put("className", "test.Sync").put("methodName", method).put("params", "")
                .put("spec", spec.toString());
    }
    static void library() throws Throwable {
        FakeHooks hooks = new FakeHooks();
        Framework.adoptLibXposed(loader -> hooks, "regression");
        HookRegistry.installCustom("test.AdHoc", "ping", "", 20, (p, after, target) -> {},
                "ad hoc", HooksRegression.class.getClassLoader(), "");
        HookRegistry.LibraryInstaller installer = hook -> {
            JSONObject spec = new JSONObject(hook.getString("spec"));
            HookRegistry.install(spec.getString("class"), spec.getString("method"), "",
                    spec.optInt("max_records", 200), spec, HooksRegression.class.getClassLoader());
        };

        JSONObject first = HookRegistry.applyLibrary(100L,
                new JSONArray().put(rule("persisted", "value", "one")), installer);
        check(first.getInt("appliedRevision") == 100 && hooks.byName.containsKey("test.Sync#value"),
                "revisioned library install");
        Param managed = new Param(null);
        hooks.byName.get("test.Sync#value").before(managed);
        check("one".equals(managed.value), "managed rule is active");

        JSONObject equal = HookRegistry.applyLibrary(100L,
                new JSONArray().put(rule("persisted", "value", "two")), installer);
        check(equal.optBoolean("upToDate") && hooks.callbacks.size() == 2,
                "same revision must not reinstall or churn hooks");
        Param unchanged = new Param(null);
        hooks.byName.get("test.Sync#value").before(unchanged);
        check("one".equals(unchanged.value), "same revision must not replace the rule");
        JSONObject stale = HookRegistry.applyLibrary(99L,
                new JSONArray().put(rule("persisted", "value", "old")), installer);
        check(stale.optBoolean("stale")
                        && HookRegistry.snapshot().get("test.Sync#value").contains("one"),
                "older snapshot must not resurrect an older rule");

        HookRegistry.applyLibrary(101L, new JSONArray(), installer);
        check(hooks.callbacks.size() == 1 && HookRegistry.snapshot().size() == 1,
                "newer empty library removes only managed hooks");
        hooks.byName.get("test.AdHoc#ping").before(new Param(null));
        check(hooks.byName.containsKey("test.AdHoc#ping"), "ad-hoc hook survives library reconcile");

        JSONObject failed = HookRegistry.applyLibrary(102L,
                new JSONArray().put(rule("good", "good", "yes")).put(rule("bad", "bad", "no")),
                hook -> {
                    if ("bad".equals(hook.getString("id"))) throw new IllegalStateException("engine refused");
                    installer.install(hook);
                });
        check(failed.getJSONArray("failures").length() == 1
                        && failed.getLong("appliedRevision") == 101L
                        && !hooks.byName.containsKey("test.Sync#good")
                        && hooks.byName.containsKey("test.AdHoc#ping"),
                "failed snapshot rolls back managed prefix and stays retryable");
        JSONObject retry = HookRegistry.applyLibrary(102L,
                new JSONArray().put(rule("good", "good", "yes")), installer);
        check(retry.getLong("appliedRevision") == 102L && hooks.byName.containsKey("test.Sync#good"),
                "same revision retries after a failed transaction");

        HookApi.Callback removed = hooks.byName.get("test.Sync#good");
        HookRegistry.clear("test.Sync");
        Param inFlight = new Param(null);
        removed.before(inFlight);
        check(inFlight.value == null && !hooks.byName.containsKey("test.Sync#good"),
                "cleared callback cannot rewrite an in-flight call");
        JSONObject repaired = HookRegistry.applyLibrary(102L,
                new JSONArray().put(rule("good", "good", "yes")), installer);
        check(!repaired.optBoolean("upToDate") && hooks.byName.containsKey("test.Sync#good"),
                "equal revision repairs a managed hook lost to an ad-hoc clear");
        HookRegistry.clear("test.Sync");

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            final int worker = t;
            futures.add(pool.submit(() -> {
                for (int i = 0; i < 150; i++) {
                    try {
                        if ((i + worker) % 3 == 0) HookRegistry.clear("test.Race");
                        else HookRegistry.installCustom("test.Race", "run", "", 20,
                                (p, after, target) -> {}, null, HooksRegression.class.getClassLoader(), "");
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
                return null;
            }));
        }
        for (java.util.concurrent.Future<?> future : futures) future.get();
        pool.shutdown();
        HookRegistry.clear("test.Race");
        HookRegistry.clear("test.AdHoc");
        check(hooks.callbacks.isEmpty() && HookRegistry.snapshot().isEmpty(),
                "concurrent install/clear must not leave orphan callbacks or registry entries");
        System.out.println("PASS revisioned library reconcile, rollback, active fencing and concurrent install/clear");
    }
    static void mirror() throws Exception {
        SavedHook enabled = new SavedHook();
        enabled.id = "enabled"; enabled.packageName = "example.app"; enabled.className = "A";
        enabled.methodName = "m"; enabled.enabled = true;
        SavedHook disabled = new SavedHook();
        disabled.id = "disabled"; disabled.packageName = "example.app"; disabled.className = "B";
        disabled.methodName = "m"; disabled.enabled = false;
        SavedHook system = new SavedHook();
        system.id = "system"; system.packageName = SavedHook.SYSTEM_PACKAGE; system.className = "S";
        system.methodName = "m"; system.enabled = true;
        String blob = HookMirror.encode(List.of(enabled, disabled, system), 4242L).toString();
        check(HookMirror.revision(blob) == 4242L, "bootstrap blob carries its revision");
        check(HookMirror.forPackage(blob, "example.app").size() == 1
                        && "enabled".equals(HookMirror.forPackage(blob, "example.app").get(0)
                        .getString("id")),
                "bootstrap snapshot excludes disabled and system hooks");
        check(HookMirror.revision("[{\"id\":\"old\"}]") == 0L, "legacy list has no revision");
        System.out.println("PASS revisioned bootstrap snapshot filtering");
    }
    static void counter() throws Throwable {
        FakeHooks hooks = new FakeHooks();
        Framework.adoptLibXposed(loader -> hooks, "regression");
        JSONObject installed = HookRegistry.installCounter("test.Counter", "count", "", 2,
                HooksRegression.class.getClassLoader());
        check(installed.optBoolean("hooked") && "counter".equals(installed.optString("kind")),
                "Counter installs as its own read-only kind");
        check("counter".equals(HookRegistry.snapshot().get("test.Counter#count")),
                "Counter effect is labelled without a rule");
        HookApi.Callback callback = hooks.byName.get("test.Counter#count");
        check(callback != null, "Counter hook has a framework callback");
        for (int i = 0; i < 5; i++) {
            Param param = new Param("input-" + i);
            callback.before(param);
            check(param.value == null, "Counter must not rewrite arguments or skip the original");
            param.value = "return-" + i;
            callback.after(param);
            check(("return-" + i).equals(param.value), "Counter must not rewrite the return value");
        }
        JSONObject result = HookRegistry.records("test.Counter", 100);
        JSONObject summary = result.getJSONArray("hooks").getJSONObject(0);
        JSONArray records = result.getJSONArray("records");
        check("counter".equals(summary.getString("kind")) && summary.getLong("totalRecords") == 5L
                        && summary.getInt("recordCount") == 2,
                "Counter keeps an uncapped count while its detail ring stays bounded");
        check(records.length() == 2 && records.getJSONObject(0).getLong("ordinal") == 5L
                        && records.getJSONObject(1).getLong("ordinal") == 4L,
                "Counter records carry monotonic call ordinals");
        JSONObject newest = records.getJSONObject(0);
        check("counter".equals(newest.getString("kind"))
                        && newest.getLong("ts") > 0L && newest.getLong("durationUs") >= 0L
                        && newest.getJSONArray("args").getString(0).contains("input-4")
                        && "\"return-4\"".equals(newest.getString("result"))
                        && !newest.optBoolean("altered", false),
                "Counter records include time, arguments, result, duration and no alteration: "
                        + newest);
        HookRegistry.clear("test.Counter");
        check(hooks.callbacks.isEmpty() && HookRegistry.snapshot().isEmpty(), "Counter cleanup");
        System.out.println("PASS read-only Counter counts, duration, arguments and return values");
    }
    public static void main(String[] args) throws Throwable {
        registry();
        library();
        mirror();
        counter();
        bypass();
        lua(Path.of("app/src/main/assets/special/deploy-athena.lua"),false,"dev.deploy");
        lua(Path.of("app/src/main/assets/special/deploy-powerkeeper.lua"),true,"dev.deploy");
        lua(Path.of("app/src/main/assets/special/athena.lua"),false,"dev.posedmcp");
    }
}
