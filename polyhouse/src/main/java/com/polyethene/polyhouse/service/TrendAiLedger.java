package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendAiProperties;
import com.polyethene.polyhouse.mapper.TrendAiMapper;
import com.polyethene.polyhouse.model.entity.*;
import com.polyethene.polyhouse.service.trend.TrendAiPricing;
import com.polyethene.polyhouse.service.trend.TrendInsightCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.Objects;

/** 持久账本先预留后调用，结算与缓存发布同事务；不负责网络或身份推断。 */
@Service
public class TrendAiLedger {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendAiLedger.class);
    private final TrendAiMapper mapper;
    private final TrendAiProperties settings;
    private final Clock clock;
    private final TransactionTemplate transaction;

    /** 复用现有服务端 UTC 时钟；不会访问成长业务或另建全局时钟。 */
    public TrendAiLedger(TrendAiMapper mapper, TrendAiProperties settings, Clock clock, PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.settings = settings;
        this.clock = clock;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(5);
    }

    /** 读取成功缓存不修改分析时间，陈旧与失败的回退由解读服务判断。 */
    public TrendAiRepository repository(long id) { return mapper.repository(id); }

    /** 批量读取多个稳定仓库编号的站内成功缓存，供官方周/月榜免 N+1 零费用复用。 */
    public java.util.Map<Long, TrendAiRepository> repositories(java.util.Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.List<Long> unique = ids.stream().filter(id -> id != null && id > 0).distinct().toList();
        if (unique.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.List<TrendAiRepository> rows = mapper.repositoriesByIds(unique);
        if (rows == null || rows.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, TrendAiRepository> result = new java.util.LinkedHashMap<>(rows.size());
        for (TrendAiRepository row : rows) {
            if (row != null && row.repositoryId() > 0) {
                result.put(row.repositoryId(), row);
            }
        }
        return result;
    }

    /**
     * 获准仅表示本次新调用；重放、已有执行、缓存被并发更新或预算不足都不能发起请求。
     * @param id 本次执行和仓库决定的 UUID
     * @param repo GitHub 稳定编号
     * @param sha 资料指纹
     * @param inputBound 完整请求字节数加固定开销的输入上界
     * @param outputBound 本次最大输出 token
     * @param expectedPayload 调用方已检查的缓存，变化时需重新读取而非重复付费
     * @return 决策以及在锁内看到的最新成功缓存
     */
    public Decision reserve(String id, long repo, String sha, int inputBound, int outputBound, String expectedPayload) {
        if (!settings.ready() || repo <= 0 || id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") || sha == null
                || !sha.matches("(?:[a-f0-9]{40}|[a-f0-9]{64})") || inputBound <= 0 || inputBound > 40_000
                || outputBound <= 0 || outputBound > settings.maxOutputTokens()) throw new BusinessException(ErrorCode.INVALID_PARAMETER);
        long amount = cost(inputBound, outputBound, settings.inputYuanPerMillion(), settings.outputYuanPerMillion());
        var now = clock.instant();
        String month = YearMonth.from(now.atZone(ZoneId.of("Asia/Shanghai"))).toString();
        return transaction.execute(status -> {
            mapper.ensureRepository(repo);
            var cache = mapper.lockRepository(repo);
            if (mapper.request(id) != null) return new Decision("REPLAY", null, cache.payload());
            if (cache.activeRequest() != null) return new Decision("PENDING", null, cache.payload());
            if (!Objects.equals(expectedPayload, cache.payload())) return new Decision("RECHECK", null, cache.payload());
            mapper.ensureMonth(month);
            mapper.lockMonth(month);
            if (amount > settings.monthlyBudgetMicros() || mapper.hold(month, amount, settings.monthlyBudgetMicros()) != 1) {
                return new Decision("BUDGET_LIMIT", null, cache.payload());
            }
            var request = new TrendAiRequest(id, month, repo, sha, settings.model(), TrendInsightCodec.RULE, "RESERVED", amount, null,
                    inputBound, outputBound, settings.inputYuanPerMillion(), settings.outputYuanPerMillion());
            if (mapper.insert(request, LocalDateTime.ofInstant(now, ZoneOffset.UTC)) != 1 || mapper.claim(repo, id) != 1) throw conflict();
            return new Decision("GRANTED", request, cache.payload());
        });
    }

    /** 已知用量即使输出非法也需要结算；缓存仅在结构验证成功时更新。 */
    public void settle(String id, int input, int output, String payload) {
        complete(id, input, output, 0, input, payload, false);
    }

    /** 已知用量与缓存命中拆分时同时记录参考平台实扣估算；安全闸门仍严格按保守高峰口径结算。 */
    public void settle(String id, int input, int output, int cacheHit, int cacheMiss, String payload) {
        complete(id, input, output, cacheHit, cacheMiss, payload, false);
    }

    /** 只有能够证明尚未发送的失败可退回预留，不允许用网络超时调用此方法。 */
    public void cancelBeforeSend(String id) { complete(id, 0, 0, 0, 0, null, true); }

    /** 无响应保持未知；晚到的用量违约即使请求已人工关闭也须暂停原月，不能被终结状态掩盖。 */
    public void unknown(String id, boolean usageExceeded) {
        transaction.executeWithoutResult(status -> {
            var request = mapper.request(id);
            if (request == null) throw conflict();
            mapper.lockRepository(request.repositoryId());
            mapper.lockMonth(request.monthKey());
            var current = mapper.lockRequest(id);
            if ("RESERVED".equals(current.state())) {
                mapper.unknown(id, usageExceeded ? "USAGE_OUT_OF_BOUNDS" : "RESULT_UNKNOWN");
            }
            if (usageExceeded && !"CANCELLED".equals(current.state())) mapper.suspend(current.monthKey());
        });
    }

    /**
     * 只在屋主事务持有空闲任务槽时调用，沿用仓库→月份→请求锁序；本方法不发起外部调用。
     * 预留上限全部计入预算，原月份和暂停状态不变，不把未知结果当成零费用。
     * @param id 待核对的原AI请求UUID
     * @param expected 调用方明确确认的原预留额
     * @param now 持有任务槽时取得的数据库UTC时间
     * @return 可追加审计的结算事实，不携带模型内容
     */
    public ConservativeCharge closeConservatively(String id, long expected, LocalDateTime now) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || expected < 1 || expected > 10_000_000 || now == null) throw new BusinessException(ErrorCode.INVALID_PARAMETER);
        return transaction.execute(status -> {
            var request = mapper.request(id);
            if (request == null) throw new BusinessException(ErrorCode.NOT_FOUND);
            var cache = mapper.lockRepository(request.repositoryId());
            mapper.lockMonth(request.monthKey());
            var current = mapper.lockRequest(id);
            if (current == null || !("RESERVED".equals(current.state()) || "UNKNOWN".equals(current.state()))
                    || cache == null || !id.equals(cache.activeRequest()) || current.reservedMicros() != expected) throw conflict();
            var created = mapper.createdAt(id);
            if (created == null || now.isBefore(created.plusMinutes(5))) {
                throw new BusinessException(ErrorCode.CONFLICT, "请等待原请求预留至少五分钟后再处理");
            }
            if (mapper.settle(current.monthKey(), expected, expected) != 1 || mapper.closeReserved(id, expected) != 1
                    || mapper.release(current.repositoryId(), id, null) != 1) throw conflict();
            return new ConservativeCharge(id, current.monthKey(), current.repositoryId(), expected);
        });
    }

    private void complete(String id, int input, int output, int cacheHit, int cacheMiss, String payload, boolean cancelled) {
        transaction.executeWithoutResult(status -> {
            var request = mapper.request(id);
            if (request == null) throw conflict();
            var cache = mapper.lockRepository(request.repositoryId());
            mapper.lockMonth(request.monthKey());
            var current = mapper.lockRequest(id);
            if ("SETTLED".equals(current.state()) || "CANCELLED".equals(current.state())) return;
            if (cancelled && !"RESERVED".equals(current.state())) throw conflict();
            if (!id.equals(cache.activeRequest()) || input < 0 || input > current.inputBound()
                    || output < 0 || output > current.outputBound()
                    || cacheHit < 0 || cacheMiss < 0 || (long) cacheHit + cacheMiss != input) throw conflict();
            long charged = cost(input, output, current.inputRate(), current.outputRate());
            if (charged > current.reservedMicros() || payload != null && payload.length() > 16_384) throw conflict();
            if (mapper.settle(current.monthKey(), current.reservedMicros(), charged) != 1
                    || mapper.finish(id, cancelled ? "CANCELLED" : "SETTLED", charged, input, output,
                    cancelled ? "NOT_SENT" : payload == null ? "INVALID_OUTPUT" : "VALID_OUTPUT") != 1
                    || mapper.release(current.repositoryId(), id, payload) != 1) throw conflict();
            if (!cancelled) {
                long estimated = TrendAiPricing.estimateActualMicros(cacheHit, cacheMiss, output,
                        current.inputRate(), current.outputRate(), clock.instant(), charged);
                try {
                    mapper.recordCacheUsage(id, cacheHit, cacheMiss, estimated);
                } catch (BadSqlGrammarException unmigrated) {
                    LOGGER.debug("017 缓存命中列尚未迁移，跳过参考实扣写入：request={}", id);
                }
            }
        });
    }

    /** 每百万 token 的元价乘 token 数恰为微元，统一向上取整并防止溢出。 */
    public static long cost(int input, int output, BigDecimal inputRate, BigDecimal outputRate) {
        if (input < 0 || output < 0 || inputRate.signum() < 0 || outputRate.signum() < 0) throw conflict();
        return inputRate.multiply(BigDecimal.valueOf(input)).add(outputRate.multiply(BigDecimal.valueOf(output)))
                .setScale(0, RoundingMode.CEILING).longValueExact();
    }

    /**
     * 决策不携带密钥或正文，仅内部服务能据 GRANTED 发起新调用。
     * @param status 固定决策代号
     * @param request 仅新获准请求携带预留事实
     * @param payload 锁内看到的成功缓存
     */
    public record Decision(String status, TrendAiRequest request, String payload) { }

    /**
     * 供同事务审计使用，表示内部预算处理，不冒充平台实际账单。
     * @param requestId 原请求编号
     * @param monthKey 原预留月
     * @param repositoryId 已释放等待状态的仓库编号
     * @param accountedMicros 全部原预留额，不是退款或平台扣费
     */
    public record ConservativeCharge(String requestId, String monthKey, long repositoryId, long accountedMicros) { }

    private static BusinessException conflict() { return new BusinessException(ErrorCode.CONFLICT, "AI 账本状态已变化"); }
}
