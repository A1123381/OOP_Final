package com.exambattle.server.dao;

import com.exambattle.server.dao.GameRecords.RecordDetail;
import com.exambattle.server.dao.GameRecords.RecordRow;

import java.util.List;
import java.util.Optional;

/** 競賽紀錄（game_records 與其明細）的存取介面，D-047。 */
public interface GameRecordDao {

    /**
     * 在同一個交易內寫入紀錄、題目快照、參賽者與全部作答。
     * 已被刪除的題目寫入 NULL 的 question_id；不存在的使用者寫入 NULL 的 user_id。
     *
     * @return 新紀錄的 id
     */
    long save(RecordDetail record);

    /** 房主的紀錄，依結束時間由新到舊。 */
    List<RecordRow> listByHost(long hostId);

    Optional<RecordDetail> find(long recordId);

    /** 刪除紀錄與明細；回傳是否有刪除。 */
    boolean delete(long recordId);
}
