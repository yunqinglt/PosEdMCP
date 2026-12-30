package dev.posedmcp.xposed;

import android.os.Build;

import java.util.Map;
import java.util.Set;

/**
 * Device-selected policy for the experimental libc trampolines.
 *
 * <p>The arm64 machine-code shims and libc symbol layout are specific to both
 * ABI and OS release. Do not infer compatibility from one dimension alone:
 * arm64-v8a on Android 16 is the validated layout, while arm64-v8a on Android
 * 17 changed enough to turn the stat hook into SIGILL. x86_64 and 32-bit ABIs
 * have no packaged native profile at all.
 *
 * <p>Adding a new OS level is one entry here after it has been exercised on
 * device. Unknown combinations fail closed rather than load a trampoline.
 */
public final class NativeHookProfiles {
    /** ABI to the Android API levels whose libc layout has a validated profile. */
    private static final Map<String, Set<Integer>> VALIDATED = Map.of(
            "arm64-v8a", Set.of(36));

    public static final class Profile {
        public final boolean supported;
        public final String id;
        public final String reason;

        Profile(boolean supported, String id, String reason) {
            this.supported = supported;
            this.id = id;
            this.reason = reason;
        }
    }

    private NativeHookProfiles() {
    }

    /** Reads the device's primary ABI and SDK, never a user-specified assumption. */
    public static Profile current() {
        String abi = "unknown";
        try {
            String[] abis = Build.SUPPORTED_ABIS;
            if (abis != null && abis.length > 0 && abis[0] != null && !abis[0].isEmpty()) {
                abi = abis[0];
            }
        } catch (Throwable ignored) {
        }
        int sdk = Build.VERSION.SDK_INT;
        return evaluate(abi, sdk);
    }

    /** Pure decision used by runtime code and host regression. */
    public static Profile evaluate(String abi, int sdk) {
        String id = String.valueOf(abi) + "/api" + sdk;
        if (!VALIDATED.containsKey(abi)) {
            return new Profile(false, id,
                    "ABI " + abi + " has no native hook profile (only arm64-v8a is packaged)");
        }
        if (!VALIDATED.get(abi).contains(sdk)) {
            return new Profile(false, id,
                    "no validated libc hook profile for " + id
                            + "; native file/mount hooks disabled");
        }
        return new Profile(true, id, "");
    }
}
