package com.exambattle.client.gui.model;

import com.exambattle.common.protocol.bank.QuestionData;
import com.exambattle.common.protocol.bank.QuestionType;
import com.exambattle.common.protocol.game.GameEndReason;
import com.exambattle.common.protocol.game.GameRecordAnswer;
import com.exambattle.common.protocol.game.GameRecordDetail;
import com.exambattle.common.protocol.game.GameRecordPlayer;
import com.exambattle.common.protocol.game.GameRecordSummary;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 競賽紀錄（D-047）的顯示文字與 CSV 匯出。不依賴 JavaFX，可單元測試。
 * 「答錯」與錯題本的規則相同：沒有全對（含部分給分與未作答）都算答錯。
 */
public final class GameReport {

    /** 答對、部分給分、答錯、未作答的記號。 */
    public static final String CORRECT = "○";
    public static final String PARTIAL = "△";
    public static final String WRONG = "✕";
    public static final String UNANSWERED = "未作答";
    public static final String LEGEND = CORRECT + " 答對　" + PARTIAL + " 部分給分　" + WRONG + " 答錯（後面是玩家的答案）　"
            + UNANSWERED;

    /** 一題的統計；wrongPlayers 為沒有全對的玩家，例如「小明（B）」「小華（未作答）」。 */
    public record QuestionStat(int index, QuestionData question, int correct, int partial, int wrong, int unanswered,
                               List<String> wrongPlayers) {

        public int players() {
            return correct + partial + wrong + unanswered;
        }

        public int notCorrect() {
            return partial + wrong + unanswered;
        }

        public String correctRate() {
            return players() == 0 ? "-" : ResultText.percent((double) correct / players());
        }
    }

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");
    private static final int CSV_QUESTION_LENGTH = 200;

    private GameReport() {
    }

    // ---------- 單一儲存格

    /** 玩家的答案，例如「A、C」「對」「未作答」。 */
    public static String answerText(QuestionData q, GameRecordAnswer a) {
        if (a == null || !a.answered()) {
            return UNANSWERED;
        }
        if (q.type() == QuestionType.TRUE_FALSE) {
            return ResultText.trueFalse(a.trueFalseAnswer());
        }
        return ResultText.letters(q.options(), a.selectedOptionIds());
    }

    /** 作答表的一格：「○」「△ A、C」「✕ B」「未作答」。 */
    public static String cell(QuestionData q, GameRecordAnswer a) {
        if (a == null || !a.answered()) {
            return UNANSWERED;
        }
        if (a.correct()) {
            return CORRECT;
        }
        return (a.score() > 0 ? PARTIAL : WRONG) + " " + answerText(q, a);
    }

    public static String identity(GameRecordPlayer p) {
        return p.guest() ? "訪客" : "帳號";
    }

    public static String status(GameRecordPlayer p) {
        return p.leftEarly() ? "中途離開" : "";
    }

    /** 玩家的答對率（答對題數 ÷ 已公布題數）。 */
    public static String correctRate(GameRecordPlayer p, int questions) {
        return questions == 0 ? "-" : ResultText.percent((double) p.correctCount() / questions);
    }

    public static String reason(GameEndReason reason) {
        return switch (reason) {
            case FINISHED -> "全部完成";
            case ENDED_BY_OWNER -> "房主提前結束";
            case ROOM_CLOSED -> "房主離開，房間解散";
        };
    }

    /** 「8 / 10 題」，全部完成時只寫「10 題」。 */
    public static String questionCount(GameRecordSummary r) {
        return r.questionsPlayed() == r.questionCount() ? r.questionCount() + " 題"
                : r.questionsPlayed() + " / " + r.questionCount() + " 題";
    }

    /** 題目的一行摘要：換行改成空白，太長時截斷；只有圖片時為「（圖片）」。 */
    public static String summary(QuestionData q, int maxLength) {
        String text = q.content() == null ? "" : q.content().replaceAll("\\s+", " ").strip();
        if (text.isEmpty()) {
            return q.imageId() != null ? "（圖片）" : "";
        }
        return text.length() <= maxLength ? text : text.substring(0, maxLength) + "…";
    }

    // ---------- 統計

