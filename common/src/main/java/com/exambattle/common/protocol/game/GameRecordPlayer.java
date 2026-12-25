package com.exambattle.common.protocol.game;

import java.util.List;

/**
 * 競賽紀錄中的一位參賽者。訪客（手機網頁）與已刪除的帳號 userId 為 null。
 *
 * @param leftEarly 競賽結束前離開房間；離開後的題目算未作答
 * @param answers   與 GAME_RECORD.questions 一一對應
 */
public record GameRecordPlayer(int rank, String displayName, Long userId, boolean guest, boolean leftEarly, int score,
                               int correctCount, List<GameRecordAnswer> answers) {

    public GameRecordPlayer {
        answers = answers == null ? List.of() : List.copyOf(answers);
    }
}
