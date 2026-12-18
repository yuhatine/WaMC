package cv.yuhtine.wamc.core;

import cv.yuhtine.wamc.util.Text;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/** A parsed HTTP request plus response helpers (HTTP/1.1, keep-alive, chunked bodies). */
public final class HttpCall {

    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    public final String method;
    public final String path;
    public final String queryString;
    public final Map<String, String> headers;
    public final Map<String, String> query;
    public final Map<String, String> form;
    public final byte[] body;
    public final Socket socket;

    private final InputStream in;
    private final OutputStream out;
    private final boolean keepAlive;
    private boolean upgraded;

    private HttpCall(String method, String path, String queryString, Map<String, String> headers,
                     Map<String, String> query, Map<String, String> form, byte[] body,
                     Socket socket, InputStream in, OutputStream out, boolean keepAlive) {
        this.method = method;
        this.path = path;
        this.queryString = queryString;
        this.headers = headers;
        this.query = query;
        this.form = form;
        this.body = body;
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.keepAlive = keepAlive;
    }

    // ------------------------------------------------------------------ parsing

    public static HttpCall read(Socket socket, InputStream rawIn, OutputStream out) throws IOException {
        BufferedInputStream in = rawIn instanceof BufferedInputStream buffered
                ? buffered : new BufferedInputStream(rawIn, 8192);

        ByteArrayOutputStream head = new ByteArrayOutputStream(512);
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) return null;
            head.write(b);
            if (head.size() > MAX_HEADER_BYTES) throw new IOException("header too large");
            state = switch (state) {
                case 0 -> b == '\r' ? 1 : 0;
                case 1 -> b == '\n' ? 2 : 0;
                case 2 -> b == '\r' ? 3 : 0;
                default -> b == '\n' ? 4 : 0;
            };
        }

        String headText = head.toString(StandardCharsets.ISO_8859_1);
        String[] lines = headText.split("\r\n");
        if (lines.length == 0) return null;
        String[] requestLine = lines[0].split(" ");
        if (requestLine.length < 2) return null;

        String method = requestLine[0].toUpperCase(Locale.ROOT);
        String target = requestLine[1];
        String version = requestLine.length > 2 ? requestLine[2] : "HTTP/1.1";

        String path = target;
        String queryString = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            queryString = target.substring(q + 1);
        }
        path = Text.urlDecode(path);

        java.util.LinkedHashMap<String, String> headers = new java.util.LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    line.substring(colon + 1).trim());
        }

        String connection = headers.getOrDefault("connection", "");
        boolean keepAlive = version.equalsIgnoreCase("HTTP/1.1")
                ? !connection.toLowerCase(Locale.ROOT).contains("close")
                : connection.toLowerCase(Locale.ROOT).contains("keep-alive");

        if ("100-continue".equalsIgnoreCase(headers.getOrDefault("expect", ""))) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        byte[] body = readBody(in, headers);
        Map<String, String> form = Map.of();
        String contentType = headers.getOrDefault("content-type", "").toLowerCase(Locale.ROOT);
        if (contentType.startsWith("application/x-www-form-urlencoded")) {
            form = Text.query(new String(body, StandardCharsets.UTF_8));
        }

        return new HttpCall(method, path, queryString, headers, Text.query(queryString), form,
                body, socket, in, out, keepAlive);
    }

    private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String transferEncoding = headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT);
        if (transferEncoding.contains("chunked")) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) break;
                int semicolon = sizeLine.indexOf(';');
                String hex = (semicolon >= 0 ? sizeLine.substring(0, semicolon) : sizeLine).trim();
                if (hex.isEmpty()) break;
                int size;
                try {
                    size = Integer.parseInt(hex, 16);
                } catch (NumberFormatException e) {
                    throw new IOException("invalid chunk size: " + hex);
                }
                if (size == 0) {
                    readLine(in); // trailing CRLF
                    break;
                }
                if (buffer.size() + size > MAX_BODY_BYTES) throw new IOException("body too large");
                buffer.write(readExactly(in, size));
                readLine(in); // CRLF after chunk
            }
            return buffer.toByteArray();
        }

        String contentLength = headers.get("content-length");
        if (contentLength == null) return new byte[0];
        int length;
        try {
            length = Integer.parseInt(contentLength.trim());
        } catch (NumberFormatException e) {
            return new byte[0];
        }
        if (length <= 0) return new byte[0];
        if (length > MAX_BODY_BYTES) throw new IOException("body too large");
        return readExactly(in, length);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(32);
        int previous = -1;
        while (true) {
            int b = in.read();
            if (b < 0) return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.ISO_8859_1);
            if (previous == '\r' && b == '\n') {
                String value = buffer.toString(StandardCharsets.ISO_8859_1);
                return value.isEmpty() ? value : value.substring(0, value.length() - 1);
            }
            buffer.write(b);
            previous = b;
            if (buffer.size() > 8192) throw new IOException("line too long");
        }
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new IOException("unexpected end of stream");
            offset += read;
        }
        return data;
    }

    // ------------------------------------------------------------------ accessors

    public String header(String name) {
        return headers.getOrDefault(name.toLowerCase(Locale.ROOT), "");
    }

    public String query(String name) {
        return query.getOrDefault(name, "");
    }

    /** Query value first, then form body value. */
    public String param(String name) {
        String value = query.get(name);
        if (value != null && !value.isEmpty()) return value;
        return form.getOrDefault(name, "");
    }

    public String bodyText() {
        return new String(body, StandardCharsets.UTF_8);
    }

    public String remoteAddress() {
        return socket.getRemoteSocketAddress() == null ? "?" : socket.getRemoteSocketAddress().toString();
    }

    public boolean isWebSocketUpgrade() {
        return "websocket".equalsIgnoreCase(header("upgrade"))
                && header("connection").toLowerCase(Locale.ROOT).contains("upgrade");
    }

    public String webSocketKey() {
        return header("sec-websocket-key");
    }

    boolean keepAlive() {
        return keepAlive;
    }

    boolean upgraded() {
        return upgraded;
    }

    void markUpgraded() {
        upgraded = true;
    }

    InputStream input() {
        return in;
    }

    OutputStream output() {
        return out;
    }

    // ------------------------------------------------------------------ responses

    public void json(int status, String json) throws IOException {
        respond(status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    public void text(int status, String text) throws IOException {
        respond(status, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    public void empty(int status) throws IOException {
        respond(status, "text/plain; charset=utf-8", new byte[0]);
    }

    public void respond(int status, String contentType, byte[] payload) throws IOException {
        if (upgraded) return;
        byte[] data = payload == null ? new byte[0] : payload;
        StringBuilder sb = new StringBuilder(192);
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(data.length).append("\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Headers: Authorization, X-WaMC-Token, Content-Type\r\n");
        sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!"HEAD".equals(method) && data.length > 0) {
            out.write(data);
        }
        out.flush();
    }

    private static String reason(int status) {
        return switch (status) {
            case 101 -> "Switching Protocols";
            case 200 -> "OK";
            case 201 -> "Created";
            case 204 -> "No Content";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 413 -> "Payload Too Large";
            case 429 -> "Too Many Requests";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            default -> "Status";
        };
    }
}