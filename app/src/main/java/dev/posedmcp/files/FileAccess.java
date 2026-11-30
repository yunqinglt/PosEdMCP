package dev.posedmcp.files;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;

/** Single implementation for both application and root identities. */
final class FileAccess {
    private static final int SAFE_OPEN = OsConstants.O_CLOEXEC | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK;

    static Path resolve(FileRequest request) throws IOException {
        Path requested = Paths.get(request.path);
        rejectVirtual(requested);
        Path path = request.action == FileRequest.Action.CREATE
                ? requested.getParent().toRealPath().resolve(requested.getFileName())
                : requested.toRealPath();
        FileRequest.absolutePath(path.toString());
        rejectVirtual(path);
        return path;
    }

    private static void rejectVirtual(Path path) throws IOException {
        if (path.getParent() == null || path.startsWith("/proc") || path.startsWith("/sys")
                || path.startsWith("/dev")) {
            throw new IOException("Only regular files outside /proc, /sys and /dev are supported: " + path);
        }
    }

    static JSONObject execute(FileRequest request, Path approved) throws Exception {
        boolean changed = false;
        try {
            Path path = resolve(request);
            if (!path.equals(approved)) {
                throw new IOException("Path resolved to " + path + " instead of the approved " + approved
                        + "; request the resolved path explicitly");
            }
            Path parent = path.getParent();
            // Pin the approved directory before opening a child. A renamed or
            // substituted path must not make the request follow a new directory.
            try (Fd dir = new Fd(parent.toString(), SAFE_OPEN | OsConstants.O_RDONLY);
                    ParcelFileDescriptor pinned = ParcelFileDescriptor.dup(dir.fd)) {
                if (!OsConstants.S_ISDIR(Os.fstat(dir.fd).st_mode)) {
                    throw new IOException("Parent is not a directory: " + parent);
                }
                String anchor = "/proc/self/fd/" + pinned.getFd();
                if (!Os.readlink(anchor).equals(parent.toString())) {
                    throw new IOException("Parent directory changed before opening " + path);
                }
                String leaf = anchor + "/" + path.getFileName();
                boolean create = request.action == FileRequest.Action.CREATE;
                boolean read = request.action == FileRequest.Action.READ;
                StructStat prior = create ? null : Os.lstat(leaf);
                if (prior != null && !OsConstants.S_ISREG(prior.st_mode)) {
                    throw new IOException("Not a regular file: " + path);
                }
                int mode = read ? OsConstants.O_RDONLY
                        : request.action == FileRequest.Action.MODIFY ? OsConstants.O_RDWR : OsConstants.O_WRONLY;
                if (create) mode |= OsConstants.O_CREAT | OsConstants.O_EXCL;
                try (Fd file = new Fd(leaf, SAFE_OPEN | mode)) {
                    changed = create;
                    StructStat stat = Os.fstat(file.fd);
                    if (!OsConstants.S_ISREG(stat.st_mode)
                            || (prior != null && (stat.st_dev != prior.st_dev || stat.st_ino != prior.st_ino))) {
                        throw new IOException("File changed while opening " + path);
                    }
                    if (!Os.readlink(anchor).equals(parent.toString())) {
                        throw new IOException("Parent directory changed while opening " + path);
                    }
                    if (read) return read(request, file.fd, stat.st_size);
                    if (stat.st_nlink > 1) throw new IOException("Refusing to modify a file with multiple hard links: " + path);
                    byte[] replacement = request.content;
                    if (request.action == FileRequest.Action.MODIFY) {
                        replacement = splice(request, file.fd, stat);
                    }
                    // From here a failed write can have changed the inode.
                    // Never retry with root after this point.
                    changed = true;
                    for (int at = 0; at < replacement.length;) {
                        int n = Os.pwrite(file.fd, replacement, at, replacement.length - at, at);
                        if (n <= 0) throw new IOException("Write made no progress at byte " + at);
                        at += n;
                    }
                    Os.ftruncate(file.fd, replacement.length);
                    Os.fsync(file.fd);
                    return new JSONObject().put("ok", true).put("size", replacement.length)
                            .put("content_bytes", request.content.length);
                }
            }
        } catch (Exception failure) {
            return failed(failure, changed);
        }
    }

