package com.exambattle.common.protocol.game;

import com.exambattle.common.protocol.bank.QuestionData;

import java.util.List;

/**
 * GAME_RECORD：一場競賽的完整作答。questions 為競賽當時的題目快照（含正確答案與解說），
 * 只含已公布結果的題目；players 依名次排列。
 */
public record GameRecordDetail(GameRecordSummary record, List<QuestionData> questions, List<GameRecordPlayer> players) {

    public GameRecordDetail {
        questions = questions == null ? List.of() : List.copyOf(questions);
        players = players == null ? List.of() : List.copyOf(players);
    }
}
