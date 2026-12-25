package com.exambattle.server.dao;

import com.exambattle.common.protocol.game.GameEndReason;

import java.time.Instant;
import java.util.List;

/** 競賽紀錄資料表（D-047）對應的資料型別；寫入與讀取共用。 */
public final class GameRecords {

    private GameRecords() {
    }

    /** 一題的快照。questionId 寫入時為題目目前的 id，讀取時題目已刪除則為 null。 */
    public record QuestionRow(int position, Long questionId, String snapshotJson) {
    }

    /** 一位參賽者一題的作答；answerJson 為 AnswerData 的 JSON，沒有作答時為 null。 */
    public record AnswerRow(int position, String answerJson, double score, boolean correct, int points) {
    }

    /** 一位參賽者。訪客與已刪除的帳號 userId 為 null；answers 依 position 排序。 */
    public record PlayerRow(int position, Long userId, String displayName, boolean guest, boolean leftEarly, int rank,
                            int score, int correctCount, List<AnswerRow> answers) {

        public PlayerRow {
            answers = List.copyOf(answers);
        }
    }

    /** game_records 的一列；寫入時 id 與 playerCount 會被忽略。 */
    public record RecordRow(long id, long hostId, String title, String roomCode, GameEndReason reason,
                            int secondsPerQuestion, int questionCount, int questionsPlayed, int playerCount,
                            Instant startedAt, Instant finishedAt) {
    }

    /** 一場競賽的完整紀錄。 */
    public record RecordDetail(RecordRow record, List<QuestionRow> questions, List<PlayerRow> players) {

        public RecordDetail {
            questions = List.copyOf(questions);
            players = List.copyOf(players);
        }
    }
}
