package com.exambattle.server.game;

import com.exambattle.common.protocol.Protocol;
import com.exambattle.common.protocol.game.GameEndReason;
import com.exambattle.common.protocol.game.PlayerResult;
import com.exambattle.common.protocol.practice.AnswerData;
import com.exambattle.server.dao.BankRecords.QuestionRecord;
import com.exambattle.server.dao.GameRecords.AnswerRow;
import com.exambattle.server.dao.GameRecords.PlayerRow;
import com.exambattle.server.dao.GameRecords.QuestionRow;
import com.exambattle.server.dao.GameRecords.RecordDetail;
import com.exambattle.server.dao.GameRecords.RecordRow;
import com.exambattle.server.practice.Snapshots;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 把結束的競賽轉成競賽紀錄（D-047）。{@link #capture} 在鎖內只複製資料；
 * {@link #build}（題目快照序列化、排名）可以在鎖外執行。
 */
final class GameRecordBuilder {

    private GameRecordBuilder() {
    }

    /** 一位參賽者在結束時的狀態（複本）。 */
    record PlayerState(int position, long userId, String displayName, boolean leftEarly, int score,
                       int correctCount, Map<Integer, AnswerData> answers, Map<Integer, PlayerResult> results) {
    }

    record Input(long hostId, String title, String roomCode, GameEndReason reason, int secondsPerQuestion,
                 int questionCount, List<QuestionRecord> played, Instant startedAt, Instant finishedAt,
                 List<PlayerState> players) {
    }

    /** 呼叫端須持有鎖。 */
    static Input capture(Game game, GameEndReason reason, Instant finishedAt) {
        List<PlayerState> players = new ArrayList<>();
        int position = 0;
        for (Game.Player p : game.players.values()) {
            players.add(new PlayerState(position++, p.user.userId(), p.user.displayName(), !p.present, p.score,
                    p.correctCount, new HashMap<>(p.answers), new HashMap<>(p.results)));
        }
        return new Input(game.hostId, game.title, game.room.code(), reason, game.secondsPerQuestion,
                game.questions.size(), List.copyOf(game.questions.subList(0, game.played)), game.startedAt,
                finishedAt, players);
    }

    static RecordDetail build(Input in) {
        List<QuestionRow> questions = new ArrayList<>();
        for (int i = 0; i < in.played().size(); i++) {
            QuestionRecord q = in.played().get(i);
            questions.add(new QuestionRow(i, q.id(), Snapshots.toJson(Snapshots.full(q))));
        }

        // 名次：全部參賽者（含中途離開）依總分排列，同分同名次；同分時依加入順序
        List<PlayerState> sorted = new ArrayList<>(in.players());
        sorted.sort(Comparator.comparingInt((PlayerState p) -> -p.score()).thenComparingInt(PlayerState::position));
        List<PlayerRow> players = new ArrayList<>();
        int rank = 0;
        for (int i = 0; i < sorted.size(); i++) {
            PlayerState p = sorted.get(i);
            if (i == 0 || sorted.get(i - 1).score() != p.score()) {
                rank = i + 1;
            }
            List<AnswerRow> answers = new ArrayList<>();
            for (int index = 0; index < in.played().size(); index++) {
                PlayerResult result = p.results().get(index);
                AnswerData answer = result == null ? null : p.answers().get(index);
                answers.add(result == null
                        ? new AnswerRow(index, null, 0.0, false, 0)
                        : new AnswerRow(index, answer == null ? null : Snapshots.toJson(answer), result.score(),
                        result.correct(), result.points()));
            }
            boolean guest = Protocol.isGuest(p.userId());
            players.add(new PlayerRow(p.position(), guest ? null : p.userId(), p.displayName(), guest, p.leftEarly(),
                    rank, p.score(), p.correctCount(), answers));
        }
        RecordRow record = new RecordRow(0, in.hostId(), in.title(), in.roomCode(), in.reason(),
                in.secondsPerQuestion(), in.questionCount(), in.played().size(), players.size(), in.startedAt(),
                in.finishedAt());
        return new RecordDetail(record, questions, players);
    }
}
