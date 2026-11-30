package dev.posedmcp.ipc;

import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import dev.posedmcp.Logx;

/**
 * Module half of the in-device bridge: dials the app process, reconnects
 * forever, and serves the ops the app asks of this process.
 *
 * <p>Instances live inside system_server and inside scoped third-party apps, so
 * every failure here is swallowed and retried rather than propagated. A broken
 * bridge must never take down the hosting process.
 */
public final class BridgeClient {

    /** Handles one op from the app. Returning {@code null} yields an empty result. */
    public interface OpHandler {
        JSONObject handle(JSONObject args) throws Exception;
    }

    public interface CancellableOpHandler {
        JSONObject handle(JSONObject args, BooleanSupplier cancelled) throws Exception;
    }

    private static final int MAX_QUEUED_EVENTS = 256;

    /**
     * How long to wait between attempts to reach the app.
     *
     * <p>Bounded low on purpose. This loop is the only thing that notices the app
     * has gone and brings it back - binding its credential service is what starts
     * it - so the wait is a delay on the bridge coming back, and on every hook
     * that has to be re-armed through it. It used to double up to a minute, which
     * meant that after the app had been away long enough to fail a few attempts,
     * a process starting afterwards could sit unhooked for most of that minute.
     */
    private static final long RECONNECT_MIN_MS = 1000L;
    private static final long RECONNECT_MAX_MS = 5000L;

    /** Token handed to this process by the app, shared by every client in it. */
    private static volatile String grantedToken;

    private final String role;
    private final String pkg;
    private final int port;

    private final Map<String, CancellableOpHandler> handlers = new ConcurrentHashMap<>();
    private final ArrayDeque<JSONObject> pendingEvents = new ArrayDeque<>();
    private final ThreadPoolExecutor operations;

    private volatile Socket socket;
    private volatile Connection connection;
    private volatile Thread worker;

