package dev.posedmcp.ipc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Resolves the optional process selector for a call that otherwise picks any peer.
 *
 * <p>A package can have several injected processes, and the bridge's "any peer"
 * loop has no reason to prefer the one an agent meant. A script that needs the
 * main process must therefore name it instead of relying on map iteration order.
 * Keep the accepted forms deliberately small: an exact key from
 * {@code module_status.bridgePeers}, its numeric PID for convenience, or the
 * sole {@code system} key. This class has no Android dependencies so the host
 * regression can exercise the same validation as the app.
 */
public final class PeerSelection {

    private PeerSelection() {
    }

    /**
     * Returns the canonical peer key for {@code requested}.
     *
     * <p>An empty selector means "keep the old any-peer routing" and returns an
     * empty string. Non-empty selectors must identify a live peer of exactly this
     * package; they never fall back to a sibling process.
     *
     * @throws IOException with an actionable message for the MCP caller
     */
    public static String resolve(String pkg, String requested, List<String> live) throws IOException {
        String selector = requested == null ? "" : requested.trim();
        if (selector.isEmpty()) {
            return "";
        }

        List<String> available = new ArrayList<>();
        if (live != null) {
            available.addAll(new LinkedHashSet<>(live));
        }
        // Must match SavedHook.SYSTEM_PACKAGE. Kept local so this resolver stays
        // plain Java and the host test exercises the exact production class.
        boolean systemPkg = "android".equals(pkg);
        String prefix = "app:" + pkg + ":";
        String target;
        if ("system".equals(selector)) {
            target = "system";
        } else if (selector.matches("[0-9]{1,10}")) {
            long pid;
            try {
                pid = Long.parseLong(selector);
            } catch (NumberFormatException e) {
                pid = 0;
            }
            if (pid <= 0 || pid > Integer.MAX_VALUE) {
                throw invalid(selector);
            }
            target = prefix + pid;
        } else if (selector.startsWith("app:")) {
            target = selector;
        } else {
            throw invalid(selector);
        }

        if (systemPkg) {
            if (!"system".equals(target)) {
                throw new IOException("process '" + selector + "' is not the system peer."
                        + " For package android pass process=\"system\".");
            }
        } else if ("system".equals(target) || !target.startsWith(prefix)) {
            throw new IOException("process '" + selector + "' does not belong to package '"
                    + pkg + "'. Live bridge peers for that package: " + choices(available) + ".");
        } else if (!target.substring(prefix.length()).matches("[1-9][0-9]*")) {
            throw invalid(selector);
        }

        if (!available.contains(target)) {
            String reason = available.isEmpty()
                    ? "no bridge peer is currently connected for '" + pkg + "'"
                    : "that peer is not connected; live processes for '" + pkg + "' are "
                            + choices(available);
            throw new IOException("process '" + selector + "' (" + target + ") is not available: "
                    + reason + ". Refresh module_status.bridgePeers and pass a live process.");
        }
        return target;
    }

    private static IOException invalid(String selector) {
        return new IOException("invalid process '" + selector + "'. Pass an exact bridge peer"
                + " key from module_status.bridgePeers (for example app:com.example:1234 or"
                + " system), or just its numeric PID for an app process.");
    }

    private static String choices(List<String> available) {
        if (available.isEmpty()) {
            return "none";
        }
        StringBuilder out = new StringBuilder();
        for (String key : available) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(key);
        }
        return out.toString();
    }
}
