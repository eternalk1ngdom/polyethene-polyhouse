package com.polyethene.polyhouse.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;

/**
 * GitHub 官方周榜/月榜单条脱敏展示视图；不含 README 原文、模型推理过程或上游内部诊断。
 *
 * @param rankNum            官方原榜名次（1～25）
 * @param repositoryId       GitHub 数字稳定编号（字符串传输，未知为 null）
 * @param fullName           仓库全名 owner/repo
 * @param repoUrl            经白名单校验的 GitHub HTTPS 仓库直链
 * @param description        GitHub 原始公开简介，缺失为 null
 * @param primaryLanguage    主要编程语言，未知为 null
 * @param totalStars         总星标数，未知为 null
 * @param starsAdded         本周期新增星标数（本周或本月），未知为 null
 * @param forksCount         Fork 数，未知为 null
 * @param seenInDailyArchive 是否曾在站内日榜目录出现过（false 表示慢热新面孔）
 * @param latestDailyPeriod  若曾在日榜现身，最近一次上日榜的北京日期，便于联动站内日刊与轨迹卡
 * @param insightStatus      解读状态：REUSED（站内零费用复用）、ANALYZED（限量新补解读）或 BRIEF_ONLY（原榜简览）
 * @param insight            已有中文解读时附完整精读视图，原榜简览为 null
 */
public record TrendPeriodBoardItemVO(int rankNum,
                                     String repositoryId,
                                     String fullName,
                                     String repoUrl,
                                     String description,
                                     String primaryLanguage,
                                     Long totalStars,
                                     Long starsAdded,
                                     Long forksCount,
                                     boolean seenInDailyArchive,
                                     @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate latestDailyPeriod,
                                     String insightStatus,
                                     TrendInsightVO insight) {
}
