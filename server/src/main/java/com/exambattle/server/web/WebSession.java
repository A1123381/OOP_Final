package com.exambattle.server.web;

import com.exambattle.common.protocol.ErrorCode;
import com.exambattle.common.protocol.Message;
import com.exambattle.common.protocol.MessageCodec;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.Protocol;
import com.exambattle.common.protocol.ProtocolException;
import com.exambattle.common.protocol.payload.ErrorPayload;
import com.exambattle.common.protocol.payload.GuestLoginRequest;
import com.exambattle.common.protocol.payload.LeaveReason;
import com.exambattle.common.protocol.payload.LoginOk;
import com.exambattle.common.protocol.payload.UserInfo;
import com.exambattle.server.ServerContext;
import com.exambattle.server.Session;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 一條手機網頁連線（D-046）。對房間與競賽來說和 Socket 連線一樣是 {@link Session}，
 * 只是訊息從 HTTP POST 進來、從 SSE 送出去。
 *
 * <p>送出的訊息先放進佇列，由目前接上的 SSE 串流寫出；串流暫時斷線時訊息留在佇列中，
 * 重新接上後繼續送。多久沒接上就斷線由 {@link WebServer} 判斷。
 */
final class WebSession implements Session {

    private static final Logger LOG = Logger.getLogger(WebSession.class.getName());

    /** 放進佇列表示「送完前面的訊息後結束串流」；以參考相等判斷。 */
    private static final Message CLOSE_SIGNAL = Message.empty(MessageType.BYE, null);
    private static final byte[] HEARTBEAT = ": ping\n\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] RETRY = "retry: 2000\n\n".getBytes(StandardCharsets.UTF_8);

    private final String token;
    private final String clientId;
    private final String remote;
    private final ServerContext context;
    private final WebServer server;
    private final LinkedBlockingDeque<Message> outbox = new LinkedBlockingDeque<>();
    /** 同一條連線的請求依序處理，與 Socket 連線逐行處理相同。 */
    private final ReentrantLock handling = new ReentrantLock();

    /** 以下三個欄位由 streamLock 保護。 */
    private final Object streamLock = new Object();
    private int streamGeneration;
    private boolean attached;
    private long detachedAtNanos = System.nanoTime();

    private volatile UserInfo user;
    private volatile boolean closed;
    /** 暫存的訊息太多（串流斷線太久或網路太慢），等 WebServer 斷線。 */
    private volatile boolean overflow;

    WebSession(String token, String clientId, String remote, ServerContext context, WebServer server) {
        this.token = token;
        this.clientId = clientId;
        this.remote = remote;
        this.context = context;
        this.server = server;
    }

    String token() {
        return token;
    }

    @Override
    public String clientId() {
        return clientId;
    }

    @Override
    public UserInfo user() {
        return user;
    }

    @Override
    public void bindUser(UserInfo user) {
        this.user = user;
        LOG.info(() -> "手機登入 " + describe());
    }

    /** 將訊息排入佇列，不會阻塞；可在共用鎖內由任何執行緒呼叫。 */
    @Override
    public void send(Message message) {
        if (closed || overflow) {
            return;
        }
        if (outbox.size() >= WebServer.MAX_BACKLOG) {
            overflow = true;
            return;
        }
        outbox.add(message);
    }

    // ---------- 收訊息（POST /api/send）

    /** 處理一則訊息；回傳 false 表示這條連線已經結束。 */
    boolean handle(String line) {
        handling.lock();
        try {
            if (closed) {
                return false;
            }
            Message message;
            try {
                message = MessageCodec.decode(line);
            } catch (ProtocolException e) {
                sendError(e.requestId(), e.code(), e.getMessage());
                return true;
            }
            dispatch(message);
            return true;
        } finally {
            handling.unlock();
        }
    }

