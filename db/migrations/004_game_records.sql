-- 競賽紀錄（D-047，協定 v0.12）。
-- 給 1.0.0 以前建立的資料庫使用；新安裝直接執行 db/schema.sql 即可。可以重複執行。

-- 競賽紀錄（D-047）：每場多人競賽結束時存一筆，只有開始競賽的房主（host_id）看得到。
-- 時間一律以 UTC 寫入 DATETIME(3)。
CREATE TABLE IF NOT EXISTS game_records (
    id                   BIGINT       NOT NULL AUTO_INCREMENT,
    host_id              BIGINT       NOT NULL,
    title                VARCHAR(250) NOT NULL,
    room_code            VARCHAR(16)  NOT NULL,
    end_reason           VARCHAR(20)  NOT NULL,
    seconds_per_question INT          NOT NULL,
    question_count       INT          NOT NULL,
    questions_played     INT          NOT NULL,
    started_at           DATETIME(3)  NOT NULL,
    finished_at          DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_game_records_host (host_id, finished_at),
    CONSTRAINT fk_game_records_host FOREIGN KEY (host_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- 競賽中已公布結果的題目快照（JSON，含正確答案與解說）；question_id 在題目刪除後變成 NULL。
CREATE TABLE IF NOT EXISTS game_record_questions (
    record_id         BIGINT     NOT NULL,
    position          INT        NOT NULL,
    question_id       BIGINT     NULL,
    question_snapshot MEDIUMTEXT NOT NULL,
    PRIMARY KEY (record_id, position),
    CONSTRAINT fk_grq_record FOREIGN KEY (record_id) REFERENCES game_records (id) ON DELETE CASCADE,
    CONSTRAINT fk_grq_question FOREIGN KEY (question_id) REFERENCES questions (id) ON DELETE SET NULL
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- 參賽者。手機訪客（D-046）與已刪除的帳號 user_id 為 NULL，以 display_name 列出。
CREATE TABLE IF NOT EXISTS game_record_players (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    record_id     BIGINT      NOT NULL,
    position      INT         NOT NULL,
    user_id       BIGINT      NULL,
    display_name  VARCHAR(32) NOT NULL,
    is_guest      TINYINT(1)  NOT NULL,
    left_early    TINYINT(1)  NOT NULL,
    final_rank    INT         NOT NULL,
    score         INT         NOT NULL,
    correct_count INT         NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_grp_position (record_id, position),
    CONSTRAINT fk_grp_record FOREIGN KEY (record_id) REFERENCES game_records (id) ON DELETE CASCADE,
    CONSTRAINT fk_grp_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE SET NULL
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- 每位參賽者每一題的作答。answer 為 JSON（AnswerData），沒有作答時為 NULL。
CREATE TABLE IF NOT EXISTS game_record_answers (
    player_id  BIGINT       NOT NULL,
    position   INT          NOT NULL,
    answer     TEXT         NULL,
    score      DECIMAL(5,4) NOT NULL,
    is_correct TINYINT(1)   NOT NULL,
    points     INT          NOT NULL,
    PRIMARY KEY (player_id, position),
    CONSTRAINT fk_gra_player FOREIGN KEY (player_id) REFERENCES game_record_players (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;