    private static JSONObject read(FileRequest request, FileDescriptor fd, long size) throws Exception {
        if (request.offset > size) throw new IOException("offset exceeds file size " + size);
        int limit = (int) Math.min(request.length, size - request.offset);
        byte[] data = readBytes(fd, request.offset, limit);
        String encoding = request.encoding;
        String content;
        if (encoding.equals("base64")) {
            content = Base64.getEncoder().encodeToString(data);
        } else {
            try {
                content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                encoding = "utf8";
            } catch (CharacterCodingException e) {
                if (!encoding.equals("auto")) {
                    throw new IOException("Read range is not complete UTF-8; use encoding=base64 or auto", e);
                }
                content = Base64.getEncoder().encodeToString(data);
                encoding = "base64";
            }
        }
        long next = request.offset + data.length;
        return new JSONObject().put("ok", true).put("content", content).put("encoding", encoding)
                .put("size", size).put("offset", request.offset).put("bytes_read", data.length)
                .put("next_offset", next).put("eof", next >= size || data.length < limit);
    }

    private static byte[] splice(FileRequest request, FileDescriptor fd, StructStat stat) throws Exception {
        long size = stat.st_size;
        if (request.end > size) throw new IOException("end exceeds file size " + size);
        long resultSize = size - (request.end - request.start) + request.content.length;
        if (size > FileRequest.MAX_WRITE || resultSize > FileRequest.MAX_WRITE) {
            throw new IOException("modify requires the original and resulting file to be at most 1 MiB");
        }
        byte[] original = readBytes(fd, 0, (int) size);
        StructStat current = Os.fstat(fd);
        if (original.length != size || current.st_size != size || current.st_mtime != stat.st_mtime) {
            throw new IOException("File changed while reading the edit range");
        }
        byte[] out = new byte[(int) resultSize];
        int start = (int) request.start, end = (int) request.end;
        System.arraycopy(original, 0, out, 0, start);
        System.arraycopy(request.content, 0, out, start, request.content.length);
        System.arraycopy(original, end, out, start + request.content.length, original.length - end);
        return out;
    }

    private static byte[] readBytes(FileDescriptor fd, long offset, int length) throws Exception {
        byte[] data = new byte[length];
        int at = 0;
        while (at < data.length) {
            int n = Os.pread(fd, data, at, data.length - at, offset + at);
            if (n <= 0) break;
            at += n;
        }
        return at == data.length ? data : Arrays.copyOf(data, at);
    }

    static byte[] readTicket(String path, int limit) throws Exception {
        try (Fd file = new Fd(path, SAFE_OPEN | OsConstants.O_RDONLY)) {
            StructStat stat = Os.fstat(file.fd);
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size > limit) {
                throw new IOException("Invalid file operation ticket: not a regular file within 2 MiB");
            }
            byte[] data = readBytes(file.fd, 0, (int) stat.st_size);
            if (data.length != stat.st_size || Os.fstat(file.fd).st_size != stat.st_size) {
                throw new IOException("File operation ticket changed while being read");
            }
            return data;
        }
    }

    static JSONObject failed(Throwable failure, boolean changed) throws Exception {
        return new JSONObject().put("ok", false).put("error", describe(failure, 0))
                .put("permission_denied", denied(failure)).put("may_have_changed", changed);
    }

    private static boolean denied(Throwable error) {
        for (Throwable next = error; next != null; next = next.getCause()) {
            if (next instanceof AccessDeniedException || next instanceof SecurityException) return true;
            if (next instanceof ErrnoException) {
                int errno = ((ErrnoException) next).errno;
                if (errno == OsConstants.EACCES || errno == OsConstants.EPERM) return true;
            }
        }
        return false;
    }

    private static JSONObject describe(Throwable error, int depth) throws Exception {
        JSONObject out = new JSONObject().put("type", error.getClass().getName())
                .put("message", error.getMessage() == null ? JSONObject.NULL : error.getMessage());
        if (error instanceof ErrnoException) {
            int errno = ((ErrnoException) error).errno;
            out.put("errno", errno).put("errno_name", OsConstants.errnoName(errno));
        }
        if (depth < 8) {
            if (error.getCause() != null) out.put("cause", describe(error.getCause(), depth + 1));
            if (error.getSuppressed().length != 0) {
                JSONArray suppressed = new JSONArray();
                for (Throwable e : error.getSuppressed()) suppressed.put(describe(e, depth + 1));
                out.put("suppressed", suppressed);
            }
        }
        return out;
    }

    private static final class Fd implements AutoCloseable {
        final FileDescriptor fd;
        Fd(String path, int flags) throws ErrnoException { fd = Os.open(path, flags, 0600); }
        @Override public void close() throws ErrnoException { Os.close(fd); }
    }
}
