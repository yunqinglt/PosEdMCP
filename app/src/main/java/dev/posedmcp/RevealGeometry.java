package dev.posedmcp;

/** Pure geometry for the theme handoff, kept small enough to host-test. */
public final class RevealGeometry {
    private RevealGeometry() {
    }

    /** Radius needed for a circle at (cx, cy) to cover every corner. */
    public static float maxRadius(int width, int height, float cx, float cy) {
        if (width <= 0 || height <= 0) return 0f;
        float reachX = Math.max(Math.abs(cx), Math.abs(width - cx));
        float reachY = Math.max(Math.abs(cy), Math.abs(height - cy));
        return (float) Math.hypot(reachX, reachY);
    }
}
