package com.exambattle.server.dao;

import com.exambattle.common.protocol.game.GameEndReason;
import com.exambattle.server.dao.GameRecords.AnswerRow;
import com.exambattle.server.dao.GameRecords.PlayerRow;
import com.exambattle.server.dao.GameRecords.QuestionRow;
import com.exambattle.server.dao.GameRecords.RecordDetail;
import com.exambattle.server.dao.GameRecords.RecordRow;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 以 MariaDB 實作的 {@link GameRecordDao}。時間以 UTC 的 LocalDateTime 寫入 DATETIME(3)。 */
public final class JdbcGameRecordDao implements GameRecordDao {

    private static final String RECORD_COLUMNS = """
            r.id, r.host_id, r.title, r.room_code, r.end_reason, r.seconds_per_question, r.question_count,
            r.questions_played, r.started_at, r.finished_at,
            (SELECT COUNT(*) FROM game_record_players p WHERE p.record_id = r.id) AS player_count""";

    private final Database database;

    public JdbcGameRecordDao(Database database) {
        this.database = database;
    }

    @Override
    public long save(RecordDetail detail) {
        RecordRow r = detail.record();
        return database.inTransaction("儲存競賽紀錄", c -> {
            long recordId;
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO game_records (host_id, title, room_code, end_reason, seconds_per_question,
                        question_count, questions_played, started_at, finished_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, r.hostId());
                ps.setString(2, r.title());
                ps.setString(3, r.roomCode());
                ps.setString(4, r.reason().name());
                ps.setInt(5, r.secondsPerQuestion());
                ps.setInt(6, r.questionCount());
                ps.setInt(7, r.questionsPlayed());
                ps.setObject(8, utc(r.startedAt()));
                ps.setObject(9, utc(r.finishedAt()));
                ps.executeUpdate();
                recordId = generatedKey(ps);
            }

            // 題目可能已被刪除：以子查詢取得 id，不存在時寫入 NULL，不會違反外鍵
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO game_record_questions (record_id, position, question_id, question_snapshot)
                    VALUES (?, ?, (SELECT id FROM questions WHERE id = ?), ?)""")) {
                for (QuestionRow q : detail.questions()) {
                    ps.setLong(1, recordId);
                    ps.setInt(2, q.position());
                    setNullableLong(ps, 3, q.questionId());
                    ps.setString(4, q.snapshotJson());
                    ps.executeUpdate();
                }
            }

            for (PlayerRow p : detail.players()) {
                long playerId;
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO game_record_players (record_id, position, user_id, display_name, is_guest,
                            left_early, final_rank, score, correct_count)
                        VALUES (?, ?, (SELECT id FROM users WHERE id = ?), ?, ?, ?, ?, ?, ?)""",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setLong(1, recordId);
                    ps.setInt(2, p.position());
                    setNullableLong(ps, 3, p.userId());
                    ps.setString(4, p.displayName());
                    ps.setBoolean(5, p.guest());
                    ps.setBoolean(6, p.leftEarly());
                    ps.setInt(7, p.rank());
                    ps.setInt(8, p.score());
                    ps.setInt(9, p.correctCount());
                    ps.executeUpdate();
                    playerId = generatedKey(ps);
                }
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO game_record_answers (player_id, position, answer, score, is_correct, points)
                        VALUES (?, ?, ?, ?, ?, ?)""")) {
                    for (AnswerRow a : p.answers()) {
                        ps.setLong(1, playerId);
                        ps.setInt(2, a.position());
                        if (a.answerJson() == null) {
                            ps.setNull(3, Types.VARCHAR);
                        } else {
                            ps.setString(3, a.answerJson());
                        }
                        ps.setDouble(4, a.score());
                        ps.setBoolean(5, a.correct());
                        ps.setInt(6, a.points());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            return recordId;
        });
    }

    @Override
    public List<RecordRow> listByHost(long hostId) {
        return database.run("查詢競賽紀錄", c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT " + RECORD_COLUMNS
                    + " FROM game_records r WHERE r.host_id = ? ORDER BY r.finished_at DESC, r.id DESC")) {
                ps.setLong(1, hostId);
                try (ResultSet rs = ps.executeQuery()) {
                    List<RecordRow> rows = new ArrayList<>();
                    while (rs.next()) {
                        rows.add(readRecord(rs));
                    }
                    return rows;
                }
            }
        });
    }

    @Override
    public Optional<RecordDetail> find(long recordId) {
        return database.run("查詢競賽紀錄", c -> {
            RecordRow record;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + RECORD_COLUMNS + " FROM game_records r WHERE r.id = ?")) {
                ps.setLong(1, recordId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    record = readRecord(rs);
                }
            }
            List<QuestionRow> questions = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("""
                    SELECT position, question_id, question_snapshot FROM game_record_questions
                    WHERE record_id = ? ORDER BY position""")) {
                ps.setLong(1, recordId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        questions.add(new QuestionRow(rs.getInt("position"), nullableLong(rs, "question_id"),
                                rs.getString("question_snapshot")));
                    }
                }
            }
            Map<Long, List<AnswerRow>> answers = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement("""
                    SELECT a.player_id, a.position, a.answer, a.score, a.is_correct, a.points
                    FROM game_record_answers a JOIN game_record_players p ON p.id = a.player_id
                    WHERE p.record_id = ? ORDER BY a.player_id, a.position""")) {
                ps.setLong(1, recordId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        answers.computeIfAbsent(rs.getLong("player_id"), k -> new ArrayList<>())
                                .add(new AnswerRow(rs.getInt("position"), rs.getString("answer"), rs.getDouble("score"),
                                        rs.getBoolean("is_correct"), rs.getInt("points")));
                    }
                }
            }
            List<PlayerRow> players = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("""
                    SELECT id, position, user_id, display_name, is_guest, left_early, final_rank, score, correct_count
                    FROM game_record_players WHERE record_id = ? ORDER BY final_rank, position""")) {
                ps.setLong(1, recordId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        players.add(new PlayerRow(rs.getInt("position"), nullableLong(rs, "user_id"),
                                rs.getString("display_name"), rs.getBoolean("is_guest"), rs.getBoolean("left_early"),
                                rs.getInt("final_rank"), rs.getInt("score"), rs.getInt("correct_count"),
                                answers.getOrDefault(rs.getLong("id"), List.of())));
                    }
                }
            }
            return Optional.of(new RecordDetail(record, questions, players));
        });
    }

    @Override
    public boolean delete(long recordId) {
        return database.run("刪除競賽紀錄", c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM game_records WHERE id = ?")) {
                ps.setLong(1, recordId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    private static RecordRow readRecord(ResultSet rs) throws SQLException {
        return new RecordRow(rs.getLong("id"), rs.getLong("host_id"), rs.getString("title"), rs.getString("room_code"),
                GameEndReason.valueOf(rs.getString("end_reason")), rs.getInt("seconds_per_question"),
                rs.getInt("question_count"), rs.getInt("questions_played"), rs.getInt("player_count"),
                instant(rs.getObject("started_at", LocalDateTime.class)),
                instant(rs.getObject("finished_at", LocalDateTime.class)));
    }

    private static long generatedKey(PreparedStatement ps) throws SQLException {
        try (ResultSet keys = ps.getGeneratedKeys()) {
            keys.next();
            return keys.getLong(1);
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }
}