    private void dispatch(Message message) {
        String requestId = message.requestId();
        Optional<MessageType> type = MessageType.fromWire(message.type()).filter(MessageType::isClientSendable);
        if (type.isEmpty()) {
            sendError(requestId, ErrorCode.UNKNOWN_TYPE, "不支援的訊息類型: " + message.type());
            return;
        }
        try {
            switch (type.get()) {
                case PING -> send(Message.empty(MessageType.PONG, requestId));
                case PONG -> {
                    // 心跳回應，不需處理
                }
                case BYE -> server.closeSession(this, LeaveReason.BYE);
                case LOGIN -> context.auth().login(this, message);
                case GUEST_LOGIN -> guestLogin(message);
                case JOIN_ROOM, LEAVE_ROOM, GET_ROOM -> {
                    requireLoggedIn(requestId);
                    context.roomHandler().handle(this, type.get(), message);
                }
                case SUBMIT_ANSWER -> {
                    requireLoggedIn(requestId);
                    context.game().handle(this, type.get(), message);
                }
                case GET_IMAGE -> {
                    requireLoggedIn(requestId);
                    context.bank().handle(this, type.get(), message);
                }
                // 手機網頁只用來加入房間與參加競賽（D-046）
                default -> sendError(requestId, ErrorCode.UNKNOWN_TYPE, "手機網頁不支援 " + type.get());
            }
        } catch (ProtocolException e) {
            sendError(e.requestId(), e.code(), e.getMessage());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "處理手機訊息失敗 " + describe(), e);
            sendError(requestId, ErrorCode.INTERNAL, "伺服器內部錯誤");
        }
    }

    /** 訪客登入；不在房間時可以再送一次改暱稱（userId 不變）。 */
    private void guestLogin(Message message) throws ProtocolException {
        String requestId = message.requestId();
        GuestLoginRequest request = message.payloadAs(GuestLoginRequest.class);
        String nickname = nickname(request == null ? null : request.nickname(), requestId);
        UserInfo guest;
        synchronized (context.rooms().lock()) {
            UserInfo current = user;
            if (current != null && !Protocol.isGuest(current.userId())) {
                throw new ProtocolException(ErrorCode.ALREADY_LOGGED_IN, "你已經用帳號登入", requestId);
            }
            if (current != null && context.rooms().roomOf(this).isPresent()) {
                throw new ProtocolException(ErrorCode.ALREADY_IN_ROOM, "已在房間內，不能改暱稱", requestId);
            }
            long id = current != null ? current.userId() : server.nextGuestId();
            guest = new UserInfo(id, Protocol.GUEST_USERNAME_PREFIX + (-id), nickname);
            bindUser(guest);
        }
        send(Message.of(MessageType.LOGIN_OK, requestId, new LoginOk(guest, List.of(), false)));
    }

    /** 暱稱規則與顯示名稱相同：去除前後空白後 1–32 字元，不可含控制字元。 */
    static String nickname(String raw, String requestId) throws ProtocolException {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > Protocol.MAX_DISPLAY_NAME_CHARS) {
            throw new ProtocolException(ErrorCode.INVALID_PAYLOAD,
                    "暱稱長度必須為 1–" + Protocol.MAX_DISPLAY_NAME_CHARS + " 字元", requestId);
        }
        if (name.chars().anyMatch(Character::isISOControl)) {
            throw new ProtocolException(ErrorCode.INVALID_PAYLOAD, "暱稱不可含控制字元", requestId);
        }
        return name;
    }

    private void requireLoggedIn(String requestId) throws ProtocolException {
        if (user == null) {
            throw new ProtocolException(ErrorCode.NOT_LOGGED_IN, "請先輸入暱稱或登入", requestId);
        }
    }

    private void sendError(String requestId, ErrorCode code, String text) {
        send(Message.of(MessageType.ERROR, requestId, new ErrorPayload(code, text)));
    }

    // ---------- 送訊息（GET /api/events，SSE）

    /**
     * 接上一條 SSE 串流並持續寫出訊息，直到串流斷線、被新的串流取代或連線結束。
     * 寫出失敗的訊息放回佇列最前面，下一條串流接上後再送。
     */
    void stream(OutputStream out, Duration heartbeat) throws IOException {
        int generation;
        synchronized (streamLock) {
            generation = ++streamGeneration;
            attached = true;
        }
        try {
            out.write(RETRY);
            out.flush();
            while (isCurrent(generation)) {
                Message message = outbox.pollFirst(heartbeat.toMillis(), TimeUnit.MILLISECONDS);
                if (message == null) {
                    out.write(HEARTBEAT);
                    out.flush();
                    continue;
                }
                if (message == CLOSE_SIGNAL) {
                    break;
                }
                if (!isCurrent(generation)) {
                    outbox.addFirst(message);
                    break;
                }
                try {
                    out.write(("data: " + MessageCodec.encode(message) + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException e) {
                    outbox.addFirst(message);
                    throw e;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (streamLock) {
                if (generation == streamGeneration) {
                    attached = false;
                    detachedAtNanos = System.nanoTime();
                }
            }
        }
    }

    /** 這條串流是否仍是最新的一條；連線結束時由佇列中的 CLOSE_SIGNAL 讓串流送完剩下的訊息再停。 */
    private boolean isCurrent(int generation) {
        synchronized (streamLock) {
            return generation == streamGeneration;
        }
    }

    /** 串流沒有接上的時間是否已超過 grace（從未接上時從建立連線起算），或暫存訊息太多。 */
    boolean expired(Duration grace) {
        if (overflow) {
            return true;
        }
        synchronized (streamLock) {
            return !attached && System.nanoTime() - detachedAtNanos > grace.toNanos();
        }
    }

    /** 標記為已結束；回傳 false 表示之前已經結束。之後不再收訊息，目前的串流送完佇列中的訊息後關閉。 */
    boolean markClosed() {
        synchronized (streamLock) {
            if (closed) {
                return false;
            }
            closed = true;
        }
        outbox.add(CLOSE_SIGNAL);
        return true;
    }

    boolean isClosed() {
        return closed;
    }

    String describe() {
        UserInfo u = user;
        return clientId + (u == null ? "" : "（" + u.username() + "，" + u.displayName() + "）") + " " + remote;
    }
}
