package com.exambattle.server.game;

import com.exambattle.common.protocol.game.GameRecordAnswer;
import com.exambattle.common.protocol.game.GameRecordDetail;
import com.exambattle.common.protocol.game.GameRecordList;
import com.exambattle.common.protocol.game.GameRecordPlayer;
import com.exambattle.common.protocol.game.GameRecordSummary;
import com.exambattle.common.protocol.practice.AnswerData;
import com.exambattle.server.dao.GameRecordDao;
import com.exambattle.server.dao.GameRecords.AnswerRow;
import com.exambattle.server.dao.GameRecords.PlayerRow;
import com.exambattle.server.dao.GameRecords.RecordDetail;
import com.exambattle.server.dao.GameRecords.RecordRow;
import com.exambattle.server.practice.Snapshots;

import java.util.List;
import java.util.Optional;

/** 競賽紀錄的查詢與刪除（D-047）。只有開始競賽的房主看得到；別人的紀錄視同不存在。 */
public final class GameRecordService {

    private final GameRecordDao records;

    public GameRecordService(GameRecordDao records) {
        this.records = records;
    }

    public GameRecordList list(long userId) {
        return new GameRecordList(records.listByHost(userId).stream().map(GameRecordService::summary).toList());
    }

    /** 房主自己的紀錄；不存在或不是房主時為 empty。 */
    public Optional<GameRecordDetail> find(long userId, long recordId) {
        return owned(userId, recordId).map(d -> new GameRecordDetail(summary(d.record()),
                d.questions().stream().map(q -> Snapshots.question(q.snapshotJson())).toList(),
                d.players().stream().map(GameRecordService::player).toList()));
    }

    /** 刪除房主自己的紀錄；回傳是否有刪除。 */
    public boolean delete(long userId, long recordId) {
        return owned(userId, recordId).isPresent() && records.delete(recordId);
    }

    private Optional<RecordDetail> owned(long userId, long recordId) {
        return records.find(recordId).filter(d -> d.record().hostId() == userId);
    }

    private static GameRecordSummary summary(RecordRow r) {
        return new GameRecordSummary(r.id(), r.title(), r.roomCode(), r.reason(), r.secondsPerQuestion(),
                r.questionCount(), r.questionsPlayed(), r.playerCount(), r.startedAt().toString(),
                r.finishedAt().toString());
    }

    private static GameRecordPlayer player(PlayerRow p) {
        List<GameRecordAnswer> answers = p.answers().stream().map(GameRecordService::answer).toList();
        return new GameRecordPlayer(p.rank(), p.displayName(), p.userId(), p.guest(), p.leftEarly(), p.score(),
                p.correctCount(), answers);
    }

    private static GameRecordAnswer answer(AnswerRow a) {
        AnswerData data = a.answerJson() == null ? null : Snapshots.answer(a.answerJson());
        return new GameRecordAnswer(a.position(), data != null,
                data == null ? List.of() : data.selectedOptionIds(), data == null ? null : data.trueFalseAnswer(),
                a.score(), a.correct(), a.points());
    }
}
