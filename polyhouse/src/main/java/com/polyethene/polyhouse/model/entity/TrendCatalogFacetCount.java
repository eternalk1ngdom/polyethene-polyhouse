package com.polyethene.polyhouse.model.entity;

/**
 * 星潮去重项目目录表分面计数内部载体（供编程语言与技术赛道聚合查询共用）。
 * @param name 分面值（语言名或赛道代号）
 * @param count 对应去重项目数量
 */
public record TrendCatalogFacetCount(String name, long count) { }
