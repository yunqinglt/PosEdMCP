package dev.posedmcp.mcp;

import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.view.Display;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import dev.posedmcp.Logx;
import dev.posedmcp.a11y.AccessibilityBridge;
import dev.posedmcp.a11y.TouchGesture;
import dev.posedmcp.ipc.BridgeServer;
import dev.posedmcp.ipc.Wire;
import dev.posedmcp.state.Prefs;

/** Local, authenticated session for the existing device control routes. */
public final class SessionServer implements Closeable {
    public static final String SOCKET_NAME = "dev.posedmcp.session";
    public static final int TCP_PORT = 8767;
    private static final int PROTOCOL = 1;
    private static final int MAX_REQUEST_CHARS = 32 * 1024;
    private static final int MAX_RESPONSE_CHARS = 8 * 1024 * 1024;
    private static final int MAX_CLIENTS = 8;
    private static final int AUTH_TIMEOUT_MS = 5_000;
    private static final int IDLE_TIMEOUT_MS = 600_000;
    private static final int QUEUE_SIZE = 4;
    private static final Set<String> MODES = Set.of("a11y", "root", "system");
    private static final Set<String> POSITIONAL_INPUT = Set.of("tap", "swipe", "long_press");

    private final Prefs prefs;
    private final ToolRegistry tools;
    private final DisplayManager displays;
    private final String socketName;
    private final int tcpPort;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private LocalServerSocket unix;
    private ServerSocket tcp;
    private volatile boolean stopped;

    public SessionServer(Context context, Prefs prefs, ToolRegistry tools) {
        this(context, prefs, tools, SOCKET_NAME, TCP_PORT);
    }

    SessionServer(Context context, Prefs prefs, ToolRegistry tools, String socketName, int tcpPort) {
        this.prefs = prefs;
        this.tools = tools;
        this.socketName = socketName;
        this.tcpPort = tcpPort;
        displays = context.getSystemService(DisplayManager.class);
    }