    public static List<QuestionStat> questionStats(GameRecordDetail d) {
        List<QuestionStat> stats = new ArrayList<>();
        for (int i = 0; i < d.questions().size(); i++) {
            QuestionData q = d.questions().get(i);
            int correct = 0;
            int partial = 0;
            int wrong = 0;
            int unanswered = 0;
            List<String> names = new ArrayList<>();
            for (GameRecordPlayer p : d.players()) {
                GameRecordAnswer a = answer(p, i);
                if (a == null || !a.answered()) {
                    unanswered++;
                } else if (a.correct()) {
                    correct++;
                    continue;
                } else if (a.score() > 0) {
                    partial++;
                } else {
                    wrong++;
                }
                names.add(p.displayName() + "（" + answerText(q, a) + "）");
            }
            stats.add(new QuestionStat(i, q, correct, partial, wrong, unanswered, List.copyOf(names)));
        }
        return stats;
    }

    /** 玩家第 index 題的作答；沒有時為 null。 */
    public static GameRecordAnswer answer(GameRecordPlayer p, int index) {
        return index < p.answers().size() ? p.answers().get(index) : null;
    }

    // ---------- CSV

    /** 建議的檔名，例如「競賽紀錄_期中考_20261206-1000.csv」；不能用在檔名的字元換成底線。 */
    public static String fileName(GameRecordSummary r, ZoneId zone) {
        String title = r.title().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        if (title.length() > 60) {
            title = title.substring(0, 60);
        }
        String time;
        try {
            time = FILE_TIME.format(Instant.parse(r.startedAt()).atZone(zone));
        } catch (RuntimeException e) {
            time = String.valueOf(r.id());
        }
        return "競賽紀錄_" + title + "_" + time + ".csv";
    }

    /**
     * 整份 CSV（不含 BOM；寫檔時用 {@link #csvBytes}）。內容：競賽資訊、「玩家 × 題目」作答表、各題統計。
     */
    public static String csv(GameRecordDetail d, ZoneId zone) {
        GameRecordSummary r = d.record();
        int n = d.questions().size();
        StringBuilder out = new StringBuilder();
        row(out, "競賽紀錄", r.title());
        row(out, "房間代碼", r.roomCode());
        row(out, "開始時間", ResultText.dateTime(r.startedAt(), zone));
        row(out, "結束時間", ResultText.dateTime(r.finishedAt(), zone));
        row(out, "結束原因", reason(r.reason()));
        row(out, "每題秒數", String.valueOf(r.secondsPerQuestion()));
        row(out, "題數", questionCount(r));
        row(out, "參賽人數", String.valueOf(r.playerCount()));
        out.append("\r\n");

        row(out, "作答表", LEGEND);
        List<String> header = new ArrayList<>(List.of("名次", "玩家", "身分", "狀態", "總分", "答對題數", "答對率"));
        List<String> key = new ArrayList<>(List.of("", "正確答案", "", "", "", "", ""));
        for (int i = 0; i < n; i++) {
            header.add("第" + (i + 1) + "題");
            key.add(ResultText.correctAnswer(d.questions().get(i)));
        }
        row(out, header);
        row(out, key);
        for (GameRecordPlayer p : d.players()) {
            List<String> cells = new ArrayList<>(List.of(String.valueOf(p.rank()), p.displayName(), identity(p),
                    status(p), String.valueOf(p.score()), String.valueOf(p.correctCount()), correctRate(p, n)));
            for (int i = 0; i < n; i++) {
                cells.add(cell(d.questions().get(i), answer(p, i)));
            }
            row(out, cells);
        }
        out.append("\r\n");

        row(out, "各題統計");
        row(out, "題號", "題型", "題目", "正確答案", "答對人數", "答錯人數", "答對率", "答錯的玩家（含部分給分與未作答）");
        for (QuestionStat s : questionStats(d)) {
            row(out, String.valueOf(s.index() + 1), QuestionTypes.label(s.question().type()),
                    summary(s.question(), CSV_QUESTION_LENGTH), ResultText.correctAnswer(s.question()),
                    String.valueOf(s.correct()), String.valueOf(s.notCorrect()), s.correctRate(),
                    String.join("、", s.wrongPlayers()));
        }
        return out.toString();
    }

    /** UTF-8 含 BOM，Excel 直接開啟不會亂碼。 */
    public static byte[] csvBytes(GameRecordDetail d, ZoneId zone) {
        byte[] body = csv(d, zone).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);
        return bytes;
    }

    /**
     * 一個 CSV 欄位（RFC 4180）：含逗號、引號或換行時加引號，引號重複一次。
     * 以 = + - @ 或 Tab 開頭時前面加 '，避免試算表把它當成公式執行。
     */
    public static String escape(String value) {
        String v = value == null ? "" : value;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    private static void row(StringBuilder out, String... cells) {
        row(out, List.of(cells));
    }

    private static void row(StringBuilder out, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(escape(cells.get(i)));
        }
        out.append("\r\n");
    }
}
