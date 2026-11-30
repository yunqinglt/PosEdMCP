package dev.posedmcp.filetests;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import dev.posedmcp.files.FileSystemTool;
import dev.posedmcp.mcp.McpTool;
import dev.posedmcp.root.ConfirmationGate.Kind;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Disposable files only; uses a recording test double for confirmation. */
public final class FileSystemProbe extends Instrumentation {
    private final List<Kind> prompts = new ArrayList<>();
    private int checks;
    private String rootDir;
    private boolean refuse;
    private Runnable duringApproval;
    private McpTool tool;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        rootDir = arguments.getString("rootDir");
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            runProbe();
            report.putString("result", "PASS file system: " + checks + " assertions");
            finish(Activity.RESULT_OK, report);
        } catch (Throwable failure) {
            report.putString("error", android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private void check(boolean value, String label, Object detail) {
        if (!value) throw new AssertionError(label + ": " + detail);
        checks++;
    }

    private JSONObject call(String action, Path path, Object... fields) throws Exception {
        prompts.clear();
        JSONObject args = new JSONObject().put("action", action).put("path", path.toString())
                .put("reason", "Disposable file tool regression");
        for (int i = 0; i < fields.length; i += 2) args.put((String) fields[i], fields[i + 1]);
        JSONObject response = tool.handler.call(args);
        JSONObject out = response.getJSONObject("structuredContent");
        check(response.getBoolean("isError") != out.getBoolean("ok"), "MCP error flag", out);
        return out;
    }

    private void success(JSONObject out, String level, Kind kind) throws Exception {
        check(out.getBoolean("ok") && out.getString("level").equals(level) && prompts.contains(kind),
                "successful operation with " + level + " approval", out);
    }

    private void runProbe() throws Exception {
        Context context = getTargetContext();
        try {
            // The rootless service normally gives libsu its application context.
            dev.posedmcp.root.RootShell.class.getMethod("initialize", Context.class).invoke(null, context);
        } catch (NoSuchMethodException ordinaryBuild) {
            // The su backend has no initialization step.
        }
        tool = FileSystemTool.register(context, (kind, title, detail, reason) -> {
            prompts.add(kind);
            if (duringApproval != null) duringApproval.run();
            if (refuse) throw new McpTool.ToolError("fixture user declined");
        });
        Path privateDir = Files.createTempDirectory(context.getCacheDir().toPath(), "file-probe-");
        Path privateFile = privateDir.resolve("quote';&$().txt");
        Path missing = privateDir.resolve("missing");
        Path alias = privateDir.resolve("alias");
        Path external = Files.createTempDirectory(context.getExternalFilesDir(null).toPath(), "file-probe-");
        Path externalFile = external.resolve("public.txt");
        try {
            success(call("create", privateFile, "content", "A猫Z"), "blue", Kind.FILE_PRIVATE);
            JSONObject page = call("read", privateFile, "offset", 1, "length", 3);
            check(page.getString("content").equals("猫") && page.getInt("next_offset") == 4
                    && !page.getBoolean("eof"), "UTF-8 byte paging", page);
            JSONObject split = call("read", privateFile, "offset", 2, "length", 1);
            check(split.getString("encoding").equals("base64"), "split UTF-8 falls back to base64", split);
            success(call("modify", privateFile, "start", 1, "end", 4, "content", "犬"), "blue", Kind.FILE_PRIVATE);
            check(call("read", privateFile).getString("content").equals("A犬Z"), "range replacement", privateFile);
            JSONObject exists = call("create", privateFile, "content", "bad");
            check(!exists.getBoolean("ok") && exists.getJSONArray("attempts").length() == 1
                    && exists.getJSONObject("error").getString("errno_name").equals("EEXIST"),
                    "exclusive create", exists);
            JSONObject range = call("modify", privateFile, "start", 1, "end", 99, "content", "bad");
            check(!range.getBoolean("ok") && !range.getBoolean("may_have_changed"), "invalid range", range);
            check(call("read", privateFile).getString("content").equals("A犬Z"), "original after failed edit", privateFile);
            JSONObject absent = call("read", missing);
            check(!absent.getBoolean("ok") && absent.getJSONArray("attempts").length() == 1
                    && prompts.isEmpty(), "missing file is not a root retry", absent);
            JSONObject delete = call("delete", privateFile);
            check(!delete.getBoolean("ok") && prompts.isEmpty(), "no delete action", delete);
            success(call("write", privateFile, "encoding", "base64", "content", "AAH/"), "blue", Kind.FILE_PRIVATE);
            JSONObject binary = call("read", privateFile);
            check(binary.getString("content").equals("AAH/") && binary.getString("encoding").equals("base64"),
                    "binary content preserved", binary);
            refuse = true;
            JSONObject ordinaryDeclined = call("write", privateFile, "content", "bad");
            refuse = false;
            check(!ordinaryDeclined.getBoolean("ok") && ordinaryDeclined.getJSONArray("attempts").length() == 1
                    && prompts.equals(List.of(Kind.FILE_PRIVATE)), "ordinary refusal never escalates", ordinaryDeclined);
            success(call("create", externalFile, "content", "public"), "yellow", Kind.FILE_PUBLIC);
            Files.createSymbolicLink(alias, externalFile);
            JSONObject outside = call("read", alias);
            success(outside, "yellow", Kind.FILE_PUBLIC);
            check(outside.getString("resolved_path").equals(externalFile.toRealPath().toString()),
                    "classify the resolved target", outside);
            duringApproval = () -> {
                try {
                    Files.delete(alias);
                    Files.createSymbolicLink(alias, privateFile);
                } catch (Exception error) { throw new IllegalStateException(error); }
            };
            JSONObject swapped = call("write", alias, "content", "bad");
            duringApproval = null;
            check(!swapped.getBoolean("ok") && !swapped.getBoolean("may_have_changed"),
                    "changed target refused", swapped);
            check(call("read", externalFile).getString("content").equals("public"), "original alias target preserved", outside);
            if (rootDir != null) {
                Path protectedFile = java.nio.file.Paths.get(rootDir, "sample.txt");
                JSONObject root = call("create", protectedFile, "content", "root");
                success(root, "red", Kind.FILE_ROOT);
                JSONObject ordinary = root.getJSONArray("attempts").getJSONObject(0);
                check(ordinary.getBoolean("permission_denied") && ordinary.has("error")
                        && root.getJSONArray("attempts").length() == 2, "ordinary failure retained", root);
                refuse = true;
                JSONObject declined = call("write", protectedFile, "content", "bad");
                refuse = false;
                check(!declined.getBoolean("ok") && declined.getString("stage").equals("confirmation")
                        && !declined.has("root_process"), "root refusal does not run the helper", declined);
                check(call("read", protectedFile).getString("content").equals("root"), "root read and denied write", root);
                success(call("write", protectedFile, "content", "A猫Z"), "red", Kind.FILE_ROOT);
                success(call("modify", protectedFile, "start", 1, "end", 4, "content", "犬"), "red", Kind.FILE_ROOT);
                check(call("read", protectedFile).getString("content").equals("A犬Z"), "root range replacement", root);
                Path linkedFile = java.nio.file.Paths.get(rootDir, "linked.txt");
                JSONObject linked = call("write", linkedFile, "content", "bad");
                check(!linked.getBoolean("ok") && !linked.getBoolean("may_have_changed")
                        && linked.getJSONObject("error").getString("message").contains("multiple hard links"),
                        "root hard-link write refused", linked);
            }
        } finally {
            for (Path path : List.of(alias, privateFile, privateDir, externalFile, external)) {
                Files.deleteIfExists(path);
            }
        }
    }
}
