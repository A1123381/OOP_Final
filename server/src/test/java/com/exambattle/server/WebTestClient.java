package com.exambattle.server;

import com.exambattle.common.protocol.ErrorCode;
import com.exambattle.common.protocol.Message;
import com.exambattle.common.protocol.MessageCodec;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.payload.ErrorPayload;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 測試用的手機網頁客戶端：POST /api/open、SSE /api/events、POST /api/send（PROTOCOL.md 第 1.1 節）。 */
final class WebTestClient implements AutoCloseable {

    private static final Pattern TOKEN = Pattern.compile("\"token\":\"([0-9a-f]{32})\"");
    private static final int READ_TIMEOUT_SECONDS = 5;

    /** 和手機瀏覽器一樣用 HTTP/1.1；預設的 h2c 升級在有本文的 POST 上會讓伺服器等不到本文。 */
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private final String base;
    private final BlockingQueue<Message> inbox = new LinkedBlockingQueue<>();
    private String token;
    private Stream<String> events;
    private int nextRequest = 1;

    WebTestClient(int port) {
        this.base = "http://127.0.0.1:" + port;
    }

    String token() {
        return token;
    }

    /** 開一條手機連線並接上 SSE。 */
    WebTestClient open() throws Exception {
        openWithoutEvents();
        attach();
        return this;
    }

    /** 只開連線、不接 SSE。 */
    WebTestClient openWithoutEvents() throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/open"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new AssertionError("open 失敗：" + res.statusCode());
        }
        Matcher m = TOKEN.matcher(res.body());
        if (!m.find()) {
            throw new AssertionError("open 沒有回 token：" + res.body());
        }
        token = m.group(1);
        return this;
    }

    /** 接上（或重新接上）SSE 串流；收到的訊息放進 inbox。 */
    void attach() throws Exception {
        HttpResponse<Stream<String>> res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/events?token=" + token))
                .GET().build(), HttpResponse.BodyHandlers.ofLines());
        if (res.statusCode() != 200) {
            throw new AssertionError("events 失敗：" + res.statusCode());
        }
        events = res.body();
        Stream<String> lines = events;
        Thread.ofVirtual().start(() -> {
            try {
                lines.filter(line -> line.startsWith("data: ")).forEach(line -> {
                    try {
                        inbox.add(MessageCodec.decode(line.substring("data: ".length())));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
            } catch (RuntimeException e) {
                // 串流被關閉
            }
        });
    }

    /** 中斷 SSE 串流（模擬手機螢幕關閉），連線本身仍保留。 */
    void detach() {
        if (events != null) {
            events.close();
            events = null;
        }
    }

    /** 送出訊息並回傳 HTTP 狀態碼與 requestId。 */
    int post(String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + "/api/send?token=" + token))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    String send(MessageType type, Object payload) throws Exception {
        String requestId = "w-" + nextRequest++;
        int status = post(MessageCodec.encode(Message.of(type, requestId, payload)));
        if (status != 204) {
            throw new AssertionError("send " + type + " 回 " + status);
        }
        return requestId;
    }

    Message request(MessageType type, Object payload, MessageType expected) throws Exception {
        Message reply = replyTo(send(type, payload));
        if (!reply.is(expected)) {
            throw new AssertionError("預期 " + expected + "，收到 " + MessageCodec.encode(reply));
        }
        return reply;
    }

    ErrorPayload expectError(MessageType type, Object payload, ErrorCode code) throws Exception {
        Message reply = replyTo(send(type, payload));
        if (!reply.is(MessageType.ERROR)) {
            throw new AssertionError("預期 ERROR " + code + "，收到 " + MessageCodec.encode(reply));
        }
        ErrorPayload error = reply.payloadAs(ErrorPayload.class);
        if (error.code() != code) {
            throw new AssertionError("預期 " + code + "，收到 " + error.code() + "：" + error.message());
        }
        return error;
    }

    Message next() throws Exception {
        Message m = inbox.poll(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (m == null) {
            throw new AssertionError("等不到手機網頁的訊息");
        }
        return m;
    }

    Message nextOfType(MessageType type) throws Exception {
        while (true) {
            Message m = next();
            if (m.is(type)) {
                return m;
            }
        }
    }

    private Message replyTo(String requestId) throws Exception {
        while (true) {
            Message m = next();
            if (requestId.equals(m.requestId())) {
                return m;
            }
        }
    }

    /** GET 一個頁面，回傳狀態碼與內容。 */
    HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Override
    public void close() {
        detach();
    }
}
