package com.exambattle.common.protocol.game;

/**
 * 一場競賽紀錄的摘要（v0.12，D-047）。時間為 ISO-8601 UTC。
 *
 * @param questionCount   開始時的題數
 * @param questionsPlayed 已公布結果的題數（紀錄只含這些題目）
 */
public record GameRecordSummary(long id, String title, String roomCode, GameEndReason reason, int secondsPerQuestion,
                                int questionCount, int questionsPlayed, int playerCount, String startedAt,
                                String finishedAt) {
}
