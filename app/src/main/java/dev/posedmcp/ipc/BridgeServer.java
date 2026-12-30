package dev.posedmcp.ipc;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import dev.posedmcp.Logx;
import dev.posedmcp.diagnostics.DebugTimeline;
import dev.posedmcp.diagnostics.DebugTimeline.Event;
import dev.posedmcp.state.EventStore;
import dev.posedmcp.state.HookRecordStore;
import dev.posedmcp.state.SavedHook;

/**
 * Server half of the in-device bridge, running in the app process.
 *
 * <p>It accepts two kinds of peer:
 * <ul>
 *   <li>{@code system} - the module inside system_server, the only peer that can
 *       capture the screen or inject input with platform privileges.</li>
 *   <li>{@code app:<pkg>} - the module inside a scoped third-party app, which is
 *       where injected plugins actually execute.</li>
 * </ul>
 *
 * <p>Traffic is line-delimited JSON (see {@link Wire}). Peers push events
 * unprompted and answer requests addressed to them by id.
 */
public final class BridgeServer {

    private final int port;
    private final String token;
    private final EventStore events;
    private final HookRecordStore hookRecords;
    private final TrustDecider trustDecider;
    private final PeerListener peerListener;

    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    /**
     * Request ids are unpredictable on purpose. Any local process can reach a
     * loopback port, so a peer that is not really the module could otherwise
     * guess an in-flight id and race the real peer with a forged reply.
     */
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    private volatile ServerSocket serverSocket;
    private ScheduledExecutorService heartbeat;
    private volatile boolean running;

    /**
     * Decides whether a package may use the bridge when it arrives without a
     * token. Implementations may block on the user.
     */
    public interface TrustDecider {
        boolean isTrusted(String pkg);
    }

    /**
     * Told when a module process has finished connecting, including system_server.
     *
     * <p>Called on a thread of its own, and that is the point: whatever handles
     * this usually sends a request straight back to the peer, and the thread
     * that accepted the connection is about to become that peer's read loop. A
     * request sent from there would wait for a reply nothing was reading.
     *
     * <p>The system peer arrives here too, as {@link SavedHook#SYSTEM_PACKAGE}. It
     * is the process whose hooks are the ones that have to be put back earliest,
     * so it is the last one that should be left out.
     */
    public interface PeerListener {
        void onPeerReady(String pkg, String peerKey);
    }

    public BridgeServer(int port, String token, EventStore events, HookRecordStore hookRecords,
            TrustDecider trustDecider, PeerListener peerListener) {
        this.port = port;
        this.token = token;
        this.events = events;
        this.hookRecords = hookRecords;
        this.trustDecider = trustDecider;
        this.peerListener = peerListener;
    }

    public int port() {
        return port;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        try {
            ss.setReuseAddress(true);
            ss.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 16);
        } catch (IOException e) {
            ss.close();
            throw e;
        }
        serverSocket = ss;
        running = true;
        heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread t = new Thread(task, "posedmcp-bridge-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeat.scheduleWithFixedDelay(this::checkPeers, 5, 5, TimeUnit.SECONDS);
        Thread t = new Thread(() -> acceptLoop(ss), "posedmcp-bridge-accept");
        t.setDaemon(true);
        t.start();
        Logx.i("bridge listening on 127.0.0.1:" + port);
    }

