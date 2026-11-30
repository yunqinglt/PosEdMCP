package dev.posedmcp.files;

import android.content.Context;
import dev.posedmcp.R;
import dev.posedmcp.mcp.McpTool;
import dev.posedmcp.root.ConfirmationGate;
import dev.posedmcp.root.RootShell;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/** Least-privilege file access with a separate confirmation for the root retry. */
public final class FileSystemTool {
    @FunctionalInterface
    public interface Approval {
        void request(ConfirmationGate.Kind kind, String title, String detail, String reason)
                throws McpTool.ToolError;
    }

    private final Context context;
    private final Approval approval;

    private FileSystemTool(Context context, Approval approval) {
        this.context = context;
        this.approval = approval;
    }

    public static McpTool register(Context context, Approval approval) {
        JSONObject props = new JSONObject();
        try {
            props.put("action", McpTool.string("create, read, write or modify")
                            .put("enum", new JSONArray(new String[]{"create", "read", "write", "modify"})))
                    .put("path", McpTool.string("Absolute path to a regular file"))
                    .put("reason", McpTool.string("Why this particular access is needed; shown to the user"))
                    .put("encoding", McpTool.string("utf8 or base64; read also accepts auto (the read default)"))
                    .put("content", McpTool.string("Replacement data, required for write/modify; optional for create"))
                    .put("offset", McpTool.integer("Read only: zero-based byte offset, default 0"))
                    .put("length", McpTool.integer("Read only: 1–65536 bytes, default 65536"))
                    .put("start", McpTool.integer("Modify only: inclusive zero-based byte offset"))
                    .put("end", McpTool.integer("Modify only: exclusive zero-based byte offset"));
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
        return McpTool.of("file_system").title("Access a file")
                .description("Create a new file without overwriting, read a page, overwrite an existing file,"
                        + " or replace byte range [start,end) in an existing file. No directory operations"
                        + " or deletion. Attempts application permissions first. Only an explicit"
                        + " permission failure before any modification can request a separate root"
                        + " approval. The result retains every attempt and its original error."
                        + " Read returns next_offset, eof and actual encoding; use base64 for byte-exact"
                        + " pages. Writes accept up to 1 MiB. Do not retry a denial or an uncertain write.")
                .input(props, "action", "path", "reason").mutating()
                .handler(new FileSystemTool(context, approval)::invoke).build();
    }

    private synchronized JSONObject invoke(JSONObject args) throws Exception {
        JSONArray attempts = new JSONArray();
        FileRequest request;
        try {
            request = FileRequest.parse(args);
        } catch (Exception error) {
            return wrap(FileAccess.failed(error, false).put("stage", "validation"), attempts);
        }
        Path approved = Paths.get(request.path);
        boolean resolved = false;
        JSONObject result = null;
        try {
            approved = FileAccess.resolve(request);
            resolved = true;
        } catch (Exception failure) {
            result = FileAccess.failed(failure, false).put("stage", "resolve");
        }
        ConfirmationGate.Kind appKind = ownDirectory(approved)
                ? ConfirmationGate.Kind.FILE_PRIVATE : ConfirmationGate.Kind.FILE_PUBLIC;
        if (result == null) {
            result = confirm(request, approved, appKind, null);
            if (result == null) result = FileAccess.execute(request, approved);
        }
        result.put("route", "app").put("level", appKind == ConfirmationGate.Kind.FILE_PRIVATE ? "blue" : "yellow");
        record(attempts, result);

        if (!result.optBoolean("ok") && result.optBoolean("permission_denied")
                && !result.optBoolean("may_have_changed") && !"confirmation".equals(result.optString("stage"))) {
            JSONObject refusal = confirm(request, approved, ConfirmationGate.Kind.FILE_ROOT, result);
            result = (refusal == null ? root(request, approved) : refusal)
                    .put("route", "root").put("level", "red");
            record(attempts, result);
        }
        result.put("path", request.path).put("approved_path", approved.toString());
        if (resolved || result.optBoolean("ok")) result.put("resolved_path", approved.toString());
        return wrap(result, attempts);
    }

    private boolean ownDirectory(Path path) {
        return within(path, context.getDataDir())
                || within(path, context.createDeviceProtectedStorageContext().getDataDir());
    }

    private static boolean within(Path path, File directory) {
        try { return directory != null && path.startsWith(directory.toPath().toRealPath()); }
        catch (IOException | SecurityException ignored) { return false; }
    }

    private JSONObject confirm(FileRequest request, Path path, ConfirmationGate.Kind kind, JSONObject previous)
            throws Exception {
        String action = request.action.name().toLowerCase(Locale.ROOT);
        StringBuilder detail = new StringBuilder(path.toString());
        if (!path.toString().equals(request.path)) {
            detail.append("\n").append(context.getString(R.string.file_requested_path, request.path));
        }
        if (request.action == FileRequest.Action.READ) {
            detail.append("\n").append(context.getString(R.string.file_read_range, request.offset, request.length));
        } else {
            if (request.action == FileRequest.Action.MODIFY) {
                detail.append("\n").append(context.getString(R.string.file_modify_range, request.start, request.end));
            }
            detail.append("\n").append(context.getString(R.string.file_payload, request.content.length,
                    FileRequest.sha256(request.content)));
        }
        if (previous != null) {
            detail.append("\n").append(context.getString(R.string.file_app_failed,
                    previous.getJSONObject("error").optString("message")));
        }
        try {
            approval.request(kind, context.getString(R.string.file_approval_title, action),
                    detail.toString(), request.reason);
            return null;
        } catch (McpTool.ToolError denied) {
            return FileAccess.failed(denied, false).put("stage", "confirmation");
        }
    }

    private JSONObject root(FileRequest request, Path approved) throws Exception {
        File ticket = null;
        boolean started = false;
        try {
            byte[] bytes = new JSONObject().put("request", request.workerArgs())
                    .put("approved_path", approved.toString()).toString().getBytes(StandardCharsets.UTF_8);
            ticket = Files.createTempFile(context.getCacheDir().toPath(), "file-operation-", ".json").toFile();
            Files.write(ticket.toPath(), bytes);
            // Only our APK, private ticket path and its digest are shell arguments.
            // The agent's file path and payload are never shell source.
            String command = "CLASSPATH=" + quote(context.getApplicationInfo().sourceDir)
                    + " /system/bin/app_process /system/bin " + RootFileWorker.class.getName()
                    + " " + quote(ticket.getAbsolutePath()) + " " + FileRequest.sha256(bytes);
            started = true;
            RootShell.Result shell = RootShell.exec(command, 30_000L);
            JSONObject diagnostics = new JSONObject().put("exit_code", shell.exitCode)
                    .put("timed_out", shell.timedOut).put("stderr", shell.stderr)
                    .put("duration_ms", shell.durationMs);
            if (shell.ok()) {
                for (String line : shell.stdout.split("\n")) {
                    if (!line.startsWith(RootFileWorker.RESULT)) continue;
                    try {
                        return new JSONObject(line.substring(RootFileWorker.RESULT.length()))
                                .put("root_process", diagnostics);
                    } catch (Exception invalid) {
                        return FileAccess.failed(invalid, request.action != FileRequest.Action.READ)
                                .put("stage", "root_response")
                                .put("root_process", diagnostics.put("stdout", shell.stdout));
                    }
                }
            }
            return FileAccess.failed(new IOException("Root worker did not return a successful transport response"),
                    request.action != FileRequest.Action.READ).put("stage", "root_process")
                    .put("root_process", diagnostics.put("stdout", shell.stdout));
        } catch (Exception error) {
            return FileAccess.failed(error, started && request.action != FileRequest.Action.READ).put("stage", "root_worker");
        } finally {
            // Only an internal temporary ticket; the tool never deletes the target.
            if (ticket != null) ticket.delete();
        }
    }

    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }

    private static void record(JSONArray attempts, JSONObject result) throws Exception {
        JSONObject copy = new JSONObject();
        for (Iterator<String> keys = result.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!key.equals("content")) copy.put(key, result.get(key));
        }
        attempts.put(copy);
    }

    private static JSONObject wrap(JSONObject result, JSONArray attempts) throws Exception {
        return McpTool.json(result.put("attempts", attempts)).put("isError", !result.optBoolean("ok"));
    }
}
