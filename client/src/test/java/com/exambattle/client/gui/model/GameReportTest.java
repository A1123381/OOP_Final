package com.exambattle.client.gui.model;

import com.exambattle.common.protocol.bank.OptionData;
import com.exambattle.common.protocol.bank.QuestionData;
import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.game.GameEndReason;
import com.exambattle.common.protocol.game.GameRecordAnswer;
import com.exambattle.common.protocol.game.GameRecordDetail;
import com.exambattle.common.protocol.game.GameRecordPlayer;
import com.exambattle.common.protocol.game.GameRecordSummary;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameReportTest {

    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final QuestionData SINGLE = new QuestionData(1L, QuestionType.SINGLE_CHOICE, "1 + 1 = ?", "基本加法",
            List.of(new OptionData(11L, "1", false), new OptionData(12L, "2", true)), null, true);
    private static final QuestionData MULTI = new QuestionData(2L, QuestionType.MULTIPLE_CHOICE, "質數有哪些,\n選出全部",
            null, List.of(new OptionData(21L, "2", true), new OptionData(22L, "3", true), new OptionData(23L, "4", false)),
            null, true);
    private static final QuestionData TF = new QuestionData(3L, QuestionType.TRUE_FALSE, "地球是圓的", null, List.of(),
            true, true);
    private static final GameRecordSummary SUMMARY = new GameRecordSummary(7, "期中考/第1次", "K7M2XQ",
            GameEndReason.ENDED_BY_OWNER, 20, 5, 3, 3, "2026-12-06T02:00:00Z", "2026-12-06T02:03:30Z");

    private static GameRecordAnswer ok(int i, Long... ids) {
        return new GameRecordAnswer(i, true, List.of(ids), null, 1.0, true, 1000);
    }

    private static GameRecordAnswer none(int i) {
        return new GameRecordAnswer(i, false, List.of(), null, 0.0, false, 0);
    }

    private static GameRecordDetail detail() {
        GameRecordPlayer amy = new GameRecordPlayer(1, "Amy", 5L, false, false, 3100, 3, List.of(
                ok(0, 12L), ok(1, 21L, 22L), new GameRecordAnswer(2, true, List.of(), true, 1.0, true, 1100)));
        GameRecordPlayer bob = new GameRecordPlayer(2, "=Bob", null, true, false, 333, 0, List.of(
                new GameRecordAnswer(0, true, List.of(11L), null, 0.0, false, 0),
                new GameRecordAnswer(1, true, List.of(21L), null, 1.0 / 3, false, 333),
                new GameRecordAnswer(2, true, List.of(), false, 0.0, false, 0)));
        GameRecordPlayer cat = new GameRecordPlayer(3, "Cat \"C\"", 6L, false, true, 0, 0, List.of(
                none(0), none(1), none(2)));
        return new GameRecordDetail(SUMMARY, List.of(SINGLE, MULTI, TF), List.of(amy, bob, cat));
    }

    @Test
    void cellsShowCorrectPartialWrongAndUnanswered() {
        GameRecordDetail d = detail();
        GameRecordPlayer bob = d.players().get(1);
        assertEquals("○", GameReport.cell(SINGLE, d.players().get(0).answers().get(0)));
        assertEquals("✕ A", GameReport.cell(SINGLE, bob.answers().get(0)));
        assertEquals("△ A", GameReport.cell(MULTI, bob.answers().get(1)));
        assertEquals("✕ 錯", GameReport.cell(TF, bob.answers().get(2)));
        assertEquals("未作答", GameReport.cell(TF, d.players().get(2).answers().get(2)));
        assertEquals("未作答", GameReport.cell(TF, null));
    }

    @Test
    void questionStatsListEveryoneWhoWasNotFullyCorrect() {
        List<GameReport.QuestionStat> stats = GameReport.questionStats(detail());
        GameReport.QuestionStat multi = stats.get(1);
        assertEquals(1, multi.correct());
        assertEquals(1, multi.partial());
        assertEquals(1, multi.unanswered());
        assertEquals(2, multi.notCorrect());
        assertEquals("33.3%", multi.correctRate());
        assertEquals(List.of("=Bob（A）", "Cat \"C\"（未作答）"), multi.wrongPlayers());
    }

    @Test
    void csvHasInfoMatrixAndPerQuestionSectionsWithSafeEscaping() {
        String csv = GameReport.csv(detail(), TAIPEI);
        List<String> lines = Arrays.asList(csv.split("\r\n", -1));
        assertEquals("競賽紀錄,期中考/第1次", lines.get(0));
        assertEquals("開始時間,2026-12-06 10:00", lines.get(2));
        assertEquals("結束原因,房主提前結束", lines.get(4));
        assertEquals("題數,3 / 5 題", lines.get(6));
        assertTrue(lines.contains("名次,玩家,身分,狀態,總分,答對題數,答對率,第1題,第2題,第3題"));
        assertTrue(lines.contains(",正確答案,,,,,,B,A、B,對"));
        assertTrue(lines.contains("1,Amy,帳號,,3100,3,100%,○,○,○"));
        assertTrue(lines.contains("2,'=Bob,訪客,,333,0,0%,✕ A,△ A,✕ 錯"), "= 開頭加 ' 避免被當成公式");
        assertTrue(lines.contains("3,\"Cat \"\"C\"\"\",帳號,中途離開,0,0,0%,未作答,未作答,未作答"), "引號重複一次");
        assertTrue(lines.contains("2,多選,\"質數有哪些, 選出全部\",A、B,1,2,33.3%,\"'=Bob（A）、Cat \"\"C\"\"（未作答）\""),
                "題目的換行改成空白，含逗號時加引號");
        assertTrue(csv.endsWith("\r\n"));
    }

    @Test
    void csvBytesStartWithUtf8Bom() {
        byte[] bytes = GameReport.csvBytes(detail(), TAIPEI);
        assertArrayEquals(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, Arrays.copyOf(bytes, 3));
        assertEquals(GameReport.csv(detail(), TAIPEI), new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8));
    }

    @Test
    void fileNameIsSafeAndTimestamped() {
        assertEquals("競賽紀錄_期中考_第1次_20261206-1000.csv", GameReport.fileName(SUMMARY, TAIPEI));
    }

    @Test
    void escapeFollowsRfc4180() {
        assertEquals("plain", GameReport.escape("plain"));
        assertEquals("\"a,b\"", GameReport.escape("a,b"));
        assertEquals("\"line1\nline2\"", GameReport.escape("line1\nline2"));
        assertEquals("'+886", GameReport.escape("+886"));
        assertEquals("'@x", GameReport.escape("@x"));
        assertEquals("", GameReport.escape(null));
    }
}
