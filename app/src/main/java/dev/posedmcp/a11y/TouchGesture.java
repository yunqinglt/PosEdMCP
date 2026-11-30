package dev.posedmcp.a11y;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Bounded, continuous single-pointer gesture in default-display pixels. */
public final class TouchGesture {
    public record Point(float x, float y) {}

    public record Segment(int durationMs, List<Point> path) {
        Point end() { return path.get(path.size() - 1); }
    }

    private static final int MAX_SEGMENTS = 8;
    private static final int MAX_SEGMENT_MS = 2_000;
    private static final int MAX_DURATION_MS = 8_000;
    private static final int MAX_POINTS = 128;

    private TouchGesture() {}

    public static List<Segment> parse(JSONArray segments, int width, int height) throws JSONException {
        if (segments == null || segments.length() < 1 || segments.length() > MAX_SEGMENTS) {
            throw new JSONException("segments must contain 1 to " + MAX_SEGMENTS + " strokes");
        }
        List<Segment> result = new ArrayList<>(segments.length());
        int points = 0;
        int totalMs = 0;
        Point previousEnd = null;
        for (int i = 0; i < segments.length(); i++) {
            JSONObject segment = segments.getJSONObject(i);
            double duration = number(segment.get("duration_ms"));
            if (duration < 1 || duration > MAX_SEGMENT_MS || duration != (int) duration) {
                throw new JSONException("duration_ms must be an integer from 1 to " + MAX_SEGMENT_MS);
            }
            totalMs += (int) duration;
            JSONArray path = segment.getJSONArray("path");
            points += path.length();
            if (path.length() == 0 || points > MAX_POINTS || totalMs > MAX_DURATION_MS) {
                throw new JSONException("gesture exceeds its point or duration budget, or has an empty path");
            }
            List<Point> coordinates = new ArrayList<>(path.length());
            for (int j = 0; j < path.length(); j++) {
                JSONArray xy = path.getJSONArray(j);
                if (xy.length() != 2) throw new JSONException("each point must contain x and y");
                double x = number(xy.get(0));
                double y = number(xy.get(1));
                if (x < 0 || y < 0 || x >= width || y >= height
                        || (float) x >= width || (float) y >= height) {
                    throw new JSONException("a point is outside the observed screen");
                }
                coordinates.add(new Point((float) x, (float) y));
            }
            if (previousEnd != null && !previousEnd.equals(coordinates.get(0))) {
                throw new JSONException("each segment must start at the preceding segment's endpoint");
            }
            Segment stroke = new Segment((int) duration, coordinates);
            previousEnd = stroke.end();
            result.add(stroke);
        }
        return result;
    }

    private static double number(Object value) throws JSONException {
        if (value instanceof Number n && Double.isFinite(n.doubleValue())) {
            double number = n.doubleValue();
            return number == 0 ? 0 : number;
        }
        throw new JSONException("gesture coordinates and durations must be finite JSON numbers");
    }
}
