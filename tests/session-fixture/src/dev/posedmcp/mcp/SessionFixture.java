package dev.posedmcp.mcp;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.IOException;
import java.io.FileOutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import dev.posedmcp.ipc.BridgeAuth;
import dev.posedmcp.ipc.BridgeClient;
import dev.posedmcp.ipc.BridgeServer;
import dev.posedmcp.ipc.Wire;
import dev.posedmcp.state.EventStore;
import dev.posedmcp.state.Prefs;

public final class SessionFixture extends Activity {
    static volatile boolean resumed;
    private SessionServer session;
    private HttpTransport http;
    private TextView pad;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        pad = new TextView(this);
        pad.setText("PosEdMCP gesture test\nTouch events appear here");
        pad.setGravity(android.view.Gravity.CENTER);
        pad.setTextSize(26);
        setContentView(pad);
        ToolRegistry tools = new ToolRegistry();
        session = new SessionServer(this, new Prefs(), tools, "dev.posedmcp.sessionfixture", 18767);
        session.start();
        http = new HttpTransport(18765, request -> {
            if (!("Bearer " + Prefs.TOKEN).equals(request.header("authorization"))) {
                return HttpTransport.Response.empty(401);
            }
            try {
                JSONObject args = new JSONObject(request.body);
                String op = args.getString("op");
                JSONObject result = switch (op) {
                    case "ping" -> new JSONObject().put("pong", true);
                    case "bridge_probe" -> bridgeProbe();
                    default -> throw new IllegalArgumentException("unknown fixture HTTP operation");
                };
                return HttpTransport.Response.json(200, result.toString());
            } catch (Exception e) {
                return HttpTransport.Response.text(500, e.toString());
            }
        });
        try {
            http.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        orient(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        orient(intent);
    }

    private void orient(Intent intent) {
        setRequestedOrientation(intent.getBooleanExtra("landscape", false)
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        session.close();
        http.stop();
        super.onDestroy();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        long received = SystemClock.uptimeMillis();
        StringBuilder trace = new StringBuilder();
        for (int i = 0; i < event.getHistorySize(); i++) {
            trace.append("touch 2 ").append(event.getHistoricalEventTime(i)).append(' ')
                    .append(received).append(' ').append(event.getHistoricalX(i)).append(' ')
                    .append(event.getHistoricalY(i)).append('\n');
        }
        trace.append("touch ").append(event.getActionMasked()).append(' ').append(event.getEventTime())
                .append(' ').append(received).append(' ').append(event.getRawX()).append(' ')
                .append(event.getRawY()).append('\n');
        try (FileOutputStream log = openFileOutput("touch.log", MODE_APPEND)) {
            log.write(trace.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("could not record fixture touch", e);
        }
        pad.setText(MotionEvent.actionToString(event.getAction()) + " at " + event.getEventTime());
        return true;
    }

    private static JSONObject bridgeProbe() throws Exception {
        int port;
        try (ServerSocket freePort = new ServerSocket(0)) {
            port = freePort.getLocalPort();
        }
        BridgeServer server = new BridgeServer(port, BridgeAuth.TOKEN, new EventStore(), null,
                null, null);
        String key = BridgeServer.peerKeyPrefix("fixture.settings") + android.os.Process.myPid();
        BridgeClient client = new BridgeClient(Wire.ROLE_APP, "fixture.settings", port);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger expiredCalls = new AtomicInteger();
        client.registerHandler("hold", args -> {
            entered.countDown();
            if (!release.await(3, TimeUnit.SECONDS)) throw new IOException("fixture hold timed out");
            return new JSONObject();
        });
        client.registerHandler("expired", args -> {
            expiredCalls.incrementAndGet();
            return new JSONObject();
        });
        client.registerHandler("ping", args -> new JSONObject().put("pong", true));
        try {
            server.start();
            client.start();
            awaitPeer(server, key);
            FutureTask<JSONObject> hold = new FutureTask<>(
                    () -> server.request(key, "hold", new JSONObject(), 4_000));
            new Thread(hold).start();
            if (!entered.await(2, TimeUnit.SECONDS)) throw new IOException("fixture hold did not start");
            try {
                server.request(key, "expired", new JSONObject(), 200);
                throw new IllegalStateException("the queued request should time out");
            } catch (BridgeServer.UncertainRequestException expected) {
                // Let the processing thread resume only after the second request has expired.
            } finally {
                release.countDown();
            }
            hold.get(3, TimeUnit.SECONDS);
            if (!server.request(key, "ping", null, 2_000).getBoolean("pong") || expiredCalls.get() != 0) {
                throw new IOException("stale work ran after the bridge worker unblocked");
            }
            server.stop();
            server.start();
            awaitPeer(server, key);
            if (!server.request(key, "ping", null, 2_000).getBoolean("pong")) {
                throw new IOException("bridge did not recover after listener restart");
            }
            return new JSONObject().put("expired_executions", expiredCalls.get()).put("reconnected", true);
        } finally {
            client.stop();
            server.stop();
        }
    }

    private static void awaitPeer(BridgeServer server, String key) throws InterruptedException, IOException {
        long deadline = SystemClock.uptimeMillis() + 4_000;
        while (server.peer(key) == null && SystemClock.uptimeMillis() < deadline) Thread.sleep(20);
        if (server.peer(key) == null) throw new IOException("fixture bridge peer did not connect");
    }
}
