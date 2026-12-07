package com.polyethene.polyhouse.model.entity;

import java.time.LocalDate;

/**
 * 星潮公开日报单期轻量摘要投影，仅包含期号与 64 位榜单内容指纹（不携带大 JSON payload）。
 * @param periodDate 日报期号（北京时间）
 * @param boardFingerprint 当期严格内容指纹（64 位小写 SHA-256）；未回填的历史旧行为 null
 */
public record TrendPeriodDigest(LocalDate periodDate, String boardFingerprint) {
}
