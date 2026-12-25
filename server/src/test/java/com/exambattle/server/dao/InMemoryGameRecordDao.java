package com.exambattle.server.dao;

import com.exambattle.server.dao.GameRecords.QuestionRow;
import com.exambattle.server.dao.GameRecords.RecordDetail;
import com.exambattle.server.dao.GameRecords.RecordRow;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 測試用：以記憶體實作競賽紀錄，行為與 JdbcGameRecordDao 一致（已刪除的題目 questionId 變成 null、參賽者依名次排列）。 */
public final class InMemoryGameRecordDao implements GameRecordDao {

    private final InMemoryBankDao bank;
    private final Map<Long, RecordDetail> records = new LinkedHashMap<>();
    private long nextId = 1;

    InMemoryGameRecordDao(InMemoryBankDao bank) {
        this.bank = bank;
    }

    @Override
    public synchronized long save(RecordDetail detail) {
        long id = nextId++;
        RecordRow r = detail.record();
        RecordRow row = new RecordRow(id, r.hostId(), r.title(), r.roomCode(), r.reason(), r.secondsPerQuestion(),
                r.questionCount(), r.questionsPlayed(), detail.players().size(), r.startedAt(), r.finishedAt());
        List<QuestionRow> questions = detail.questions().stream()
                .map(q -> new QuestionRow(q.position(),
                        q.questionId() != null && bank.questionExists(q.questionId()) ? q.questionId() : null,
                        q.snapshotJson()))
                .toList();
        records.put(id, new RecordDetail(row, questions, detail.players().stream()
                .sorted(Comparator.comparingInt(GameRecords.PlayerRow::rank)
                        .thenComparingInt(GameRecords.PlayerRow::position))
                .toList()));
        return id;
    }

    @Override
    public synchronized List<RecordRow> listByHost(long hostId) {
        return records.values().stream()
                .map(RecordDetail::record)
                .filter(r -> r.hostId() == hostId)
                .sorted(Comparator.comparing(RecordRow::finishedAt).thenComparing(RecordRow::id).reversed())
                .toList();
    }

    @Override
    public synchronized Optional<RecordDetail> find(long recordId) {
        return Optional.ofNullable(records.get(recordId));
    }

    @Override
    public synchronized boolean delete(long recordId) {
        return records.remove(recordId) != null;
    }
}
