package dev.posedmcp.ipc;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Line-delimited JSON framing for the in-device bridge.
 *
 * <p>The app process listens on 127.0.0.1; processes the module is loaded into
 * (system_server, scoped apps) dial in and identify themselves. One JSON object
 * per line, UTF-8, newline-terminated.
 */
public final class Wire {

    /** Identifies the module as the source of a connection. */
    public static final String ROLE_SYSTEM = "system";
    public static final String ROLE_APP = "app";

    /**
     * The event a hooked process pushes for every call its hooks record.
     *
     * <p>Part of the protocol rather than of either end: the module produces it
     * on threads inside someone else's app, and the app consults nothing but
     * this name to decide where it goes.
     */
    public static final String HOOK_RECORD_EVENT = "hook.record";

    /** Guard against a malformed peer streaming an unbounded line. */
    public static final int MAX_LINE_CHARS = 64 * 1024 * 1024;

    /**
     * How long a connection to the app's own loopback port may take.
     *
     * <p>Short on purpose. The peer is on this device: either it answers in
     * microseconds or it is not answering at all, and waiting longer only keeps
     * the reconnecting client out of its loop. Measured on the OnePlus, a
     * connect that was never answered held a module process for thirty-four
     * seconds - the kernel's whole SYN retry budget - while every other client
     * waited its turn.
     */
    public static final int LOOPBACK_CONNECT_TIMEOUT_MS = 500;
    static final int HANDSHAKE_TIMEOUT_MS = 5_000;
    static final int APPROVAL_TIMEOUT_MS = 300_000;
    static final int BRIDGE_PROTOCOL = 2;

    private Wire() {
    }

    public static Socket connectLoopback(int port, int connectTimeoutMs) throws IOException {
        Socket s = new Socket();
        // The bound belongs on the connect, and this is the only place it can go:
        // constructing a Socket with the address connects inside the constructor
        // with no timeout at all, and one set afterwards applies to reads. That
        // is what the parameter here used to do - it was named for the connect
        // and never touched it.
        try {
            s.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port),
                    connectTimeoutMs);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoTimeout(connectTimeoutMs);
            return s;
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
        }
    }

    public static BufferedReader reader(Socket socket) throws IOException {
        return reader(socket.getInputStream());
    }

    public static BufferedReader reader(java.io.InputStream stream) {
        return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8), 8192);
    }

    public static Writer writer(Socket socket) throws IOException {
        return writer(socket.getOutputStream());
    }

    public static Writer writer(java.io.OutputStream stream) {
        return new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8), 8192);
    }

    /**
     * Reads one JSON object, or {@code null} at end of stream.
     *
     * @throws IOException if the peer sends a line that is not a JSON object
     */
    public static JSONObject readJson(BufferedReader in) throws IOException {
        return readJson(in, MAX_LINE_CHARS);
    }

    public static JSONObject readJson(BufferedReader in, int maxChars) throws IOException {
        String line = readLine(in, maxChars);
        if (line == null) {
            return null;
        }
        if (line.isEmpty()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(line);
        } catch (Throwable t) {
            throw new IOException("bridge peer sent non-JSON line", t);
        }
    }


    private static String readLine(BufferedReader in, int maxChars) throws IOException {
        StringBuilder sb = new StringBuilder(256);
        int c;
        boolean any = false;
        while ((c = in.read()) >= 0) {
            any = true;
            if (c == '\n') {
                return stripTrailingCr(sb);
            }
            sb.append((char) c);
            if (sb.length() > maxChars) {
                throw new IOException("JSON line exceeds " + maxChars + " chars");
            }
        }
        return any ? stripTrailingCr(sb) : null;
    }

    private static String stripTrailingCr(StringBuilder sb) {
        int last = sb.length() - 1;
        if (last >= 0 && sb.charAt(last) == '\r') {
            sb.setLength(last);
        }
        return sb.toString();
    }

    public static void writeJson(Writer out, JSONObject obj) throws IOException {
        out.write(obj.toString());
        out.write('\n');
        out.flush();
    }
}
