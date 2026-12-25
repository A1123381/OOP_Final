package com.exambattle.server.handler;

import com.exambattle.common.protocol.ErrorCode;
import com.exambattle.common.protocol.Message;
import com.exambattle.common.protocol.MessageType;
import com.exambattle.common.protocol.ProtocolException;
import com.exambattle.common.protocol.game.GameRecordRef;
import com.exambattle.server.Session;
import com.exambattle.server.game.GameRecordService;

/**
 * 處理 LIST_GAME_RECORDS、GET_GAME_RECORD、DELETE_GAME_RECORD（v0.12，D-047）。呼叫端須保證已登入。
 * 只碰資料庫，不持有房間的共用鎖。
 */
public final class GameRecordHandler {

    private final GameRecordService records;

    public GameRecordHandler(GameRecordService records) {
        this.records = records;
    }

    public void handle(Session session, MessageType type, Message message) throws ProtocolException {
        String requestId = message.requestId();
        long userId = session.user().userId();
        Message reply = switch (type) {
            case LIST_GAME_RECORDS -> Message.of(MessageType.GAME_RECORDS, requestId, records.list(userId));
            case GET_GAME_RECORD -> Message.of(MessageType.GAME_RECORD, requestId,
                    records.find(userId, recordId(message)).orElseThrow(() -> notFound(requestId)));
            case DELETE_GAME_RECORD -> {
                long recordId = recordId(message);
                if (!records.delete(userId, recordId)) {
                    throw notFound(requestId);
                }
                yield Message.of(MessageType.GAME_RECORD_DELETED, requestId, new GameRecordRef(recordId));
            }
            default -> throw new IllegalArgumentException("不是競賽紀錄訊息: " + type);
        };
        session.send(reply);
    }

    private static long recordId(Message message) throws ProtocolException {
        GameRecordRef ref = message.payloadAs(GameRecordRef.class);
        if (ref == null || ref.recordId() == null) {
            throw PayloadValidator.invalid("缺少 recordId", message.requestId());
        }
        return ref.recordId();
    }

    private static ProtocolException notFound(String requestId) {
        return new ProtocolException(ErrorCode.RECORD_NOT_FOUND, "找不到這筆競賽紀錄", requestId);
    }
}
