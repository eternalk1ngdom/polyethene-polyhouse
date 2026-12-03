-- MySQL 8.0 / TiDB Cloud 已有 001 库增量升级整合脚本（等价于按序执行 010～018 全部 9 份迁移）。
-- 前提：目标库已由 001_schema.sql 初始化完成（含 13 张基础表），且尚未执行过 010～018 中的星潮/卡面表。
-- 约定：不执行 USE、不修改 001 既有账号/审核/成长表、不自动在应用启动时运行；DDL 非整体事务。
-- 警告：执行前请先核对 `SHOW TABLES;` 并备份/快照；若目标库已执行过历史分步迁移 010～018 中的部分脚本，切勿整份重跑，
--       请从本文件或 Git 历史（提交 48eeac7 及以前）按缺失情况挑选对应片段执行。原 010～018 分步脚本已收口合并至本文件。

-- ============================================================================
-- 1. 星潮日报不可变版本与公开指针（原 010_trend_reports.sql）
-- ============================================================================
CREATE TABLE tool_trend_report_version (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '幂等发布UUID',
    period_date DATE NOT NULL COMMENT '采集开始时的北京时间日期',
    captured_at DATETIME(6) NOT NULL COMMENT '实际采集开始时间UTC',
    payload JSON NOT NULL COMMENT '不含README正文的不可变公开报告',
    PRIMARY KEY (id),
    UNIQUE KEY uk_trend_version_day (period_date, id),
    KEY idx_trend_version_date (period_date, captured_at),
    CONSTRAINT chk_trend_report_object CHECK (JSON_TYPE(payload) = 'OBJECT')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='技术雷达已发布历史版本';

CREATE TABLE tool_trend_daily (
    period_date DATE NOT NULL COMMENT '每个北京时间日期一个公开期号',
    report_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '当前已发布版本，空则不公开',
    PRIMARY KEY (period_date),
    UNIQUE KEY uk_trend_daily_report (report_id),
    -- 把日期也纳入外键，数据库拒绝把另一日版本挂到当前期号。
    CONSTRAINT fk_trend_daily_report FOREIGN KEY (period_date, report_id) REFERENCES tool_trend_report_version(period_date, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='技术雷达公开日报指针';

-- ============================================================================
-- 2. 星潮 AI 十元月预算、仓库槽位与单仓付费事实（原 011_trend_ai.sql + 017 单仓缓存命中列）
-- ============================================================================
CREATE TABLE tool_trend_ai_month (
    month_key CHAR(7) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY COMMENT '北京月份YYYY-MM',
    used_micros BIGINT NOT NULL DEFAULT 0 COMMENT '已结算微元',
    held_micros BIGINT NOT NULL DEFAULT 0 COMMENT '预留及待核对微元',
    suspended BOOLEAN NOT NULL DEFAULT FALSE COMMENT '用量异常时停止本月新请求',
    CONSTRAINT chk_trend_ai_month CHECK (used_micros >= 0 AND held_micros >= 0 AND used_micros + held_micros <= 10000000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='雷达AI十元月预算';

CREATE TABLE tool_trend_ai_repository (
    repository_id BIGINT PRIMARY KEY COMMENT 'GitHub稳定编号',
    active_request CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '未结束付费请求的执行槽',
    payload JSON NULL COMMENT '最近成功解读，不含README正文',
    CONSTRAINT chk_trend_ai_repository CHECK (repository_id > 0 AND (payload IS NULL OR JSON_TYPE(payload) = 'OBJECT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='雷达AI仓库缓存和执行槽';

CREATE TABLE tool_trend_ai_request (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY COMMENT '确定性幂等请求UUID',
    month_key CHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    repository_id BIGINT NOT NULL,
    readme_sha VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model VARCHAR(32) NOT NULL,
    rule_version VARCHAR(32) NOT NULL,
    state VARCHAR(16) NOT NULL COMMENT 'RESERVED/UNKNOWN/SETTLED/CANCELLED',
    reserved_micros BIGINT NOT NULL,
    charged_micros BIGINT NULL,
    input_bound INT NOT NULL,
    output_bound INT NOT NULL,
    input_rate DECIMAL(12,6) NOT NULL COMMENT '人民币每百万token',
    output_rate DECIMAL(12,6) NOT NULL,
    prompt_tokens INT NULL,
    completion_tokens INT NULL,
    outcome VARCHAR(40) NULL COMMENT '固定原因代号，不存原始错误',
    created_at DATETIME(6) NOT NULL COMMENT '预留时间UTC',
    cache_hit_tokens INT NULL COMMENT '上游返回的 prompt_cache_hit_tokens，旧行或人工关闭为 NULL',
    cache_miss_tokens INT NULL COMMENT '上游返回的 prompt_cache_miss_tokens，旧行或人工关闭为 NULL',
    estimated_actual_micros BIGINT NULL COMMENT '按缓存命中与北京时间工作日高峰/空闲时段估算的参考实扣微元',
    KEY idx_trend_ai_request_month (month_key, state),
    CONSTRAINT fk_trend_ai_request_month FOREIGN KEY (month_key) REFERENCES tool_trend_ai_month(month_key),
    CONSTRAINT fk_trend_ai_request_repo FOREIGN KEY (repository_id) REFERENCES tool_trend_ai_repository(repository_id),
    CONSTRAINT chk_trend_ai_request CHECK (state IN ('RESERVED','UNKNOWN','SETTLED','CANCELLED')
        AND reserved_micros > 0 AND reserved_micros <= 10000000
        AND (charged_micros IS NULL OR charged_micros BETWEEN 0 AND reserved_micros)
        AND input_bound > 0 AND output_bound > 0 AND input_rate > 0 AND output_rate > 0
        AND ((state IN ('RESERVED','UNKNOWN') AND charged_micros IS NULL)
            OR (state IN ('SETTLED','CANCELLED') AND charged_micros IS NOT NULL))
        AND (state <> 'CANCELLED' OR charged_micros = 0)),
    CONSTRAINT chk_trend_ai_req_cache_tokens CHECK (
        (cache_hit_tokens IS NULL OR cache_hit_tokens >= 0)
        AND (cache_miss_tokens IS NULL OR cache_miss_tokens >= 0)
        AND (estimated_actual_micros IS NULL OR estimated_actual_micros >= 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='雷达AI付费事实，不随超时自动重发';

-- ============================================================================
-- 3. 星潮任务单槽与定时急停开关（原 012_trend_jobs.sql + 014 定时身份放宽 + 018 急停开关）
-- ============================================================================
CREATE TABLE tool_trend_job (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_id BIGINT NULL,
    credential_version BIGINT NULL,
    ai_requested BOOLEAN NOT NULL,
    generation BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    phase VARCHAR(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    started_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    lease_until DATETIME(6) NULL,
    deadline DATETIME(6) NOT NULL,
    report_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reason VARCHAR(32) NULL,
    PRIMARY KEY (id),
    KEY idx_trend_job_retention (state, completed_at),
    CONSTRAINT ck_trend_job_state CHECK (state IN ('QUEUED','RUNNING','SUCCEEDED','PARTIAL','FAILED','INTERRUPTED')),
    CONSTRAINT ck_trend_job_phase CHECK (phase IN ('QUEUED','COLLECTING','ANALYZING','PUBLISHING','DONE')),
    CONSTRAINT ck_trend_job_completion CHECK (
        (state IN ('QUEUED','RUNNING') AND completed_at IS NULL AND report_id IS NULL)
        OR (state IN ('SUCCEEDED','PARTIAL') AND completed_at IS NOT NULL AND report_id IS NOT NULL)
        OR (state IN ('FAILED','INTERRUPTED') AND completed_at IS NOT NULL AND report_id IS NULL)
    ),
    CONSTRAINT ck_trend_job_actor_source CHECK (generation > 0 AND
        ((actor_id IS NULL AND credential_version IS NULL) OR
         (actor_id IS NOT NULL AND credential_version IS NOT NULL AND actor_id > 0 AND credential_version >= 0))),
    CONSTRAINT fk_trend_job_report FOREIGN KEY (report_id) REFERENCES tool_trend_report_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='技术雷达有界任务事实；不保存登录令牌或源材料';

CREATE TABLE tool_trend_job_slot (
    singleton_id TINYINT NOT NULL,
    active_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    generation BIGINT NOT NULL DEFAULT 0,
    last_accepted_at DATETIME(6) NULL,
    schedule_paused BOOLEAN NOT NULL DEFAULT FALSE
        COMMENT '屋主人工急停开关：TRUE 时阻断每日自动采集与自动简报，不越过服务端总闸',
    PRIMARY KEY (singleton_id),
    CONSTRAINT ck_trend_job_singleton CHECK (singleton_id = 1 AND generation >= 0),
    CONSTRAINT fk_trend_job_active FOREIGN KEY (active_id) REFERENCES tool_trend_job(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库单槽及执行代数；不是可失效的Redis防重锁';

INSERT INTO tool_trend_job_slot(singleton_id) VALUES (1);

-- ============================================================================
-- 4. 星潮单仓保守预算关闭审计（原 013_trend_ai_resolution.sql）
-- ============================================================================
CREATE TABLE tool_trend_ai_resolution (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '屋主本次处理意图UUID',
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_id BIGINT NOT NULL COMMENT '当时已核验的屋主编号快照，不随账号变化改写',
    month_key CHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    accounted_micros BIGINT NOT NULL COMMENT '将原预留上限计入预算，不代表平台实际扣费',
    reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '固定原因，不接收自由文本',
    completed_at DATETIME(6) NOT NULL COMMENT '数据库UTC时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_trend_ai_resolution_request (request_id),
    KEY idx_trend_ai_resolution_month (month_key),
    CONSTRAINT fk_trend_ai_resolution_request FOREIGN KEY (request_id) REFERENCES tool_trend_ai_request(id),
    CONSTRAINT fk_trend_ai_resolution_month FOREIGN KEY (month_key) REFERENCES tool_trend_ai_month(month_key),
    CONSTRAINT ck_trend_ai_resolution CHECK (actor_id > 0 AND accounted_micros BETWEEN 1 AND 10000000
        AND reason IN ('PROVIDER_RECORD_CHECKED','RESULT_UNRECOVERABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='雷达AI保守预算关闭审计，不修改平台账单';

-- ============================================================================
-- 5. 星潮每日定时受理事实（原 014_trend_schedule.sql）
-- ============================================================================
CREATE TABLE tool_trend_schedule (
    period_date DATE NOT NULL COMMENT '受理时北京日期，绝不补造过去榜单',
    attempt TINYINT NOT NULL COMMENT '0首次，1唯一安全补偿',
    job_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL COMMENT '数据库UTC受理时间',
    PRIMARY KEY (period_date,attempt),
    UNIQUE KEY uk_trend_schedule_job (job_id),
    CONSTRAINT ck_trend_schedule_attempt CHECK (attempt IN (0,1)),
    CONSTRAINT fk_trend_schedule_job FOREIGN KEY (job_id) REFERENCES tool_trend_job(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='每日受理事实，随超过90天的终结任务清理';

-- ============================================================================
-- 6. 星潮 7 日风口简报槽位、付费事实与关闭审计（原 015_trend_briefings.sql + 017 简报缓存命中列）
-- ============================================================================
CREATE TABLE tool_trend_briefing (
    anchor_date DATE NOT NULL COMMENT '观察窗口锚点日期（北京时间）',
    window_start DATE NULL COMMENT '最近有效稿覆盖窗口起始日',
    window_end DATE NULL COMMENT '最近有效稿覆盖窗口结束日（等于anchor_date）',
    covered_days TINYINT NULL COMMENT '最近有效稿实际覆盖天数（3至7）',
    sample_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '最近有效稿样本档位：LIMITED或SUFFICIENT',
    source_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '最近有效稿输入快照SHA-256指纹',
    model VARCHAR(32) NULL COMMENT '最近有效稿使用的模型标识',
    rule_version VARCHAR(32) NULL COMMENT '最近有效稿使用的规则版本',
    active_request CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '未结束付费请求的执行槽',
    payload JSON NULL COMMENT '最近有效脱敏简报正文，不含原始Prompt',
    generated_at DATETIME(6) NULL COMMENT '最近有效稿生成时间UTC',
    PRIMARY KEY (anchor_date),
    CONSTRAINT chk_trend_briefing CHECK (
        (payload IS NULL AND window_start IS NULL AND window_end IS NULL AND covered_days IS NULL
            AND sample_status IS NULL AND source_fingerprint IS NULL AND model IS NULL
            AND rule_version IS NULL AND generated_at IS NULL)
        OR (payload IS NOT NULL AND JSON_TYPE(payload) = 'OBJECT'
            AND window_start IS NOT NULL AND window_end = anchor_date AND window_start <= window_end
            AND covered_days BETWEEN 3 AND 7
            AND sample_status IN ('LIMITED', 'SUFFICIENT')
            AND source_fingerprint IS NOT NULL AND model IS NOT NULL
            AND rule_version IS NOT NULL AND generated_at IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮7日风口简报有效稿与并发执行槽';

CREATE TABLE tool_trend_briefing_request (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '确定性幂等请求UUID',
    month_key CHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '北京月份YYYY-MM',
    anchor_date DATE NOT NULL COMMENT '观察窗口锚点日期（北京时间）',
    source_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '本次输入快照SHA-256指纹',
    model VARCHAR(32) NOT NULL COMMENT '模型标识',
    rule_version VARCHAR(32) NOT NULL COMMENT '规则版本',
    state VARCHAR(16) NOT NULL COMMENT 'RESERVED/UNKNOWN/SETTLED/CANCELLED',
    reserved_micros BIGINT NOT NULL COMMENT '预留微元上限',
    charged_micros BIGINT NULL COMMENT '最终结算微元',
    input_bound INT NOT NULL COMMENT '保守输入token上界',
    output_bound INT NOT NULL COMMENT '最大输出token上界',
    input_rate DECIMAL(12,6) NOT NULL COMMENT '人民币每百万输入token',
    output_rate DECIMAL(12,6) NOT NULL COMMENT '人民币每百万输出token',
    prompt_tokens INT NULL COMMENT '上游返回输入token',
    completion_tokens INT NULL COMMENT '上游返回输出token',
    outcome VARCHAR(40) NULL COMMENT '固定原因代号，不存原始错误',
    created_at DATETIME(6) NOT NULL COMMENT '预留时间UTC',
    cache_hit_tokens INT NULL COMMENT '上游返回的 prompt_cache_hit_tokens，旧行或人工关闭为 NULL',
    cache_miss_tokens INT NULL COMMENT '上游返回的 prompt_cache_miss_tokens，旧行或人工关闭为 NULL',
    estimated_actual_micros BIGINT NULL COMMENT '按缓存命中与北京时间工作日高峰/空闲时段估算的参考实扣微元',
    PRIMARY KEY (id),
    KEY idx_trend_briefing_request_month (month_key, state),
    KEY idx_trend_briefing_request_anchor (anchor_date, created_at),
    CONSTRAINT fk_trend_briefing_request_month FOREIGN KEY (month_key) REFERENCES tool_trend_ai_month(month_key),
    CONSTRAINT fk_trend_briefing_request_anchor FOREIGN KEY (anchor_date) REFERENCES tool_trend_briefing(anchor_date),
    CONSTRAINT chk_trend_briefing_request CHECK (
        state IN ('RESERVED', 'UNKNOWN', 'SETTLED', 'CANCELLED')
        AND reserved_micros > 0 AND reserved_micros <= 10000000
        AND (charged_micros IS NULL OR charged_micros BETWEEN 0 AND reserved_micros)
        AND input_bound > 0 AND output_bound > 0 AND input_rate > 0 AND output_rate > 0
        AND ((state IN ('RESERVED', 'UNKNOWN') AND charged_micros IS NULL)
            OR (state IN ('SETTLED', 'CANCELLED') AND charged_micros IS NOT NULL))
        AND (state <> 'CANCELLED' OR charged_micros = 0)
    ),
    CONSTRAINT chk_trend_briefing_req_cache_tokens CHECK (
        (cache_hit_tokens IS NULL OR cache_hit_tokens >= 0)
        AND (cache_miss_tokens IS NULL OR cache_miss_tokens >= 0)
        AND (estimated_actual_micros IS NULL OR estimated_actual_micros >= 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮7日风口简报付费事实，不随超时自动重发';

CREATE TABLE tool_trend_briefing_resolution (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '屋主本次处理意图UUID',
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原简报AI请求UUID',
    actor_id BIGINT NOT NULL COMMENT '当时已核验的屋主编号快照，不随账号变化改写',
    month_key CHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原预留北京月份YYYY-MM',
    accounted_micros BIGINT NOT NULL COMMENT '将原预留上限计入预算，不代表平台实际扣费',
    reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '固定原因，不接收自由文本',
    completed_at DATETIME(6) NOT NULL COMMENT '数据库UTC时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_trend_briefing_resolution_request (request_id),
    KEY idx_trend_briefing_resolution_month (month_key),
    CONSTRAINT fk_trend_briefing_resolution_request FOREIGN KEY (request_id) REFERENCES tool_trend_briefing_request(id),
    CONSTRAINT fk_trend_briefing_resolution_month FOREIGN KEY (month_key) REFERENCES tool_trend_ai_month(month_key),
    CONSTRAINT chk_trend_briefing_resolution CHECK (
        actor_id > 0 AND accounted_micros BETWEEN 1 AND 10000000
        AND reason IN ('PROVIDER_RECORD_CHECKED', 'RESULT_UNRECOVERABLE')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮7日风口简报保守预算关闭审计，不修改平台账单';

-- ============================================================================
-- 7. 个人中心卡面皮肤购买与佩戴偏好（原 016_profile_covers.sql）
-- ============================================================================
CREATE TABLE IF NOT EXISTS sys_profile_cover_purchase (
    user_id BIGINT NOT NULL,
    cover_key VARCHAR(24) NOT NULL,
    spent INT NOT NULL,
    purchased_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, cover_key),
    CHECK (spent > 0),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS sys_profile_cover_preference (
    user_id BIGINT PRIMARY KEY,
    cover_key VARCHAR(24) NOT NULL,
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

-- ============================================================================
-- 回退提示：优先关闭对应业务功能开关并保留审计与费用表；确需整批移除须先备份并确认无未结清预留，
-- 再按外键逆序执行 DROP TABLE：
--   sys_profile_cover_preference, sys_profile_cover_purchase,
--   tool_trend_briefing_resolution, tool_trend_briefing_request, tool_trend_briefing,
--   tool_trend_schedule, tool_trend_ai_resolution, tool_trend_job_slot, tool_trend_job,
--   tool_trend_ai_request, tool_trend_ai_repository, tool_trend_ai_month,
--   tool_trend_daily, tool_trend_report_version。
-- ============================================================================
