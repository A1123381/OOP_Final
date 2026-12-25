package com.exambattle.common.protocol.game;

/** 競賽結束的原因。 */
public enum GameEndReason {
    /** 全部題目完成。 */
    FINISHED,
    /** 房主提前結束。 */
    ENDED_BY_OWNER,
    /** 房主離開，房間解散（v0.12，只出現在競賽紀錄，不會出現在 GAME_OVER）。 */
    ROOM_CLOSED
}
