package com.exambattle.common.protocol.game;

import java.util.List;

/**
 * 競賽紀錄中一位玩家對一題的作答。
 *
 * @param index  題目在紀錄中的位置（從 0 開始）
 * @param score  本題得分 0–1（多選部分給分）
 * @param correct 只有全對才是 true
 * @param points 本題得到的競賽分數（含連續答對加成）
 */
public record GameRecordAnswer(int index, boolean answered, List<Long> selectedOptionIds, Boolean trueFalseAnswer,
                               double score, boolean correct, int points) {

    public GameRecordAnswer {
        selectedOptionIds = selectedOptionIds == null ? List.of() : List.copyOf(selectedOptionIds);
    }
}
