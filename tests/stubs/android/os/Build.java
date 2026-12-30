package android.os;

/** Host fixture for SDK-gated compatibility checks. */
public final class Build {
    public static String[] SUPPORTED_ABIS = {"arm64-v8a"};
    public static final class VERSION {
        public static int SDK_INT = 36;
        private VERSION() {}
    }
    private Build() {}
}
