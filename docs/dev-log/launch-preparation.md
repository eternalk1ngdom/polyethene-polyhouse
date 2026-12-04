# 云端上线验收清单

当前架构与已完成事项见 [v1.0-dev.13](v1.0-dev.13.md)。本清单替代早期主机采购和本机穿透方案。

本地容器实施和分阶段放行见 [Render 后端生产适配计划](../plans/render-docker-production.md)。

- [x] 项目子路径已由 main `a128192` 经双作业安全隔离工作流（`#16`）重新发布，构建注入 Render API 地址，公网首页与星潮全链路实跑通过。[项目站发布记录](https://github.com/eternalk1ngdom/polyethene-polyhouse/actions/runs/47108699448)
- [x] 独立 GitHub Pages 根站固定构建旧 dev `9606cd4`，注入 Render API 地址，公开首页返回 HTTP 200（后续按需同步新版）。[根站发布记录](https://github.com/eternalk1ngdom/eternalk1ngdom.github.io/actions/runs/42626230039)
- [x] Render 已上线新基线（`dev` `5113ad3` / `main` `a128192`），星潮与 AI 全功能开关生效，用户确认 `Live` 且首期云端日报（16 项 / 14 篇 AI 解读）发布成功。[阶段三上线记录](v1.0-dev.34.md#阶段三云端上线推进2026-12-03)
- [ ] Render 部署 Spring Boot，验证监听 `PORT`、冷启动与应用内存；核对计划、用量上限和休眠规则。凭据经服务端环境变量注入。
- [ ] 技术雷达发布后，另行授权启用[外部预热与限时保活](../operations/trend-render-wake.md)，实际核对冷启动、跨15分钟保活及后台受理/结果。本地G3d实现不代表云端已启用或准时验收。
- [ ] 验证 Render 入站代理覆盖可信来源标识，来源限流能抵抗伪造转发头和直连绕过。基于[单实例限额](../plans/render-docker-production.md#单实例-api-限额)实测共享地址、正常突发和超限恢复，校准公网配额。Tomcat 10.1.61 候选镜像已在本地验证，上线时核对 Render 实际运行版本。
- [x] 目标 TiDB Cloud `polyhouse` 库（`v8.5.3-serverless`）已核验全局/会话外键与 CHECK 全开，无错执行整合脚本 `002_schema_upgrade.sql`，实测总表 27 张、新表外键 14 条、`TIDB_CHECK_CONSTRAINTS` 17 条、`tool_trend_job_slot` 种子行 1 行及 `SHOW CREATE TABLE` 均生效。[阶段三建表记录](v1.0-dev.34.md#1-云端-tidb-cloud-实库执行-002_schema_upgradesql-与全项核验)
- [x] 已建的目标 TiDB 库按[已有库升级说明](../operations/database-bootstrap.md#已有库允许创建内部用户)更新开户角色约束，用户核对表结构仅保留新版约束并包含 INSIDER。
- [ ] 使用生产 profile 连接 Upstash Redis 的原生 TLS 端点。验证登录撤销、头像额度键与过期时间；检查每日用量与缓存故障反馈。
- [x] 根站构建注入 `VITE_API_BASE_URL`。Render 放行 GitHub Pages 的登录预检，拒绝非白名单来源，匿名认证接口返回 401。
- [x] 本机前端预览连接 Render 候选后端 `61dc216`。用户确认屋主登录成功，刷新后恢复登录。
- [ ] 核对空闲测试中实例的停机原因及具体启动触发。已核对用户点击登录时间与新实例启动时间吻合，用户约一分钟后登录成功。[启动证据](v1.0-dev.13.md#登录唤醒与首笔请求超时2026-11-09)
- [ ] 用隔离测试账号做线上快验：GitHub Pages 登录、屋主开户（含 INSIDER）、选图压缩、提交、本人/屋主私有预览、批准/驳回、刷新头像、每日额度、退出及容器重启后头像仍可读。
- [ ] 核对访问范围、个人信息处理、备份与隔离恢复。按实际环境确认服务条款、费用边界与合规要求，再开放试用。

平台资料：[Render 持久化说明](https://render.com/docs/disks)、[TiDB Cloud TLS](https://docs.pingcap.com/tidbcloud/secure-connections-to-serverless-clusters/)、[Upstash 客户端](https://upstash.com/docs/redis/howto/connectclient)。
