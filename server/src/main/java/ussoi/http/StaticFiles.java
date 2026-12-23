package ussoi.http;

import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * The built web UI. Its files are read on a thread pool of their own, never on an event loop. They stay in memory, so
 * that many slow downloads share one copy.
 */
public final class StaticFiles {
    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"), Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"), Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json"), Map.entry("map", "application/json"),
            Map.entry("webmanifest", "application/manifest+json"), Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
            Map.entry("webp", "image/webp"), Map.entry("ico", "image/x-icon"), Map.entry("woff", "font/woff"),
            Map.entry("woff2", "font/woff2"), Map.entry("wasm", "application/wasm"),
            Map.entry("txt", "text/plain; charset=utf-8"));
    private static final Logger log = LoggerFactory.getLogger(StaticFiles.class);

    private record Loaded(FileTime changed, long size, byte[] content) {}

    private final Map<Path, Loaded> loaded = new ConcurrentHashMap<>();
    private final Path root;
    private final Executor reader;

    public StaticFiles(Path root, Executor reader) {
        this.root = root;
        this.reader = reader;
    }

    /** path is already decoded and has no query. */
    CompletableFuture<FullHttpResponse> serve(String path) {
        return CompletableFuture.supplyAsync(() -> read(path), reader);
    }

    private FullHttpResponse read(String path) {
        try {
            Path file = resolve(path);
            if (file == null && !lastSegment(path).contains(".")) file = resolve("/index.html");  // a page of the UI
            if (file == null) {
                return Http.text(404, resolve("/index.html") == null
                        ? "The web UI is not built. Run \"npm install\" and \"npm run build\" in web/." : "Not found");
            }
            String name = file.getFileName().toString();
            String type = TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream");
            FullHttpResponse response = Http.response(200, type, content(file));
            // Vite puts a content hash in every name under assets/.
            boolean hashed = path.startsWith("/assets/") && !name.equals("index.html");
            response.headers().set(HttpHeaderNames.CACHE_CONTROL,
                    hashed ? "public, max-age=31536000, immutable" : "no-cache");
            return response;
        } catch (IOException e) {
            log.warn("cannot read a web file: {}", e.toString());
            return Http.text(500, "Cannot read the file");
        }
    }

    private byte[] content(Path file) throws IOException {
        BasicFileAttributes now = Files.readAttributes(file, BasicFileAttributes.class);
        Loaded known = loaded.get(file);
        if (known == null || known.size != now.size() || !known.changed.equals(now.lastModifiedTime())) {
            known = new Loaded(now.lastModifiedTime(), now.size(), Files.readAllBytes(file));
            loaded.put(file, known);
        }
        return known.content;
    }

    /** The file inside the root, or null. Links that lead outside do not count. */
    private Path resolve(String path) throws IOException {
        try {
            Path file = root.resolve(path.equals("/") ? "index.html" : path.replaceFirst("^/+", ""));
            if (!Files.isRegularFile(file)) return null;
            Path real = file.toRealPath();
            return real.startsWith(root.toRealPath()) ? real : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static String lastSegment(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
