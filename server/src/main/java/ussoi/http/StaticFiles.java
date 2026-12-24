package ussoi.http;

import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.zip.GZIPOutputStream;

/**
 * The built web UI. Its files are read on a thread pool of their own, never on an event loop. They stay in memory, so
 * that many slow downloads share one copy, text also as gzip, which takes a third of the bandwidth.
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
    /** The other types are compressed already. */
    private static final Set<String> COMPRESSIBLE = Set.of("html", "js", "mjs", "css", "json", "map", "webmanifest", "svg", "wasm", "txt");
    private static final Logger log = LoggerFactory.getLogger(StaticFiles.class);

    /**
     * One file in memory. It is read again when its time or size changes.
     *
     * @param gzip null if the type is not worth it
     */
    private record Loaded(FileTime changed, long size, byte[] content, byte[] gzip) {}

    private final Map<Path, Loaded> loaded = new ConcurrentHashMap<>();
    private final Path root;
    private final Executor reader;

    /**
     * @param root folder of the built web UI; it may be missing or change while the server runs
     * @param reader threads that may block
     */
    public StaticFiles(Path root, Executor reader) {
        this.root = root;
        this.reader = reader;
    }

    /**
     * The answer for a path of the web UI. A path without a dot in its last part is a page of the UI and gets
     * index.html.
     *
     * @param path already decoded and without a query
     * @param acceptEncoding value of the Accept-Encoding header, may be empty
     */
    CompletableFuture<FullHttpResponse> serve(String path, String acceptEncoding) {
        return CompletableFuture.supplyAsync(() -> read(path, acceptEncoding), reader);
    }

    private FullHttpResponse read(String path, String acceptEncoding) {
        try {
            Path file = resolve(path);
            if (file == null && !lastSegment(path).contains(".")) file = resolve("/index.html");  // a page of the UI
            if (file == null) {
                return HttpResponses.text(404, resolve("/index.html") == null
                        ? "The web UI is not built. Run \"npm install\" and \"npm run build\" in web/." : "Not found");
            }
            String name = file.getFileName().toString();
            String extension = name.substring(name.lastIndexOf('.') + 1);
            Loaded found = load(file, COMPRESSIBLE.contains(extension));
            boolean gzip = found.gzip != null && takesGzip(acceptEncoding);
            FullHttpResponse response = HttpResponses.response(200,
                    TYPES.getOrDefault(extension, "application/octet-stream"),
                    gzip ? found.gzip : found.content);
            if (found.gzip != null) response.headers().set(HttpHeaderNames.VARY, HttpHeaderNames.ACCEPT_ENCODING);
            if (gzip) response.headers().set(HttpHeaderNames.CONTENT_ENCODING, HttpHeaderValues.GZIP);
            // Vite puts a content hash in every name under assets/.
            boolean hashed = path.startsWith("/assets/") && !name.equals("index.html");
            response.headers().set(HttpHeaderNames.CACHE_CONTROL,
                    hashed ? "public, max-age=31536000, immutable" : "no-cache");
            return response;
        } catch (IOException e) {
            log.warn("cannot read a web file: {}", e.toString());
            return HttpResponses.text(500, "Cannot read the file");
        }
    }

    private Loaded load(Path file, boolean compress) throws IOException {
        BasicFileAttributes now = Files.readAttributes(file, BasicFileAttributes.class);
        Loaded known = loaded.get(file);
        if (known == null || known.size != now.size() || !known.changed.equals(now.lastModifiedTime())) {
            loaded.keySet().removeIf(old -> !Files.exists(old));  // a new build has new names under assets/
            byte[] content = Files.readAllBytes(file);
            known = new Loaded(now.lastModifiedTime(), now.size(), content, compress ? gzip(content) : null);
            loaded.put(file, known);
        }
        return known;
    }

    private static byte[] gzip(byte[] content) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream(content.length / 3 + 64);
        try (GZIPOutputStream out = new GZIPOutputStream(result)) {
            out.write(content);
        }
        return result.toByteArray();
    }

    /** True if the header names gzip and does not switch it off with {@code q=0}. */
    private static boolean takesGzip(String acceptEncoding) {
        for (String offer : acceptEncoding.split(",")) {
            String[] parts = offer.strip().split("\\s*;\\s*", 2);
            if (parts[0].equalsIgnoreCase("gzip")) return parts.length < 2 || !parts[1].matches("[qQ]=0(\\.0*)?");
        }
        return false;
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
