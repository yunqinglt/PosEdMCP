package dev.posedmcp.ipc;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Plain JVM regression for explicit Lua process selection and its error boundaries. */
public final class PeerSelectionRegression {
    static int assertions;

    static void check(boolean ok, String message) {
        assertions++;
        if (!ok) throw new AssertionError(message);
    }

    static String resolve(String pkg, String selector, List<String> live) throws IOException {
        assertions++;
        return PeerSelection.resolve(pkg, selector, live);
    }

    static void fails(String pkg, String selector, List<String> live, String expected) {
        assertions++;
        try {
            String out = PeerSelection.resolve(pkg, selector, live);
            throw new AssertionError("should reject '" + selector + "' but returned " + out);
        } catch (IOException e) {
            String message = String.valueOf(e.getMessage());
            check(message.contains(expected), "error for '" + selector + "' lacked '"
                    + expected + "': " + message);
        }
    }

    public static void main(String[] args) throws Exception {
        String pkg = "com.tencent.mm";
        String main = "app:com.tencent.mm:1234";
        String brand = "app:com.tencent.mm:5678";
        List<String> both = Arrays.asList(main, brand);

        check(resolve(pkg, main, both).equals(main), "exact main peer key is preserved");
        check(resolve(pkg, brand, both).equals(brand), "exact sibling peer key is preserved");
        check(resolve(pkg, "1234", both).equals(main), "numeric PID selects only that process");
        check(resolve(pkg, " 5678 ", both).equals(brand), "whitespace around PID is ignored");
        check(resolve(pkg, "0001234", both).equals(main), "leading zeros normalize to the canonical key");
        check(resolve(pkg, "", both).isEmpty(), "empty selector keeps backward-compatible any-peer routing");
        check(resolve(pkg, null, Collections.emptyList()).isEmpty(), "empty selector does not require a live peer");
        check(resolve("android", "system", Arrays.asList("system")).equals("system"), "system peer resolves");

        fails(pkg, "app:com.tencent.mm:9999", both, "not connected");
        check(failure(pkg, "app:com.tencent.mm:9999", both).contains(brand), "missing target lists live sibling choices");
        check(failure(pkg, "app:com.tencent.mm:9999", both).contains("never")
                || failure(pkg, "app:com.tencent.mm:9999", both).contains("pass a live"),
                "missing target error explains how to recover");
        fails(pkg, "app:com.tencent.mm:9999", Collections.emptyList(), "no bridge peer");
        fails(pkg, "app:com.other:1234", both, "does not belong");
        fails(pkg, "1234", Collections.emptyList(), "no bridge peer");
        fails(pkg, "system", both, "does not belong");
        fails("android", "1234", Arrays.asList("system"), "not the system peer");
        fails("android", "app:com.tencent.mm:1234", Arrays.asList("system"), "not the system peer");
        fails(pkg, "appbrand0", both, "invalid process");
        fails(pkg, "app:com.tencent.mm", both, "does not belong");
        fails(pkg, "app:com.tencent.mm:abc", both, "invalid process");
        fails(pkg, "app:com.tencent.mm:1:123", both, "invalid process");
        fails(pkg, "0", both, "invalid process");
        fails(pkg, "99999999999", both, "invalid process");

        System.out.println("PASS explicit Lua process selection (" + assertions + " assertions)");
    }

    static String failure(String pkg, String selector, List<String> live) {
        try {
            PeerSelection.resolve(pkg, selector, live);
            return "";
        } catch (IOException e) {
            return String.valueOf(e.getMessage());
        }
    }
}
