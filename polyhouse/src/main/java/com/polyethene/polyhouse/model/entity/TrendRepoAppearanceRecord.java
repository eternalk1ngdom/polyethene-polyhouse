package com.polyethene.polyhouse.model.entity;

import java.time.LocalDate;

/**
 * 星潮逐期上榜轻量流水行实体（对应 005 迁移表 tool_trend_repo_appearance）。
 * 支撑单项目站内历史轨迹与 30 日多周期轻聚合，仅供服务端内部读写。
 * @param repoKey 规范去重键（与目录表主键一致）
 * @param periodDate 日报北京时间日期
 * @param fullName 当期仓库全名 owner/repo
 * @param rankNum 当期榜单名次（1～25）
 * @param totalStars 当期总星标数，未知为 null
 * @param starsAdded 当期新增星标数，未知为 null
 * @param primaryLanguage 当期主要编程语言
 * @param category 当期有效解读赛道代号，未分类为 null
 * @param insightStatus 当期解读状态代号
 * @param boardStatus 当期榜单变动状态（UPDATED / UNCHANGED）
 * @param duplicateOfDate 仅 UNCHANGED 时非空，指向本轮连续同榜首发有效日
 * @param isRisingStar 当期快照是否命中早期潜力新星规则
 */
public record TrendRepoAppearanceRecord(
        String repoKey,
        LocalDate periodDate,
        String fullName,
        int rankNum,
        Long totalStars,
        Long starsAdded,
        String primaryLanguage,
        String category,
        String insightStatus,
        String boardStatus,
        LocalDate duplicateOfDate,
        boolean isRisingStar
) { }
