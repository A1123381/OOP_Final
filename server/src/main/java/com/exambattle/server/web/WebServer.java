package com.exambattle.server.web;

import com.exambattle.common.protocol.Message;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.payload.ByePayload;
import com.exambattle.common.protocol.payload.LeaveReason;
import com.exambattle.server.ServerContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * 手機網頁（D-046）：用 JDK 內建的 HTTP 伺服器提供手機作答頁面，並把 HTTP 請求轉成
 * 與 Socket 相同的訊息（見 PROTOCOL.md 第 1.1 節）。
 *
 * <ul>
 *   <li>{@code GET /}、{@code GET /join/{代碼}}：手機網頁</li>
 *   <li>{@code POST /api/open}：開一條手機連線，回 {@code {"token":"…"}}</li>
 *   <li>{@code GET /api/events?token=…}：SSE，伺服器送出的訊息</li>
 *   <li>{@code POST /api/send?token=…}：送出一則訊息，回 204</li>
 * </ul>
 */
public final class WebServer implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(WebServer.class.getName());

    /** 同時最多的手機連線數。 */
    static final int MAX_SESSIONS = 500;
    /** 一條連線最多暫存的訊息數；超過時斷線。 */
    static final int MAX_BACKLOG = 2_000;
    /** 單次 POST 本文的上限（字元）；手機不上傳圖片，64 KB 足夠。 */
    static final int MAX_BODY_CHARS = 65_536;

    private static final String PAGE_RESOURCE = "mobile.html";
    private static final Pattern PAGE_PATH = Pattern.compile("/|/join/[A-Za-z0-9]{1,12}/?");
    private static final Pattern TOKEN = Pattern.compile("[0-9a-f]{32}");

    private final WebConfig config;
    private final ServerContext context;
    private final Duration heartbeat;
    private final Duration reconnectGrace;
    private final byte[] page;
    private final Map<String, WebSession> sessions = new ConcurrentHashMap<>();
    private final AtomicLong nextClientNumber = new AtomicLong(1);
    private final AtomicLong nextGuestNumber = new AtomicLong(1);
    private final SecureRandom random = new SecureRandom();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "web-reaper");
        t.setDaemon(true);
        return t;
    });

    private HttpServer http;
    private String publicUrl;

    public WebServer(WebConfig config, ServerContext context) {
        this(config, context, Duration.ofSeconds(15), Duration.ofSeconds(30));
    }

    /** 測試可以縮短心跳與重新連線的等待時間。 */
    public WebServer(WebConfig config, ServerContext context, Duration heartbeat, Duration reconnectGrace) {
        this.config = config;
        this.context = context;
        this.heartbeat = heartbeat;
        this.reconnectGrace = reconnectGrace;
        try (InputStream in = WebServer.class.getResourceAsStream(PAGE_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("找不到手機網頁 " + PAGE_RESOURCE);
            }
            this.page = in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 綁定埠號並開始服務；之後 {@link #publicUrl()} 才有值。 */
    public void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress(config.port()), 0);
        http.createContext("/", this::handlePage);
        http.createContext("/api/", this::handleApi);
        http.setExecutor(executor);
        http.start();
        publicUrl = config.publicUrl() != null ? config.publicUrl()
                : "http://" + WebConfig.guessLanAddress() + ":" + port();
        long period = Math.max(200, Math.min(5_000, reconnectGrace.toMillis() / 4));
        reaper.scheduleAtFixedRate(this::reap, period, period, TimeUnit.MILLISECONDS);
        LOG.info(() -> "手機網頁啟動，埠號 " + port() + "，網址 " + publicUrl);
    }

    /** 實際監聽的埠號。 */
    public int port() {
        return http.getAddress().getPort();
    }

    /** 放進 QR Code 的網址前綴，例如 http://192.168.1.20:8080。 */
    public String publicUrl() {
        return publicUrl;
    }

    /** 目前的手機連線數。 */
    public int sessionCount() {
        return sessions.size();
    }

    /** 下一個訪客編號（負數，D-046）。 */
    long nextGuestId() {
        return -nextGuestNumber.getAndIncrement();
    }

    /** 結束一條手機連線：之後的請求回 404，並以 reason 離開房間（與 Socket 斷線相同）。 */
    void closeSession(WebSession session, LeaveReason reason) {
        if (!session.markClosed()) {
            return;
        }
        sessions.remove(session.token(), session);
        context.disconnect(session, reason);
        LOG.info(() -> "手機連線結束 " + session.describe() + "，原因 " + reason);
    }

    /** 斷線太久（或暫存訊息太多）的連線視為斷線。 */
    private void reap() {
        try {
            for (WebSession session : List.copyOf(sessions.values())) {
                if (session.expired(reconnectGrace)) {
                    closeSession(session, LeaveReason.DISCONNECTED);
                }
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "清除手機連線失敗", e);
        }
    }

    // ---------- HTTP

    private void handlePage(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if (!method.equals("GET") && !method.equals("HEAD")) {
                respond(exchange, 405, "text/plain", "Method Not Allowed");
                return;
            }
            if (!PAGE_PATH.matcher(path).matches()) {
                respond(exchange, 404, "text/plain", "Not Found");
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            if (method.equals("HEAD")) {
                exchange.sendResponseHeaders(200, -1);
                return;
            }
            exchange.sendResponseHeaders(200, page.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(page);
            }
        }
    }

    private void handleApi(HttpExchange exchange) throws IOException {
        try (exchange) {
            switch (exchange.getRequestURI().getPath()) {
                case "/api/open" -> {
                    if (requireMethod(exchange, "POST")) {
                        open(exchange);
                    }
                }
                case "/api/events" -> {
                    if (requireMethod(exchange, "GET")) {
                        events(exchange);
                    }
                }
                case "/api/send" -> {
                    if (requireMethod(exchange, "POST")) {
                        send(exchange);
                    }
                }
                default -> respond(exchange, 404, "text/plain", "Not Found");
            }
        } catch (IOException e) {
            // 手機斷線
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "處理手機網頁請求失敗", e);
        }
    }

    private void open(HttpExchange exchange) throws IOException {
        if (sessions.size() >= MAX_SESSIONS) {
            respond(exchange, 503, "text/plain", "Too Many Connections");
            return;
        }
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        String clientId = "w-" + nextClientNumber.getAndIncrement();
        WebSession session = new WebSession(token, clientId, String.valueOf(exchange.getRemoteAddress()), context,
                this);
        sessions.put(token, session);
        LOG.info(() -> "新手機連線 " + session.describe());
        respond(exchange, 200, "application/json", "{\"token\":\"" + token + "\"}");
    }

    private void events(HttpExchange exchange) throws IOException {
        WebSession session = session(exchange);
        if (session == null) {
            respond(exchange, 404, "text/plain", "Unknown Token");
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            session.stream(out, heartbeat);
        }
    }

    private void send(HttpExchange exchange) throws IOException {
        WebSession session = session(exchange);
        if (session == null) {
            respond(exchange, 404, "text/plain", "Unknown Token");
            return;
        }
        String body = readBody(exchange);
        if (body == null) {
            respond(exchange, 413, "text/plain", "Payload Too Large");
            return;
        }
        if (body.isBlank() || session.handle(body.strip())) {
            exchange.sendResponseHeaders(204, -1);
        } else {
            respond(exchange, 404, "text/plain", "Unknown Token");
        }
    }

    private WebSession session(HttpExchange exchange) {
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null) {
            return null;
        }
        for (String part : query.split("&")) {
            if (part.startsWith("token=")) {
                String token = part.substring("token=".length());
                if (TOKEN.matcher(token).matches()) {
                    WebSession session = sessions.get(token);
                    return session == null || session.isClosed() ? null : session;
                }
            }
        }
        return null;
    }

    /** 讀取 POST 本文；超過上限時回傳 null。 */
    private static String readBody(HttpExchange exchange) throws IOException {
        StringBuilder body = new StringBuilder();
        try (Reader reader = new InputStreamReader(exchange.getRequestBody(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[4096];
            int n;
            while ((n = reader.read(buffer)) != -1) {
                body.append(buffer, 0, n);
                if (body.length() > MAX_BODY_CHARS) {
                    return null;
                }
            }
        }
        return body.toString();
    }

    private static boolean requireMethod(HttpExchange exchange, String method) throws IOException {
        if (exchange.getRequestMethod().equals(method)) {
            return true;
        }
        respond(exchange, 405, "text/plain", "Method Not Allowed");
        return false;
    }

    private static void respond(HttpExchange exchange, int status, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    // ---------- 關閉

    /** 伺服器關閉：通知所有手機連線（BYE，SERVER_SHUTDOWN）後停止。 */
    @Override
    public void close() {
        reaper.shutdownNow();
        if (http == null) {
            return;
        }
        Message bye = Message.of(MessageType.BYE, null, new ByePayload(ByePayload.SERVER_SHUTDOWN));
        for (WebSession session : List.copyOf(sessions.values())) {
            session.send(bye);
            closeSession(session, LeaveReason.DISCONNECTED);
        }
        // 讓串流有一點時間送出 BYE
        http.stop(1);
        executor.shutdownNow();
        LOG.info("手機網頁已關閉");
    }
}
