package com.exambattle.common.protocol.game;

import java.util.List;

/** GAME_RECORDS：房主自己的競賽紀錄，由新到舊。 */
public record GameRecordList(List<GameRecordSummary> records) {

    public GameRecordList {
        records = records == null ? List.of() : List.copyOf(records);
    }
}