    public BridgeClient(String role, String pkg, int port) {
        this.role = role;
        this.pkg = pkg == null ? "" : pkg;
        this.port = port;
        operations = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), task -> {
                    Thread t = new Thread(task, "posedmcp-bridge-op-" + endpointKey());
                    t.setDaemon(true);
                    return t;
                });
        operations.allowCoreThreadTimeOut(true);
    }

    public String endpointKey() {
        return Wire.ROLE_APP.equals(role) ? Wire.ROLE_APP + ":" + pkg : Wire.ROLE_SYSTEM;
    }

    public void registerHandler(String op, OpHandler handler) {
        registerCancellableHandler(op, (args, cancelled) -> handler.handle(args));
    }

    public void registerCancellableHandler(String op, CancellableOpHandler handler) {
        handlers.put(op, handler);
    }

    public boolean isConnected() {
        Connection current = connection;
        return current != null && !current.socket.isClosed();
    }

    public synchronized void start() {
        if (worker != null) {
            return;
        }
        Thread t = new Thread(this::runLoop, "posedmcp-bridge-" + endpointKey());
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    public synchronized void stop() {
        Thread t = worker;
        worker = null;
        close(socket);
        if (t != null) {
            t.interrupt();
        }
    }

    /** Queues an event for the app; delivered on the next successful connection. */
    public void emit(String type, JSONObject data) {
        JSONObject envelope = new JSONObject();
        try {
            envelope.put("type", type);
            envelope.put("ts", System.currentTimeMillis());
            envelope.put("data", data == null ? new JSONObject() : data);
        } catch (Throwable t) {
            return;
        }
        JSONObject msg = new JSONObject();
        try {
            msg.put("event", envelope);
        } catch (Throwable t) {
            return;
        }

        synchronized (pendingEvents) {
            if (pendingEvents.size() >= MAX_QUEUED_EVENTS) {
                pendingEvents.removeFirst();
            }
            pendingEvents.addLast(msg);
            Connection current = connection;
            if (current != null) flushPending(current);
        }
    }

    private void runLoop() {
        long backoff = RECONNECT_MIN_MS;
        boolean reportedDown = false;
        Thread owner = Thread.currentThread();
        while (worker == owner) {
            try {
                connectAndServe();
                backoff = RECONNECT_MIN_MS;
                reportedDown = false;
            } catch (Throwable t) {
                // Once per outage rather than once per attempt: at a second
                // between attempts, saying it every time buried everything else
                // this process had to say.
                if (worker == owner && !reportedDown) {
                    reportedDown = true;
                    Logx.w("bridge[" + endpointKey() + "] disconnected: " + t);
                }
            }
            if (worker != owner) {
                return;
            }
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            backoff = Math.min(backoff * 2, RECONNECT_MAX_MS);
        }
    }

    private void connectAndServe() throws Exception {
        // An application that cannot obtain the token still connects: it asks
        // over the connection itself, and the app either hands one back in the
        // handshake or refuses. Refusing is a decision, not a network error, so
        // there is nothing to retry in a tight loop.
        String token = grantedToken;
        if (token == null || token.isEmpty()) {
            token = BridgeAuth.token();
        }

        try (Socket s = Wire.connectLoopback(port, Wire.LOOPBACK_CONNECT_TIMEOUT_MS)) {
            synchronized (this) {
                if (worker != Thread.currentThread()) return;
                socket = s;
            }
            try {
                s.setSoTimeout(Wire.ROLE_APP.equals(role) && (token == null || token.isEmpty())
                        ? Wire.APPROVAL_TIMEOUT_MS : Wire.HANDSHAKE_TIMEOUT_MS);
                BufferedReader in = Wire.reader(s);
                Writer w = Wire.writer(s);
                JSONObject hello = new JSONObject().put("role", role).put("pkg", pkg)
                        .put("pid", android.os.Process.myPid()).put("token", token == null ? "" : token)
                        .put("protocol", Wire.BRIDGE_PROTOCOL);
                Wire.writeJson(w, new JSONObject().put("hello", hello));
                JSONObject reply = readHello(in);
                if (reply != null && reply.optBoolean("pending")) {
                    s.setSoTimeout(Wire.APPROVAL_TIMEOUT_MS);
                    reply = readHello(in);
                }
                if (reply == null || !reply.optBoolean("ok")) {
                    grantedToken = null;
                    throw new IOException("bridge refused this process"
                            + (reply == null ? "" : ": " + reply.optString("error", "rejected")));
                }
                String granted = reply.optString("token", "");
                if (!granted.isEmpty()) grantedToken = granted;
                boolean heartbeat = reply.optInt("protocol", 1) >= Wire.BRIDGE_PROTOCOL;
                s.setSoTimeout(heartbeat ? 35_000 : 0);
                Connection current = new Connection(s, w);
                synchronized (pendingEvents) {
                    synchronized (this) {
                        if (worker != Thread.currentThread()) return;
                        connection = current;
                    }
                    flushPending(current);
                }
                Logx.i("bridge[" + endpointKey() + "] connected");
                try {
                    serveRequests(current, in);
                } catch (IOException e) {
                    if (worker == Thread.currentThread()) {
                        Logx.w("bridge[" + endpointKey() + "] connection ended: " + e);
                    }
                } finally {
                    current.close();
                }
            } finally {
                synchronized (this) {
                    if (socket == s) socket = null;
                    if (connection != null && connection.socket == s) connection = null;
                }
            }
        }
    }

    private static JSONObject readHello(BufferedReader in) throws IOException {
        JSONObject envelope = Wire.readJson(in, 4096);
        return envelope == null ? null : envelope.optJSONObject("hello");
    }

    private void flushPending(Connection current) {
        while (!pendingEvents.isEmpty()) {
            if (!current.send(pendingEvents.peekFirst())) return;
            pendingEvents.removeFirst();
        }
    }

    private void serveRequests(Connection current, BufferedReader in) throws Exception {
        while (!current.socket.isClosed()) {
            JSONObject msg = Wire.readJson(in);
            if (msg == null) return;
            if (msg.optBoolean("heartbeat")) {
                current.send(new JSONObject().put("heartbeat_reply", true));
                continue;
            }
            long cancelled = msg.optLong("cancel", -1L);
            if (cancelled >= 0) {
                current.cancel(cancelled);
                continue;
            }

            long id = msg.optLong("id", -1L);
            String op = msg.optString("op", "");
            if (id < 0 || op.isEmpty()) continue;
            Request request = new Request(current, id, op, msg.optJSONObject("args"),
                    msg.optLong("deadline_elapsed_ms", Long.MAX_VALUE));
            if (current.requests.putIfAbsent(id, request) != null) continue;
            try {
                operations.execute(request);
            } catch (RejectedExecutionException full) {
                current.requests.remove(id, request);
                current.reply(id, null, "bridge operation queue is full");
            }
        }
    }

    private final class Request implements Runnable {
        final Connection owner;
        final long id;
        final String op;
        final JSONObject args;
        final long deadline;
        volatile boolean cancelled;

        Request(Connection owner, long id, String op, JSONObject args, long deadline) {
            this.owner = owner;
            this.id = id;
            this.op = op;
            this.args = args;
            this.deadline = deadline;
        }

        @Override
        public void run() {
            JSONObject result = null;
            String error = null;
            try {
                if (cancelled || owner.socket.isClosed()) return;
                CancellableOpHandler handler = handlers.get(op);
                if (SystemClock.elapsedRealtime() >= deadline) {
                    error = "request expired before dispatch";
                } else if (handler == null) {
                    error = "unsupported op '" + op + "' in " + endpointKey();
                } else {
                    result = handler.handle(args, this::isCancelled);
                }
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            } finally {
                owner.requests.remove(id, this);
            }
            if (!cancelled) owner.reply(id, result, error);
        }

        private boolean isCancelled() {
            return cancelled || owner.socket.isClosed() || SystemClock.elapsedRealtime() >= deadline;
        }
    }

    private final class Connection {
        final Socket socket;
        final Writer out;
        final Map<Long, Request> requests = new ConcurrentHashMap<>();

        Connection(Socket socket, Writer out) {
            this.socket = socket;
            this.out = out;
        }

        synchronized boolean send(JSONObject message) {
            try {
                if (socket.isClosed()) return false;
                Wire.writeJson(out, message);
                return true;
            } catch (IOException e) {
                BridgeClient.close(socket);
                return false;
            }
        }

        void reply(long id, JSONObject result, String error) {
            try {
                JSONObject payload = new JSONObject().put("id", id).put("ok", error == null);
                if (error == null) payload.put("result", result == null ? new JSONObject() : result);
                else payload.put("error", error);
                send(new JSONObject().put("reply", payload));
            } catch (Exception ignored) {
                // A reply that cannot be serialized leaves the caller to time out.
            }
        }

        void cancel(long id) {
            Request request = requests.remove(id);
            if (request == null) return;
            request.cancelled = true;
            operations.remove(request);
        }

        void close() {
            BridgeClient.close(socket);
            for (long id : requests.keySet()) cancel(id);
        }
    }

    private static void close(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
