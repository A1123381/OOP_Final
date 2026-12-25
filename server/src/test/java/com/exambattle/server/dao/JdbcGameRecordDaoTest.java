package com.exambattle.server.dao;

import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.game.GameEndReason;
import com.exambattle.server.dao.BankRecords.NewExam;
import com.exambattle.server.dao.BankRecords.NewOption;
import com.exambattle.server.dao.BankRecords.NewQuestion;
import com.exambattle.server.dao.GameRecords.AnswerRow;
import com.exambattle.server.dao.GameRecords.PlayerRow;
import com.exambattle.server.dao.GameRecords.QuestionRow;
import com.exambattle.server.dao.GameRecords.RecordDetail;
import com.exambattle.server.dao.GameRecords.RecordRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 對真正的 MariaDB 測試競賽紀錄（D-047）：交易寫入、往返、訪客、刪除題目與紀錄。
 * 只有設定 EXAMBATTLE_TEST_DB_URL 時才執行；只刪除本測試建立的資料。
 */
@EnabledIfEnvironmentVariable(named = "EXAMBATTLE_TEST_DB_URL", matches = ".+")
class JdbcGameRecordDaoTest {

    private static final Instant T0 = Instant.parse("2026-12-06T02:00:00.123Z");

    private Database database;
    private JdbcGameRecordDao records;
    private JdbcQuestionDao questions;
    private long hostId;
    private long playerId;
    private long q1;
    private long q2;

