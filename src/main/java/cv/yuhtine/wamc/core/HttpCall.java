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

/** A parsed HTTP/1.1 request plus response helpers. Input is validated defensively. */
public final class HttpCall {

    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_HEADER_COUNT = 100;
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int MAX_TARGET_LENGTH = 2048;
    private static final int MAX_QUERY_LENGTH = 4096;
    private static final int MAX_LINE_LENGTH = 8192;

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

    /** Protocol-level error that should be answered with a plain HTTP status. */
    public static final class HttpErrorException extends IOException {
        public final int status;

        public HttpErrorException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ------------------------------------------------------------------ parsing

    public static HttpCall read(Socket socket, InputStream rawIn, OutputStream out) throws IOException {
        BufferedInputStream in = rawIn instanceof BufferedInputStream buffered
                ? buffered : new BufferedInputStream(rawIn, 8192);

        byte[] headerBytes = readHead(in);
        if (headerBytes == null) return null;

        String headText = new String(headerBytes, StandardCharsets.ISO_8859_1);
        String[] lines = headText.split("\r\n");
        if (lines.length == 0 || lines[0].isEmpty()) {
            throw new HttpErrorException(400, "empty request line");
        }

        String[] requestLine = lines[0].split(" ");
        if (requestLine.length < 2 || requestLine.length > 3) {
            throw new HttpErrorException(400, "malformed request line");
        }
        String method = requestLine[0];
        if (!method.matches("[A-Z]{1,10}")) {
            throw new HttpErrorException(400, "invalid method");
        }
        String version = requestLine.length > 2 ? requestLine[2] : "HTTP/1.1";
        if (!version.equals("HTTP/1.1") && !version.equals("HTTP/1.0")) {
            throw new HttpErrorException(505, "HTTP version not supported");
        }

        String target = requestLine[1];
        if (target.length() > MAX_TARGET_LENGTH) {
            throw new HttpErrorException(414, "request target too long");
        }
        // Absolute-form (proxy style): strip scheme and authority.
        if (target.startsWith("http://") || target.startsWith("https://")) {
            int slash = target.indexOf('/', target.indexOf("://") + 3);
            target = slash < 0 ? "/" : target.substring(slash);
        }
        if (!target.startsWith("/") && !target.equals("*")) {
            throw new HttpErrorException(400, "invalid request target");
        }
        for (int i = 0; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c <= 0x20 || c == 0x7f) throw new HttpErrorException(400, "control character in target");
        }

        String path = target;
        String queryString = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            queryString = target.substring(q + 1);
        }
        if (queryString.length() > MAX_QUERY_LENGTH) {
            throw new HttpErrorException(414, "query string too long");
        }
        path = Text.urlDecode(path);

        java.util.LinkedHashMap<String, String> headers = new java.util.LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new HttpErrorException(400, "malformed header");
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if (!name.matches("[a-z0-9!#$%&'*+.^_`|~-]+")) {
                throw new HttpErrorException(400, "invalid header name");
            }
            String value = line.substring(colon + 1).trim();
            if (value.length() > MAX_LINE_LENGTH) throw new HttpErrorException(431, "header value too long");
            if (headers.size() >= MAX_HEADER_COUNT) throw new HttpErrorException(431, "too many headers");
            headers.put(name, value);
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

    /** Reads up to the CRLFCRLF terminator. Returns {@code null} on a clean EOF. */
    private static byte[] readHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream(512);
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) {
                if (head.size() == 0) return null;
                throw new HttpErrorException(400, "unexpected end of headers");
            }
            head.write(b);
            if (head.size() > MAX_HEADER_BYTES) throw new HttpErrorException(431, "headers too large");
            state = switch (state) {
                case 0 -> b == '\r' ? 1 : 0;
                case 1 -> b == '\n' ? 2 : 0;
                case 2 -> b == '\r' ? 3 : 0;
                default -> b == '\n' ? 4 : 0;
            };
        }
        return head.toByteArray();
    }

    private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String transferEncoding = headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT);
        if (transferEncoding.contains("chunked")) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) throw new HttpErrorException(400, "truncated chunked body");
                int semicolon = sizeLine.indexOf(';');
                String hex = (semicolon >= 0 ? sizeLine.substring(0, semicolon) : sizeLine).trim();
                if (hex.isEmpty()) throw new HttpErrorException(400, "invalid chunk size");
                int size;
                try {
                    size = Integer.parseInt(hex, 16);
                } catch (NumberFormatException e) {
                    throw new HttpErrorException(400, "invalid chunk size");
                }
                if (size < 0) throw new HttpErrorException(400, "invalid chunk size");
                if (size == 0) {
                    readLine(in); // trailing CRLF
                    break;
                }
                if (buffer.size() + size > MAX_BODY_BYTES) throw new HttpErrorException(413, "body too large");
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
            throw new HttpErrorException(400, "invalid Content-Length");
        }
        if (length < 0) throw new HttpErrorException(400, "invalid Content-Length");
        if (length == 0) return new byte[0];
        if (length > MAX_BODY_BYTES) throw new HttpErrorException(413, "body too large");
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
            if (buffer.size() > MAX_LINE_LENGTH) throw new HttpErrorException(400, "line too long");
        }
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new HttpErrorException(400, "unexpected end of stream");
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
        respond(status, contentType, payload, Map.of());
    }

    public void respond(int status, String contentType, byte[] payload, Map<String, String> extraHeaders)
            throws IOException {
        if (upgraded) return;
        byte[] data = payload == null ? new byte[0] : payload;
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(data.length).append("\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Headers: Authorization, X-WaMC-Token, Content-Type\r\n");
        sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
        sb.append("Cache-Control: no-store\r\n");
        for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
            sb.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
        }
        sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!"HEAD".equals(method) && data.length > 0) {
            out.write(data);
        }
        out.flush();
    }

    /** Writes a minimal error response on a raw stream (used before a call could be parsed). */
    static void writeError(OutputStream out, int status, String message) {
        try {
            String json = "{\"ok\":false,\"error\":\"" + message.replace("\"", "'") + "\"}";
            byte[] data = json.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + data.length + "\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(data);
            out.flush();
        } catch (IOException ignored) {
            // peer already gone
        }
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
            case 414 -> "URI Too Long";
            case 426 -> "Upgrade Required";
            case 429 -> "Too Many Requests";
            case 431 -> "Request Header Fields Too Large";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            case 505 -> "HTTP Version Not Supported";
            default -> "Status";
        };
    }
}