package dev.posedmcp.files;

import android.system.Os;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import org.json.JSONObject;

/** app_process entry point: a fixed, validated file operation under uid 0. */
public final class RootFileWorker {
    static final String RESULT = "POSEDMCP_FILE_RESULT ";
    static final int MAX_JOB = 2 * 1024 * 1024;

    private RootFileWorker() {}

    public static void main(String[] args) throws Exception {
        JSONObject result;
        try {
            if (Os.geteuid() != 0) throw new SecurityException("Root worker did not receive effective uid 0");
            if (args.length != 2) throw new IllegalArgumentException("Expected an operation ticket and its SHA-256");
            byte[] bytes = FileAccess.readTicket(args[0], MAX_JOB);
            if (!FileRequest.sha256(bytes).equals(args[1])) {
                throw new SecurityException("File operation ticket changed after approval");
            }
            JSONObject ticket = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            FileRequest request = FileRequest.parse(ticket.getJSONObject("request"));
            String approved = FileRequest.absolutePath(ticket.getString("approved_path"));
            result = FileAccess.execute(request, Paths.get(approved));
        } catch (Exception failure) {
            result = FileAccess.failed(failure, false);
        }
        System.out.println(RESULT + result);
    }
}
