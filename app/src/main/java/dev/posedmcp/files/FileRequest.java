package dev.posedmcp.files;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

/** Validated file operations. The root worker revalidates the same contract. */
final class FileRequest {
    static final int MAX_READ = 64 * 1024;
    static final int MAX_WRITE = 1024 * 1024;
    enum Action { CREATE, READ, WRITE, MODIFY }

    final Action action;
    final String path, reason, encoding;
    final long offset, start, end;
    final int length;
    final byte[] content;

    private FileRequest(Action action, String path, String reason, String encoding,
            long offset, int length, long start, long end, byte[] content) {
        this.action = action; this.path = path; this.reason = reason; this.encoding = encoding;
        this.offset = offset; this.length = length; this.start = start; this.end = end; this.content = content;
    }

    static FileRequest parse(JSONObject args) throws Exception {
        Action action;
        try { action = Action.valueOf(string(args, "action").toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("action must be create, read, write or modify", e);
        }
        Set<String> specific;
        switch (action) {
            case READ: specific = Set.of("offset", "length"); break;
            case MODIFY: specific = Set.of("start", "end", "content"); break;
            default: specific = Set.of("content");
        }
        for (Iterator<String> keys = args.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!specific.contains(key) && !Set.of("action", "path", "reason", "encoding").contains(key)) {
                throw new IllegalArgumentException("unexpected argument for " + action + ": " + key);
            }
        }
        String path = absolutePath(string(args, "path"));
        String reason = string(args, "reason");
        if (reason.isBlank() || reason.length() > 2000) {
            throw new IllegalArgumentException("reason must contain 1–2000 characters");
        }
        return parsePayload(args, action, path, reason);
    }

    static String absolutePath(String spelling) {
        if (!spelling.startsWith("/") || spelling.length() > 4096
                || spelling.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                || Character.getType(c) == Character.LINE_SEPARATOR
                || Character.getType(c) == Character.PARAGRAPH_SEPARATOR)) {
            throw new IllegalArgumentException("path must be an absolute path without control characters");
        }
        if (spelling.endsWith("/") || spelling.endsWith("/.")) {
            throw new IllegalArgumentException("path must name a file, not a directory");
        }
        ArrayList<String> parts = new ArrayList<>();
        for (String part : spelling.split("/")) {
            if (part.equals("..")) throw new IllegalArgumentException("path cannot contain '..'");
            if (!part.isEmpty() && !part.equals(".")) parts.add(part);
        }
        if (parts.isEmpty()) throw new IllegalArgumentException("a file path is required");
        return "/" + String.join("/", parts);
    }

    private static FileRequest parsePayload(JSONObject args, Action action, String path, String reason) throws Exception {
        String encoding = args.has("encoding") ? string(args, "encoding")
                : action == Action.READ ? "auto" : "utf8";
        if (!encoding.equals("utf8") && !encoding.equals("base64")
                && !(action == Action.READ && encoding.equals("auto"))) {
            throw new IllegalArgumentException("encoding must be utf8 or base64 (read also accepts auto)");
        }
        long offset = 0, start = 0, end = 0;
        int length = MAX_READ;
        byte[] content = new byte[0];
        if (action == Action.READ) {
            if (args.has("offset")) offset = nonnegative(args, "offset");
            if (args.has("length")) {
                long requested = nonnegative(args, "length");
                if (requested < 1 || requested > MAX_READ) {
                    throw new IllegalArgumentException("length must be 1–" + MAX_READ + " bytes");
                }
                length = (int) requested;
            }
        } else {
            if (action != Action.CREATE || args.has("content")) {
                String value = string(args, "content");
                if (value.length() > (MAX_WRITE + 2) / 3 * 4) {
                    throw new IllegalArgumentException("content exceeds the 1 MiB payload limit");
                }
                content = encoding.equals("base64") ? Base64.getDecoder().decode(value) : utf8(value);
                if (content.length > MAX_WRITE) throw new IllegalArgumentException("content exceeds 1 MiB");
            }
            if (action == Action.MODIFY) {
                start = nonnegative(args, "start");
                end = nonnegative(args, "end");
                if (start > end) throw new IllegalArgumentException("start must be <= end");
            }
        }
        return new FileRequest(action, path, reason, encoding, offset, length, start, end, content);
    }

    JSONObject workerArgs() throws Exception {
        JSONObject out = new JSONObject().put("action", action.name().toLowerCase(Locale.ROOT))
                .put("path", path).put("reason", reason);
        if (action == Action.READ) {
            return out.put("offset", offset).put("length", length).put("encoding", encoding);
        }
        out.put("encoding", "base64").put("content", Base64.getEncoder().encodeToString(content));
        if (action == Action.MODIFY) out.put("start", start).put("end", end);
        return out;
    }

    static byte[] utf8(String value) throws CharacterCodingException {
        ByteBuffer buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value));
        byte[] data = new byte[buffer.remaining()];
        buffer.get(data);
        return data;
    }

    static String sha256(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder result = new StringBuilder(64);
        for (byte b : digest) {
            result.append(Character.forDigit((b & 0xff) >>> 4, 16))
                    .append(Character.forDigit(b & 15, 16));
        }
        return result.toString();
    }

    private static String string(JSONObject args, String key) {
        Object value = args.opt(key);
        if (!(value instanceof String)) throw new IllegalArgumentException(key + " must be a string");
        return (String) value;
    }

    private static long nonnegative(JSONObject args, String key) {
        Object value = args.opt(key);
        if (!(value instanceof Integer || value instanceof Long) || ((Number) value).longValue() < 0) {
            throw new IllegalArgumentException(key + " must be a nonnegative integer byte offset or length");
        }
        return ((Number) value).longValue();
    }
}