    public synchronized void stop() {
        running = false;
        if (heartbeat != null) {
            heartbeat.shutdownNow();
            heartbeat = null;
        }
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (Throwable ignored) {
            }
        }
        for (Peer p : new ArrayList<>(peers.values())) {
            p.close();
        }
        peers.clear();
        for (Socket socket : sockets) close(socket);
        sockets.clear();
    }

    public boolean isRunning() {
        return running;
    }

    /** A peer with an open socket and, for protocol 2, a responding heartbeat. */
    public Peer peer(String key) {
        Peer p = peers.get(key);
        if (p == null) {
            return null;
        }
        if (p.closed) {
            peers.remove(key, p);
            return null;
        }
        return p;
    }

    public Peer systemPeer() {
        return peer(Wire.ROLE_SYSTEM);
    }

    public Peer appPeer(String pkg) {
        return peer(Wire.ROLE_APP + ":" + pkg);
    }

    /** Every live process of a package that is serving as a peer. */
    public List<String> appPeerKeys(String pkg) {
        List<String> out = new ArrayList<>();
        String prefix = peerKeyPrefix(pkg);
        for (String key : new ArrayList<>(peers.keySet())) {
            if (key.startsWith(prefix) && peer(key) != null) {
                out.add(key);
            }
        }
        return out;
    }

    /**
     * The key every process of a package connects under.
     *
     * <p>Needed where the processes themselves are not: a record kept from a
     * process that has since been killed still says which package it came from,
     * and there is nothing left to ask.
     */
    public static String peerKeyPrefix(String pkg) {
        return isSystem(pkg) ? Wire.ROLE_SYSTEM : Wire.ROLE_APP + ":" + pkg + ":";
    }

    /**
     * Every peer that can serve an op for a package.
     *
     * <p>The one place the two kinds of peer are told apart, so that everything
     * which addresses a target - hooks, scripts, plugins - asks one question and
     * gets the right answer for system_server as well as for an app. Without it
     * the system peer's key, which is the bare word {@code system} and not an
     * {@code app:<pkg>:<pid>} key, matches nothing, and the one process worth
     * hooking most is the one no tool can address.
     */
    public List<String> peerKeys(String pkg) {
        if (isSystem(pkg)) {
            return systemPeer() == null ? new ArrayList<>() : singleton(Wire.ROLE_SYSTEM);
        }
        return appPeerKeys(pkg);
    }

    private static List<String> singleton(String key) {
        List<String> out = new ArrayList<>(1);
        out.add(key);
        return out;
    }

    /** Whether {@code pkg} names the system framework rather than an app. */
    public static boolean isSystem(String pkg) {
        return SavedHook.isSystem(pkg);
    }

    /** Whether anything is connected that could serve an op for this package. */
    public boolean hasPeer(String pkg) {
        return !peerKeys(pkg).isEmpty();
    }

    /**
     * Sends an op to every process of a package.
     *
     * <p>Needed for anything whose state is per-process. A hook lives in the
     * process it was installed into, and an application commonly has several -
     * asking only the first one that answers reports "nothing is hooked" while a
     * hook sits in a sibling process, which is exactly the kind of answer that
     * sends someone hunting for a bug that is not there.
     *
     * <p>The target may also be {@link SavedHook#SYSTEM_PACKAGE}, which has exactly
     * one process and answers through the {@code system} peer.
     */
    public JSONArray requestAllProcesses(String pkg, String op, JSONObject args, long timeoutMs) {
        JSONArray results = new JSONArray();
        for (String key : peerKeys(pkg)) {
            JSONObject entry = new JSONObject();
            try {
                entry.put("process", key);
                entry.put("ok", true);
                entry.put("result", request(key, op, args, timeoutMs));
            } catch (Throwable t) {
                try {
                    entry.put("process", key);
                    entry.put("ok", false);
                    entry.put("error", String.valueOf(t.getMessage()));
                } catch (Throwable ignored) {
                }
            }
            results.put(entry);
        }
        return results;
    }

    /** A result together with the exact process that actually executed it. */
    public static final class Routed {
        public final String process;
        public final JSONObject result;

        Routed(String process, JSONObject result) {
            this.process = process;
            this.result = result;
        }
    }

    /**
     * Routes to an explicitly selected process, or preserves the old any-peer
     * fallback when {@code requestedProcess} is empty.
     *
     * <p>An explicit selector is resolved against this package's live peers and
     * sent only to that key. It must not fall through to a sibling process when
     * the chosen one died: that silent switch is exactly what made lua_exec land
     * in appbrand0 when the caller needed the main process.
     */
    public Routed requestRouted(String pkg, String requestedProcess, String op,
            JSONObject args, long timeoutMs) throws IOException {
        List<String> keys = peerKeys(pkg);
        String selected = PeerSelection.resolve(pkg, requestedProcess, keys);
        if (!selected.isEmpty()) {
            return new Routed(selected, request(selected, op, args, timeoutMs));
        }
        if (keys.isEmpty()) {
            throw new IOException("no bridge peer connected for '" + pkg + "'");
        }
        IOException last = null;
        for (String key : keys) {
            try {
                return new Routed(key, request(key, op, args, timeoutMs));
            } catch (UncertainRequestException e) {
                throw e;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last == null ? new IOException("no bridge peer answered for '" + pkg + "'") : last;
    }

    /**
     * Sends an op to whichever of a package's processes can serve it.
     *
     * <p>Needed because a plugin is loaded into one specific process - the one
     * that happened to be running when it was injected - and the others have
     * nothing to say about it.
     */
    public JSONObject requestAnyProcess(String pkg, String op, JSONObject args, long timeoutMs)
            throws IOException {
        return requestRouted(pkg, "", op, args, timeoutMs).result;
    }

    public List<String> connectedKeys() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Peer> e : peers.entrySet()) {
            if (!e.getValue().closed) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    private void acceptLoop(ServerSocket listener) {
        while (!listener.isClosed()) {
            Socket socket;
            try {
                socket = listener.accept();
            } catch (IOException t) {
                if (!listener.isClosed()) {
                    Logx.w("bridge accept failed: " + t);
                }
                return;
            }
            synchronized (this) {
                if (serverSocket != listener) {
                    close(socket);
                    return;
                }
                sockets.add(socket);
            }
            Thread t = new Thread(() -> serve(socket), "posedmcp-bridge-peer");
            t.setDaemon(true);
            t.start();
        }
    }

    private void serve(Socket socket) {
        Peer peer = null;
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setSoTimeout(Wire.HANDSHAKE_TIMEOUT_MS);
            BufferedReader in = Wire.reader(socket);
            Writer out = Wire.writer(socket);

            JSONObject hello = Wire.readJson(in, 4096);
            if (hello == null) {
                return;
            }
            JSONObject h = hello.optJSONObject("hello");
            if (h == null) {
                return;
            }
            String role = h.optString("role", "");
            String pkg = h.optString("pkg", "");
            String presented = h.optString("token", "");
            boolean modern = h.optInt("protocol", 1) >= Wire.BRIDGE_PROTOCOL;
            if (!Wire.ROLE_SYSTEM.equals(role) && !Wire.ROLE_APP.equals(role)) {
                Wire.writeJson(out, err("unknown role"));
                return;
            }
            if (Wire.ROLE_APP.equals(role) && pkg.isEmpty()) {
                Wire.writeJson(out, err("app peer must name its package"));
                return;
            }

            // A peer that already knows the token is in. One that does not is an
            // application that cannot obtain it - Android gives it no channel to
            // do so - so the question becomes whether the user trusts the
            // package it claims. That is asked once per package and remembered.
            boolean handedToken = false;
            if (!token.equals(presented)) {
                if (modern && Wire.ROLE_APP.equals(role) && trustDecider != null) {
                    Wire.writeJson(out, new JSONObject().put("hello",
                            new JSONObject().put("pending", true)));
                }
                boolean mayConnect = Wire.ROLE_APP.equals(role)
                        && trustDecider != null
                        && trustDecider.isTrusted(pkg);
                if (!mayConnect) {
                    DebugTimeline.sampleBridge(Event.BRIDGE_PEER_REJECTED);
                    Logx.w("bridge peer rejected (role=" + role + ", pkg=" + pkg + ")");
                    Wire.writeJson(out, err("unauthorized"));
                    return;
                }
                handedToken = true;
                Logx.i("bridge peer approved by the user: " + pkg);
            }

            // An application commonly has several processes, each with the module
            // loaded, so the key includes the pid: they are all legitimate peers
            // and a call goes to whichever one can serve it.
            int pid = h.optInt("pid", 0);
            String key = Wire.ROLE_APP.equals(role)
                    ? Wire.ROLE_APP + ":" + pkg + ":" + pid
                    : Wire.ROLE_SYSTEM;

            JSONObject ack = new JSONObject();
            JSONObject inner = new JSONObject();
            inner.put("ok", true);
            inner.put("server", "posedmcp");
            inner.put("protocol", modern ? Wire.BRIDGE_PROTOCOL : 1);
            if (handedToken) {
                // So this process does not have to ask the user again.
                inner.put("token", token);
            }
            ack.put("hello", inner);
            Wire.writeJson(out, ack);
            socket.setSoTimeout(0);

            synchronized (this) {
                if (!sockets.contains(socket)) return;
                Peer previous = peers.put(key, peer = new Peer(key, role, pkg, socket, out, modern));
                if (previous != null) previous.close();
            }

            events.add(key, "peer.connected", new JSONObject().put("role", role).put("pkg", pkg),
                    System.currentTimeMillis());
            DebugTimeline.sampleBridge(Wire.ROLE_SYSTEM.equals(role)
                    ? Event.BRIDGE_SYSTEM_CONNECTED : Event.BRIDGE_APP_CONNECTED);
            Logx.i("bridge peer connected: " + key);

            if (peerListener != null) {
                // The system peer has no package of its own to name - it answers
                // for whichever system package happened to be loading - so it is
                // addressed by the one name the hook tools use for it.
                String readyPkg = Wire.ROLE_APP.equals(role) ? pkg : SavedHook.SYSTEM_PACKAGE;
                String readyKey = key;
                Thread t = new Thread(() -> {
                    try {
                        peerListener.onPeerReady(readyPkg, readyKey);
                    } catch (Throwable t2) {
                        Logx.w("peer-ready handler failed for " + readyKey + ": " + t2);
                    }
                }, "posedmcp-peer-ready");
                t.setDaemon(true);
                t.start();
            }

            readLoop(peer, in);
        } catch (Throwable t) {
            if (peer == null && t instanceof java.net.SocketTimeoutException) {
                DebugTimeline.sampleBridge(Event.BRIDGE_HANDSHAKE_TIMED_OUT);
            }
            Logx.w("bridge peer ended: " + t);
        } finally {
            if (peer != null) {
                peers.remove(peer.key, peer);
                peer.close();
                DebugTimeline.sampleBridge(Wire.ROLE_SYSTEM.equals(peer.role)
                        ? Event.BRIDGE_SYSTEM_DISCONNECTED : Event.BRIDGE_APP_DISCONNECTED);
                try {
                    events.add(peer.key, "peer.disconnected",
                            new JSONObject().put("role", peer.role),
                            System.currentTimeMillis());
                } catch (Throwable ignored) {
                }
            }
            sockets.remove(socket);
            close(socket);
        }
    }

    private void readLoop(Peer peer, BufferedReader in) throws IOException {
        while (running && !peer.closed) {
            JSONObject msg = Wire.readJson(in);
            if (msg == null) {
                return;
            }
            if (msg.optBoolean("heartbeat_reply")) {
                peer.lastHeartbeat = SystemClock.uptimeMillis();
                continue;
            }

            JSONObject reply = msg.optJSONObject("reply");
            if (reply != null) {
                long id = reply.optLong("id", -1L);
                CompletableFuture<JSONObject> f = peer.pending.remove(id);
                if (f != null) {
                    f.complete(reply);
                }
                continue;
            }

            JSONObject event = msg.optJSONObject("event");
            if (event != null) {
                String type = event.optString("type", "unknown");
                long ts = event.optLong("ts", System.currentTimeMillis());
                JSONObject data = event.optJSONObject("data");
                if (Wire.HOOK_RECORD_EVENT.equals(type)) {
                    // Hook records go to their own store rather than the event
                    // feed. They arrive as fast as the hooked method is called,
                    // and the feed is a fixed-size window shared with foreground
                    // and screen transitions - a chatty hook would push those
                    // out and leave an agent watching events with no idea why.
                    HookRecordStore records = hookRecords;
                    if (records != null) {
                        records.add(peer.key, data);
                    }
                    continue;
                }
                events.add(peer.key, type, data, ts);
                continue;
            }
            // Anything else is ignored rather than treated as fatal, so a newer
            // peer can add message kinds without breaking an older app build.
        }
    }

    /**
     * Sends {@code op} to a connected peer and waits for its reply.
     *
     * @throws IOException if the peer is absent, disconnects, or is too slow
     */
    public JSONObject request(String peerKey, String op, JSONObject args, long timeoutMs)
            throws IOException {
        Peer p = peer(peerKey);
        if (p == null) {
            throw new IOException("no bridge peer connected for '" + peerKey + "'");
        }
        long deadline = SystemClock.elapsedRealtime() + Math.max(1L, timeoutMs);
        long id = random.nextLong() & Long.MAX_VALUE;
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        p.pending.put(id, future);

        JSONObject req = new JSONObject();
        try {
            req.put("id", id);
            req.put("op", op);
            req.put("args", args == null ? new JSONObject() : args);
            if (p.modern) req.put("deadline_elapsed_ms", deadline);
        } catch (Throwable t) {
            p.pending.remove(id);
            throw new IOException(t);
        }
        try {
            p.send(req, future);
        } catch (IOException e) {
            p.pending.remove(id);
            throw e;
        }

        try {
            JSONObject reply = future.get(Math.max(0L, deadline - SystemClock.elapsedRealtime()),
                    TimeUnit.MILLISECONDS);
            if (!reply.optBoolean("ok", false)) {
                throw new IOException("peer error: " + reply.optString("error", "unknown"));
            }
            JSONObject result = reply.optJSONObject("result");
            return result == null ? new JSONObject() : result;
        } catch (java.util.concurrent.TimeoutException e) {
            throw new UncertainRequestException("peer '" + peerKey + "' timed out after "
                    + timeoutMs + "ms during " + op + "; execution outcome is unknown");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UncertainRequestException("interrupted waiting for peer '" + peerKey + "'");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new UncertainRequestException("peer '" + peerKey + "' failed during " + op
                    + "; execution outcome is unknown: " + e.getCause());
        } finally {
            if (p.pending.remove(id, future)) {
                future.cancel(false);
                if (p.modern) p.signal("cancel", id);
            }
        }
    }

    private void checkPeers() {
        long now = SystemClock.uptimeMillis();
        for (Peer peer : peers.values()) {
            if (!peer.modern || peer.closed) continue;
            if (now - peer.lastHeartbeat >= 25_000L) {
                DebugTimeline.sampleBridge(Event.BRIDGE_HEARTBEAT_TIMED_OUT);
                Logx.w("bridge heartbeat timed out: " + peer.key);
                peer.close();
            } else {
                peer.signal("heartbeat", true);
            }
        }
    }

    private static void close(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    public static final class UncertainRequestException extends IOException {
        UncertainRequestException(String message) {
            super(message);
        }
    }

    private static JSONObject err(String message) {
        JSONObject o = new JSONObject();
        try {
            JSONObject inner = new JSONObject();
            inner.put("ok", false);
            inner.put("error", message);
            o.put("hello", inner);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** A connected module instance. */
    public static final class Peer {
        public final String key;
        public final String role;
        public final String pkg;

        private final Socket socket;
        private final Writer out;
        private final boolean modern;
        private final ThreadPoolExecutor writer;
        private final Map<Long, CompletableFuture<JSONObject>> pending = new ConcurrentHashMap<>();
        private volatile long lastHeartbeat = SystemClock.uptimeMillis();
        private volatile boolean closed;

        Peer(String key, String role, String pkg, Socket socket, Writer out, boolean modern) {
            this.key = key;
            this.role = role;
            this.pkg = pkg;
            this.socket = socket;
            this.out = out;
            this.modern = modern;
            writer = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(64), task -> {
                        Thread t = new Thread(task, "posedmcp-bridge-write");
                        t.setDaemon(true);
                        return t;
                    });
            writer.allowCoreThreadTimeOut(true);
        }

        void send(JSONObject obj, CompletableFuture<JSONObject> future) throws IOException {
            if (closed) {
                throw new IOException("peer closed");
            }
            try {
                writer.execute(() -> {
                    if (future == null || !future.isDone()) {
                        try {
                            Wire.writeJson(out, obj);
                        } catch (IOException e) {
                            close();
                        }
                    }
                });
            } catch (RejectedExecutionException e) {
                throw new IOException("bridge write queue is unavailable", e);
            }
        }

        void signal(String key, Object value) {
            try {
                send(new JSONObject().put(key, value), null);
            } catch (Exception ignored) {
                // An expired request still carries its deadline on the wire.
            }
        }

        void close() {
            closed = true;
            BridgeServer.close(socket);
            writer.shutdownNow();
            for (CompletableFuture<JSONObject> f : pending.values()) {
                f.completeExceptionally(new IOException("peer closed"));
            }
            pending.clear();
        }
    }
}
