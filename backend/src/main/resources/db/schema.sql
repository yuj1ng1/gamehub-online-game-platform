SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS juwan_game
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE juwan_game;

-- 1. 用户账户表
CREATE TABLE IF NOT EXISTS sys_user (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '用户主键ID（业务标识 U_<id>）',
    username        VARCHAR(16)  NOT NULL COMMENT '登录用户名（4~16位字母数字下划线）',
    password_hash   VARCHAR(100) NOT NULL COMMENT 'BCrypt 加盐密码哈希',
    nickname        VARCHAR(12)  NOT NULL COMMENT '显示昵称（2~12字）',
    avatar_code     VARCHAR(32)  NOT NULL DEFAULT 'avatar_01' COMMENT '预设头像编码',
    role            ENUM('USER', 'ADMIN') NOT NULL DEFAULT 'USER' COMMENT '用户角色',
    status          ENUM('NORMAL', 'BANNED') NOT NULL DEFAULT 'NORMAL' COMMENT '账户状态',
    mute_until      DATETIME(3)  NULL COMMENT '禁言截止时间（NULL表示未禁言，9999-12-31表示永久）',
    ban_until       DATETIME(3)  NULL COMMENT '封禁截止时间（NULL表示未封禁，9999-12-31表示永久）',
    ban_reason      VARCHAR(128) NULL COMMENT '封禁原因说明',
    last_login_at   DATETIME(3)  NULL COMMENT '最近登录时间',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sys_user_username (username) COMMENT '防止注册用户名重复',
    KEY idx_sys_user_nickname (nickname),
    KEY idx_sys_user_status (status, ban_until)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='平台注册用户与管理员账户表';

-- 2. 好友关系与申请表
CREATE TABLE IF NOT EXISTS user_friendship (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    requester_id    BIGINT       NOT NULL COMMENT '发起申请的用户ID',
    addressee_id    BIGINT       NOT NULL COMMENT '接收申请的用户ID',
    pair_min_id     BIGINT       GENERATED ALWAYS AS (LEAST(requester_id, addressee_id)) STORED
        COMMENT '用户对中较小的ID，用于无方向防重',
    pair_max_id     BIGINT       GENERATED ALWAYS AS (GREATEST(requester_id, addressee_id)) STORED
        COMMENT '用户对中较大的ID，用于无方向防重',
    status          ENUM('PENDING', 'ACCEPTED', 'REJECTED', 'DELETED') NOT NULL DEFAULT 'PENDING'
        COMMENT '好友申请与关系的当前状态',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_friend_pair (pair_min_id, pair_max_id) COMMENT '同一无方向用户对只保留一条关系',
    KEY idx_addressee_status (addressee_id, status),
    KEY idx_requester_status (requester_id, status),
    CONSTRAINT chk_not_self_friend CHECK (requester_id <> addressee_id),
    CONSTRAINT fk_friend_requester FOREIGN KEY (requester_id) REFERENCES sys_user (id),
    CONSTRAINT fk_friend_addressee FOREIGN KEY (addressee_id) REFERENCES sys_user (id)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='普通注册用户双向好友关系表';

-- 3. 游戏目录配置表
CREATE TABLE IF NOT EXISTS game_catalog (
    game_code            VARCHAR(24)  NOT NULL
        COMMENT '游戏唯一枚举: GOMOKU / DRAW_GUESS / UNDERCOVER / MINESWEEPER',
    game_name            VARCHAR(32)  NOT NULL COMMENT '游戏展示名称',
    min_players          TINYINT      NOT NULL COMMENT '最少开局人数',
    max_players          TINYINT      NOT NULL COMMENT '最多在座人数',
    status               ENUM('OPEN', 'MAINTENANCE') NOT NULL DEFAULT 'OPEN' COMMENT '运行状态',
    sort_weight          INT          NOT NULL DEFAULT 100 COMMENT '大厅排序权重（数值越大越靠前）',
    default_config_json  JSON         NOT NULL COMMENT '默认规则参数JSON',
    announcement         VARCHAR(255) NOT NULL DEFAULT '' COMMENT '大厅公告说明',
    maintenance_msg      VARCHAR(128) NOT NULL DEFAULT '该游戏已进入维护状态，请更换其他游戏或稍后再试' COMMENT '维护提示语',
    updated_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最近更新时间',
    PRIMARY KEY (game_code)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='平台内置4款游戏目录与启停配置表';

-- 4. 你画我猜词库表
CREATE TABLE IF NOT EXISTS word_draw_guess (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    word_text       VARCHAR(16)  NOT NULL COMMENT '谜底词语（2~8个汉字，全局唯一）',
    word_length     TINYINT      NOT NULL COMMENT '字数（后端自动计算）',
    category        VARCHAR(16)  NOT NULL COMMENT '所属分类（动物/食物/日常用品/成语/运动等）',
    enabled         TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '1-启用 0-停用',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_draw_word_text (word_text) COMMENT '防止谜底词语重复',
    KEY idx_draw_enabled_cat (enabled, category)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='你画我猜词库表';

-- 5. 谁是卧底词对表（含正反防重生成列）
CREATE TABLE IF NOT EXISTS word_undercover_pair (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    word_a          VARCHAR(16)  NOT NULL COMMENT '词项A',
    word_b          VARCHAR(16)  NOT NULL COMMENT '词项B',
    norm_min        VARCHAR(16)  GENERATED ALWAYS AS (LEAST(word_a, word_b)) STORED
        COMMENT '词对按库排序规则归一化后的较小词项',
    norm_max        VARCHAR(16)  GENERATED ALWAYS AS (GREATEST(word_a, word_b)) STORED
        COMMENT '词对按库排序规则归一化后的较大词项',
    category        VARCHAR(16)  NOT NULL COMMENT '所属分类',
    enabled         TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '1-启用 0-停用',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_undercover_pair (norm_min, norm_max) COMMENT '防止同一词对按正反两种顺序重复入库',
    KEY idx_undercover_enabled (enabled, category),
    CONSTRAINT chk_undercover_diff CHECK (word_a <> word_b)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='谁是卧底词对库表（物理防正反重复）';

-- 6. 对局结算主记录表
CREATE TABLE IF NOT EXISTS match_record (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    match_no            VARCHAR(40)  NOT NULL COMMENT '全局唯一对局编号（幂等防重键）',
    room_code           CHAR(6)      NOT NULL COMMENT '当时房间码',
    game_code           VARCHAR(24)  NOT NULL COMMENT '所属游戏编码',
    start_time          DATETIME(3)  NOT NULL COMMENT '开局时间',
    end_time            DATETIME(3)  NOT NULL COMMENT '终局时间',
    duration_ms         INT          NOT NULL COMMENT '对局总耗时(毫秒)',
    valid_player_count  TINYINT      NOT NULL COMMENT '开局有效参与在座人数(2~6)',
    end_type            ENUM('NORMAL', 'EARLY_END') NOT NULL COMMENT 'NORMAL-正常完赛 / EARLY_END-认输或判离提前结束',
    summary_json        JSON         NOT NULL COMMENT '局内摘要(含五子棋步数/卧底词对与阵营/扫雷难度与P1里程碑对比等)',
    created_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_match_no (match_no) COMMENT '结算事件按对局编号幂等写入',
    KEY idx_match_game_time (game_code, end_time DESC),
    CONSTRAINT fk_match_game_code FOREIGN KEY (game_code) REFERENCES game_catalog (game_code)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='有效对局结算主记录表';

-- 7. 对局玩家明细表（支持注册用户与游客混合对局快照）
CREATE TABLE IF NOT EXISTS match_participant (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    match_no            VARCHAR(40)  NOT NULL COMMENT '关联对局编号',
    seat_no             TINYINT      NOT NULL COMMENT '座位号（0~5）',
    actor_type          ENUM('USER', 'GUEST') NOT NULL COMMENT '参与者类型',
    user_id             BIGINT       NULL COMMENT '账号 ID，含管理员（游客固定为 NULL）',
    display_nickname    VARCHAR(12)  NOT NULL COMMENT '开局时昵称快照（含游客昵称）',
    in_game_role        VARCHAR(24)  NOT NULL COMMENT '局内角色：BLACK/WHITE/PLAYER/CIVILIAN/UNDERCOVER/BLANK',
    rank_no             TINYINT      NOT NULL COMMENT '本局排名（1为最佳，并列相同）',
    outcome             ENUM('WIN', 'LOSE', 'DRAW', 'DNF') NOT NULL COMMENT '个人结算结果',
    score_value         INT          NOT NULL DEFAULT 0 COMMENT '你画我猜得分（其余游戏为0或1/0胜负值）',
    duration_score_ms   INT          NULL COMMENT '同图扫雷核算用时（实际ms + 踩雷*15000，DNF为NULL）',
    mine_hits           TINYINT      NULL COMMENT '同图扫雷踩雷次数',
    actual_finish_ms    INT          NULL COMMENT '同图扫雷实际完赛用时(毫秒)',
    pace_samples_json   JSON         NULL COMMENT 'P1扩展: 扫雷个人每5秒进度及25/50/75/100%里程碑时刻',
    is_forfeit          TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否中途超时判离或封禁移出',
    created_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_match_seat (match_no, seat_no) COMMENT '同一对局座位只保留一条结算明细',
    KEY idx_participant_user_time (user_id, created_at DESC),
    CONSTRAINT fk_participant_match FOREIGN KEY (match_no) REFERENCES match_record (match_no),
    CONSTRAINT fk_participant_user FOREIGN KEY (user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='对局玩家结算明细表';

-- 8. 注册用户分游戏聚合统计表（仅普通USER写入，支撑个人中心与五个榜单）
CREATE TABLE IF NOT EXISTS user_game_stats (
    id                    BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    user_id               BIGINT       NOT NULL COMMENT '普通注册用户ID',
    game_code             VARCHAR(24)  NOT NULL COMMENT '游戏编码',
    valid_matches         INT          NOT NULL DEFAULT 0 COMMENT '有效对局总场次',
    win_matches           INT          NOT NULL DEFAULT 0 COMMENT '获胜场次',
    draw_matches          INT          NOT NULL DEFAULT 0 COMMENT '平局场次',
    forfeit_matches       INT          NOT NULL DEFAULT 0 COMMENT '判离场次',
    total_score           BIGINT       NOT NULL DEFAULT 0 COMMENT '累计积分（主要服务你画我猜）',
    best_beginner_ms      INT          NULL COMMENT '扫雷初级最快核算用时(ms)',
    best_beginner_at      DATETIME(3)  NULL COMMENT '初级最佳达成时刻',
    best_intermediate_ms  INT          NULL COMMENT '扫雷中级最快核算用时(ms)',
    best_intermediate_at  DATETIME(3)  NULL COMMENT '中级最佳达成时刻',
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_game (user_id, game_code) COMMENT '每个注册用户每种游戏只保留一条统计',
    KEY idx_board_score (game_code, total_score DESC, valid_matches ASC),
    KEY idx_board_wins (game_code, win_matches DESC, valid_matches ASC),
    KEY idx_board_mine_beg (game_code, best_beginner_ms ASC, best_beginner_at ASC),
    KEY idx_board_mine_int (game_code, best_intermediate_ms ASC, best_intermediate_at ASC),
    CONSTRAINT fk_stats_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT fk_stats_game FOREIGN KEY (game_code) REFERENCES game_catalog (game_code)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='普通注册用户分游戏统计表';

-- 9. 管理员后台治理操作审计日志表（只追加、禁删改）
CREATE TABLE IF NOT EXISTS admin_audit_log (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '物理记录主键',
    admin_user_id   BIGINT       NOT NULL COMMENT '操作管理员ID',
    action_type     ENUM(
                        'WORD_CHANGE',
                        'GAME_TOGGLE',
                        'ROOM_FORCE_DISMISS',
                        'USER_MUTE',
                        'USER_BAN',
                        'USER_UNBAN',
                        'LEADERBOARD_REFRESH'
                    ) NOT NULL COMMENT '操作类型',
    target_type     VARCHAR(24)  NOT NULL COMMENT '目标对象类型: WORD/GAME/ROOM/USER/LEADERBOARD',
    target_id       VARCHAR(64)  NOT NULL COMMENT '目标对象标识(词ID/游戏码/房间码/用户ID)',
    reason          VARCHAR(255) NOT NULL DEFAULT '' COMMENT '处置原因或操作备注',
    detail_json     JSON         NULL COMMENT '操作前后差异摘要',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_audit_time (created_at DESC),
    KEY idx_audit_admin (admin_user_id, created_at DESC),
    CONSTRAINT fk_audit_admin FOREIGN KEY (admin_user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT='管理员后台治理审计日志表';