    public synchronized void start() {
        if (stopped || unix != null || tcp != null) return;
        try {
            LocalServerSocket listener = new LocalServerSocket(socketName);
            unix = listener;
            thread("accept-uds", () -> accept(() -> unixChannel(listener.accept())));
            Logx.i("session listening on abstract socket " + socketName);
        } catch (IOException e) {
            Logx.w("session Unix listener unavailable: " + e);
        }
        try {
            ServerSocket listener = new ServerSocket();
            try {
                listener.setReuseAddress(true);
                listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), tcpPort));
            } catch (IOException e) {
                closeQuietly(listener);
                throw e;
            }
            tcp = listener;
            thread("accept-tcp", () -> accept(() -> tcpChannel(listener.accept())));
            Logx.i("session listening on 127.0.0.1:" + tcpPort);
        } catch (IOException e) {
            Logx.w("session loopback listener unavailable: " + e);
        }
    }

    @Override
    public synchronized void close() {
        stopped = true;
        if (unix != null) {
            try {
                unix.close();
            } catch (IOException ignored) {}
        }
        closeQuietly(tcp);
        for (Client client : clients) client.close();
    }

    private interface Acceptor {
        Channel accept() throws IOException;
    }

    private interface Timeout {
        void set(int ms) throws IOException;
    }

    private record Channel(Closeable socket, BufferedReader in, Writer out, Timeout timeout,
            String requester) {}

    private static Channel unixChannel(LocalSocket socket) {
        try {
            String peer = "local session (Unix UID " + socket.getPeerCredentials().getUid() + ")";
            return new Channel(socket, Wire.reader(socket.getInputStream()),
                    Wire.writer(socket.getOutputStream()), socket::setSoTimeout, peer);
        } catch (IOException e) {
            closeQuietly(socket);
            return null;
        }
    }

    private static Channel tcpChannel(Socket socket) {
        try {
            socket.setTcpNoDelay(true);
            return new Channel(socket, Wire.reader(socket), Wire.writer(socket), socket::setSoTimeout,
                    "local session (loopback TCP)");
        } catch (IOException e) {
            closeQuietly(socket);
            return null;
        }
    }

    private void accept(Acceptor listener) {
        while (!stopped) {
            try {
                Channel channel = listener.accept();
                if (channel == null) continue;
                synchronized (this) {
                    if (stopped || clients.size() >= MAX_CLIENTS) {
                        closeQuietly(channel.socket());
                        continue;
                    }
                    Client client = new Client(channel);
                    clients.add(client);
                    thread("read", client::serve);
                }
            } catch (IOException e) {
                if (!stopped) Logx.w("session accept failed: " + e);
                return;
            }
        }
    }

    private final class Client implements Closeable {
        private final Channel channel;
        private final ThreadPoolExecutor work = executor("work", QUEUE_SIZE);
        private final ThreadPoolExecutor writes = executor("write", 8);
        private final ConcurrentHashMap<Long, Job> jobs = new ConcurrentHashMap<>();
        private volatile boolean closed;
        private byte[] token;
        private long lastRequest;
        // Only the session worker reads and updates the latest frame.
        private Frame frame;
        private long frameSequence;

        Client(Channel channel) {
            this.channel = channel;
        }

        void serve() {
            try {
                channel.timeout().set(AUTH_TIMEOUT_MS);
                JSONObject hello = Wire.readJson(channel.in(), 4096);
                if (hello == null) return;
                token = hello.optString("token", "").getBytes(StandardCharsets.UTF_8);
                if (!"hello".equals(hello.optString("op")) || hello.optInt("protocol") != PROTOCOL
                        || !authorized()) {
                    Wire.writeJson(channel.out(), new JSONObject().put("type", "hello")
                            .put("ok", false).put("error", "unsupported protocol or invalid credentials"));
                    return;
                }
                Wire.writeJson(channel.out(), new JSONObject().put("type", "hello")
                        .put("ok", true).put("protocol", PROTOCOL)
                        .put("max_request_chars", MAX_REQUEST_CHARS)
                        .put("idle_timeout_ms", IDLE_TIMEOUT_MS));
                Logx.i("session authenticated: " + channel.requester());
                channel.timeout().set(IDLE_TIMEOUT_MS);
                while (!closed && authorized()) {
                    JSONObject message = Wire.readJson(channel.in(), MAX_REQUEST_CHARS);
                    if (message == null || !authorized()) return;
                    receive(message);
                }
            } catch (IOException | JSONException e) {
                // Socket closure, idle expiry and malformed frames all end this session.
            } finally {
                close();
            }
        }

        private boolean authorized() {
            return token != null && token.length != 0 && MessageDigest.isEqual(token,
                    prefs.mcpToken().getBytes(StandardCharsets.UTF_8));
        }

        private void receive(JSONObject message) throws JSONException {
            long id = readId(message, "id");
            if (id <= lastRequest) {
                error(id, "invalid_id", "request IDs must increase strictly", null);
                return;
            }
            lastRequest = id;
            String op = message.optString("op");
            switch (op) {
                case "ping":
                    result(id, new JSONObject().put("pong", true)
                            .put("a11y", AccessibilityBridge.isConnected()));
                    break;
                case "cancel": {
                    long target;
                    try {
                        target = readId(message, "target_id");
                    } catch (JSONException e) {
                        error(id, "invalid_request", e.getMessage(), null);
                        return;
                    }
                    Job job = jobs.get(target);
                    if (job != null) job.cancel();
                    result(id, new JSONObject().put("found", job != null).put("target_id", target));
                    break;
                }
                case "observe":
                case "gesture":
                case "input": {
                    Job job = new Job(id, op, message);
                    // Worker waits for the receipt before publishing a result.
                    synchronized (job) {
                        try {
                            jobs.put(id, job);
                            work.execute(job);
                            send(new JSONObject().put("type", "accepted").put("id", id));
                        } catch (RejectedExecutionException full) {
                            jobs.remove(id, job);
                            error(id, "busy", "the session queue is full", null);
                        }
                    }
                    break;
                }
                default:
                    error(id, "invalid_operation", "unknown session operation", null);
            }
        }

        @Override
        public void close() {
            closed = true;
            closeQuietly(channel.socket());
            // Let the running stroke reach its callback, then release. Queued jobs are discarded.
            work.shutdown();
            work.getQueue().clear();
            writes.shutdownNow();
            jobs.clear();
            clients.remove(this);
        }

        private void send(JSONObject message) {
            if (closed) return;
            try {
                writes.execute(() -> {
                    try {
                        Wire.writeJson(channel.out(), message);
                    } catch (IOException e) {
                        close();
                    }
                });
            } catch (RejectedExecutionException full) {
                close();
            }
        }

        private void result(long id, JSONObject value) throws JSONException {
            send(new JSONObject().put("type", "result").put("id", id).put("ok", true)
                    .put("result", value));
        }

        private void error(long id, String code, String message, String route) throws JSONException {
            JSONObject error = new JSONObject().put("code", code).put("message", message);
            if (route != null) error.put("route", route);
            send(new JSONObject().put("type", "result").put("id", id).put("ok", false)
                    .put("error", error));
        }

        private final class Job implements Runnable {
            final long id;
            final String op;
            final JSONObject args;
            volatile boolean cancelled;
            String route;

            Job(long id, String op, JSONObject args) {
                this.id = id;
                this.op = op;
                this.args = args;
            }

            void cancel() throws JSONException {
                cancelled = true;
                if (work.remove(this)) {
                    jobs.remove(id, this);
                    error(id, "cancelled", "request removed from the queue", null);
                }
            }

            boolean cancelled() {
                return closed || cancelled || !authorized();
            }

            void check() {
                if (cancelled()) throw new CancellationException("session request cancelled");
            }

            @Override
            public void run() {
                // Serializes the start of a job with its acceptance receipt.
                synchronized (this) {
                    if (closed) return;
                }
                ToolRegistry.enterSessionTool(op, channel.requester());
                try {
                    try {
                        check();
                        String reason = args.optString("reason", "").trim();
                        if (reason.isEmpty() || reason.length() > 512) {
                            throw new JSONException("reason must contain 1 to 512 characters");
                        }
                        JSONObject value = switch (op) {
                            case "observe" -> observe();
                            case "input" -> input();
                            case "gesture" -> gesture(reason);
                            default -> throw new IllegalStateException("unknown queued operation");
                        };
                        result(id, value);
                    } catch (CancellationException e) {
                        error(id, "cancelled", e.getMessage(), route);
                    } catch (StaleFrame e) {
                        error(id, "stale_frame", e.getMessage(), route);
                    } catch (JSONException e) {
                        error(id, "invalid_request", e.getMessage(), route);
                    } catch (AccessibilityBridge.GestureExecutionException
                             | BridgeServer.UncertainRequestException e) {
                        error(id, "execution_uncertain", e.getMessage(), route);
                    } catch (Exception e) {
                        error(id, "operation_failed", e.getMessage() == null ? e.toString() : e.getMessage(), route);
                    }
                } catch (JSONException e) {
                    close();
                } finally {
                    ToolRegistry.exitTool();
                    jobs.remove(id, this);
                }
            }

            private JSONObject observe() throws Exception {
                frame = null;
                route = args.optString("mode", "a11y");
                checkMode(route);
                args.put("mode", route);
                long max = args.has("max_dimension") ? integer(args, "max_dimension") : 1024;
                if (max < 1 || max > 1280) {
                    throw new JSONException("max_dimension must be from 1 to 1280");
                }
                args.put("max_dimension", (int) max);
                Geometry before = geometry();
                long started = SystemClock.uptimeMillis();
                JSONObject shot = tools.observeScreen(args, this::check);
                long finished = SystemClock.uptimeMillis();
                check();
                if (!before.equals(geometry())) throw staleFrame();
                JSONObject image = shot.getJSONArray("content").getJSONObject(0);
                JSONObject data = shot.getJSONObject("structuredContent");
                String base64 = image.getString("data");
                if (base64.length() > MAX_RESPONSE_CHARS - 4096) {
                    throw new IOException("screenshot exceeds the response limit; reduce max_dimension");
                }
                frame = new Frame(++frameSequence, before);
                return data.put("frame_id", frame.id()).put("display_id", Display.DEFAULT_DISPLAY)
                        .put("screen_width", before.width()).put("screen_height", before.height())
                        .put("rotation", before.rotation() * 90).put("image_base64", base64)
                        .put("capture_started_uptime_ms", started).put("capture_finished_uptime_ms", finished);
            }

            private JSONObject input() throws Exception {
                route = args.getString("mode");
                checkMode(route);
                String action = args.getString("action");
                boolean positional = POSITIONAL_INPUT.contains(action);
                long id = positional || args.has("frame_id") ? readId(args, "frame_id") : 0;
                if (id != 0) validateFrame(id);
                if (positional) {
                    validatePoint("x", "y");
                    if ("swipe".equals(action)) validatePoint("x2", "y2");
                    if (args.has("duration_ms")) {
                        long duration = readId(args, "duration_ms");
                        if (duration > 2_000) throw new JSONException("duration_ms must be from 1 to 2000");
                    }
                }
                JSONObject response = tools.injectInput(args, () -> {
                    check();
                    if (id != 0) validateFrame(id);
                }, this::cancelled);
                JSONObject value = response.getJSONObject("structuredContent");
                int exitCode = value.optInt("exitCode");
                if (exitCode != 0) throw new IOException("root input exited with code " + exitCode);
                return value.put("completed_uptime_ms", SystemClock.uptimeMillis());
            }

            private void validatePoint(String xKey, String yKey) throws JSONException {
                Geometry bounds = frame.geometry();
                long x = integer(args, xKey);
                long y = integer(args, yKey);
                if (x < 0 || x >= bounds.width() || y < 0 || y >= bounds.height()) {
                    throw new JSONException("a point is outside the observed screen");
                }
            }

            private JSONObject gesture(String reason) throws Exception {
                route = "a11y";
                if (!route.equals(args.optString("mode", route))) {
                    throw new JSONException("segmented gestures use mode=a11y");
                }
                long id = readId(args, "frame_id");
                validateFrame(id);
                Geometry bounds = frame.geometry();
                var segments = TouchGesture.parse(args.optJSONArray("segments"), bounds.width(), bounds.height());
                tools.sessionGesture(segments, reason, () -> {
                    check();
                    validateFrame(id);
                }, () -> cancelled() || !bounds.equals(geometryOrNull()));
                return new JSONObject().put("route", route).put("status", "completed")
                        .put("completed_uptime_ms", SystemClock.uptimeMillis());
            }

            private void validateFrame(long id) {
                if (frame == null || frame.id() != id || !frame.geometry().equals(geometryOrNull())) {
                    throw staleFrame();
                }
            }
        }
    }

    private Geometry geometry() throws IOException {
        Geometry current = geometryOrNull();
        if (current == null) throw new IOException("default display unavailable");
        return current;
    }

    @SuppressWarnings("deprecation") // Full display pixels, including system bars.
    private Geometry geometryOrNull() {
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) return null;
        Point bounds = new Point();
        int rotation = display.getRotation();
        display.getRealSize(bounds);
        if (bounds.x < 1 || bounds.y < 1 || rotation != display.getRotation()) return null;
        return new Geometry(bounds.x, bounds.y, rotation);
    }

    private record Geometry(int width, int height, int rotation) {}
    private record Frame(long id, Geometry geometry) {}

    private static final class StaleFrame extends IllegalStateException {
        StaleFrame() { super("observe the current display again before using coordinates"); }
    }

    private static StaleFrame staleFrame() {
        return new StaleFrame();
    }

    private static void checkMode(String mode) throws JSONException {
        if (!MODES.contains(mode)) throw new JSONException("mode must be a11y, root or system");
    }

    private static long readId(JSONObject args, String key) throws JSONException {
        long id = integer(args, key);
        if (id < 1 || id > 9_007_199_254_740_991L) {
            throw new JSONException(key + " must be a positive safe integer");
        }
        return id;
    }

    private static long integer(JSONObject args, String key) throws JSONException {
        Object value = args.get(key);
        if (value instanceof Long || value instanceof Integer) return ((Number) value).longValue();
        throw new JSONException(key + " must be an integer");
    }

    private static ThreadPoolExecutor executor(String suffix, int capacity) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity), task -> workerThread(suffix, task));
    }

    private static Thread workerThread(String suffix, Runnable task) {
        Thread thread = new Thread(task, "posedmcp-session-" + suffix);
        thread.setDaemon(true);
        return thread;
    }

    private static void thread(String suffix, Runnable task) {
        workerThread(suffix, task).start();
    }

    private static void closeQuietly(Closeable socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {}
    }
}