    @BeforeEach
    void setUp() throws Exception {
        database = new Database(new DbConfig(System.getenv("EXAMBATTLE_TEST_DB_URL"),
                System.getenv("EXAMBATTLE_TEST_DB_USER"),
                System.getenv().getOrDefault("EXAMBATTLE_TEST_DB_PASSWORD", "")));
        database.verify();
        records = new JdbcGameRecordDao(database);
        questions = new JdbcQuestionDao(database);
        String prefix = "g_" + UUID.randomUUID().toString().substring(0, 8) + "_";
        JdbcUserDao users = new JdbcUserDao(database);
        hostId = users.create(new NewUser(prefix + "h", "老師", new byte[32], new byte[16], 1)).id();
        playerId = users.create(new NewUser(prefix + "p", "小華", new byte[32], new byte[16], 1)).id();
        long subjectId = new JdbcSubjectDao(database).create(prefix + "科目", hostId).id();
        long examId = new JdbcExamDao(database).create(new NewExam("競賽卷", subjectId, null, null, hostId)).id();
        q1 = questions.createInExam(examId, new NewQuestion(QuestionType.SINGLE_CHOICE, "1 + 1", null, null, hostId,
                List.of(new NewOption("1", false), new NewOption("2", true)))).id();
        q2 = questions.createInExam(examId, new NewQuestion(QuestionType.TRUE_FALSE, "地球是圓的", null, true, hostId,
                List.of())).id();
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = database.connection()) {
            for (String sql : List.of(
                    "DELETE FROM game_records WHERE host_id = ?",
                    "DELETE FROM exams WHERE created_by = ?",
                    "DELETE FROM questions WHERE created_by = ?",
                    "DELETE FROM subjects WHERE created_by = ?",
                    "DELETE FROM users WHERE id = ? OR id = " + playerId)) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, hostId);
                    ps.executeUpdate();
                }
            }
        }
    }

    private RecordDetail detail(Instant start) {
        RecordRow row = new RecordRow(0, hostId, "競賽卷", "K7M2XQ", GameEndReason.FINISHED, 20, 3, 2, 0, start,
                start.plusSeconds(90));
        List<QuestionRow> qs = List.of(new QuestionRow(0, q1, "{\"content\":\"1 + 1\"}"),
                new QuestionRow(1, q2, "{\"content\":\"地球是圓的\"}"));
        PlayerRow host = new PlayerRow(0, hostId, "老師", false, false, 2, 1000, 1, List.of(
                new AnswerRow(0, "{\"index\":0,\"selectedOptionIds\":[2]}", 1.0, true, 1000),
                new AnswerRow(1, null, 0.0, false, 0)));
        PlayerRow player = new PlayerRow(1, playerId, "小華", false, true, 1, 2100, 2, List.of(
                new AnswerRow(0, "{\"index\":0,\"selectedOptionIds\":[2]}", 1.0, true, 1000),
                new AnswerRow(1, "{\"index\":1,\"trueFalseAnswer\":true}", 1.0, true, 1100)));
        PlayerRow guest = new PlayerRow(2, null, "手機小明", true, false, 3, 0, 0, List.of(
                new AnswerRow(0, "{\"index\":0,\"selectedOptionIds\":[1]}", 0.0, false, 0),
                new AnswerRow(1, "{\"index\":1,\"trueFalseAnswer\":false}", 0.0, false, 0)));
        return new RecordDetail(row, qs, List.of(host, player, guest));
    }

    @Test
    void savesAndReadsBackEveryAnswerInRankOrder() {
        long id = records.save(detail(T0));

        RecordDetail d = records.find(id).orElseThrow();
        assertEquals(T0, d.record().startedAt(), "DATETIME(3) 以 UTC 往返不失真");
        assertEquals(T0.plusSeconds(90), d.record().finishedAt());
        assertEquals(GameEndReason.FINISHED, d.record().reason());
        assertEquals(3, d.record().playerCount());
        assertEquals(List.of(q1, q2), d.questions().stream().map(QuestionRow::questionId).toList());
        assertEquals(List.of("小華", "老師", "手機小明"), d.players().stream().map(PlayerRow::displayName).toList(),
                "依名次排列");
        PlayerRow host = d.players().get(1);
        assertEquals(hostId, host.userId());
        assertNull(host.answers().get(1).answerJson(), "沒作答存 NULL");
        assertEquals(List.of(1000, 0), host.answers().stream().map(AnswerRow::points).toList());
        assertTrue(d.players().get(0).leftEarly());
        PlayerRow guest = d.players().get(2);
        assertTrue(guest.guest());
        assertNull(guest.userId());
        assertEquals("{\"index\":1,\"trueFalseAnswer\":false}", guest.answers().get(1).answerJson());
    }

    @Test
    void listsNewestFirstAndOnlyForHost() {
        long older = records.save(detail(T0));
        long newer = records.save(detail(T0.plusSeconds(3600)));
        assertEquals(List.of(newer, older), records.listByHost(hostId).stream().map(RecordRow::id).toList());
        assertTrue(records.listByHost(playerId).isEmpty());
    }

    @Test
    void deletedQuestionAndPlayerKeepTheRecord() throws Exception {
        long id = records.save(detail(T0));
        try (Connection c = database.connection()) {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM questions WHERE id = ?")) {
                ps.setLong(1, q2);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM users WHERE id = ?")) {
                ps.setLong(1, playerId);
                ps.executeUpdate();
            }
        }
        RecordDetail d = records.find(id).orElseThrow();
        assertNull(d.questions().get(1).questionId(), "題目刪除後 question_id 為 NULL，快照仍在");
        assertEquals("{\"content\":\"地球是圓的\"}", d.questions().get(1).snapshotJson());
        assertNull(d.players().get(0).userId(), "玩家帳號刪除後保留這一列");
        assertEquals("小華", d.players().get(0).displayName());

        assertTrue(records.delete(id));
        assertFalse(records.delete(id));
        assertTrue(records.find(id).isEmpty());
        try (Connection c = database.connection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM game_record_players WHERE record_id = ?")) {
            ps.setLong(1, id);
            try (var rs = ps.executeQuery()) {
                rs.next();
                assertEquals(0, rs.getInt(1), "明細一起刪除");
            }
        }
    }
}
