package dev.posedmcp;

/** Host checks for the pure geometry behind the day/night reveal. */
public final class RevealGeometryRegression {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static boolean close(float a, float b) {
        return Math.abs(a - b) < 0.01f;
    }

    public static void main(String[] args) {
        check(close(RevealGeometry.maxRadius(1080, 2400, 0, 0),
                (float) Math.hypot(1080, 2400)), "top-left origin reaches bottom-right");
        check(close(RevealGeometry.maxRadius(1080, 2400, 1080, 2400),
                (float) Math.hypot(1080, 2400)), "bottom-right origin reaches top-left");
        check(close(RevealGeometry.maxRadius(1080, 2400, 540, 1200),
                (float) Math.hypot(540, 1200)), "centred origin reaches equal corners");
        check(RevealGeometry.maxRadius(1080, 2400, 10, 20)
                > RevealGeometry.maxRadius(1080, 2400, 500, 1200),
                "corner-adjacent origin needs a longer reach than the centre");
        check(RevealGeometry.maxRadius(0, 2400, 0, 0) == 0f, "empty window has no reveal");
        System.out.println("PASS theme reveal geometry (5 cases)");
    }
}
