package com.polyethene.polyhouse.service.trend;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 进程内有界 LRU + TTL 热点缓存：严格限制最大条目数以守住小内存实例红线，
 * 仅做纯内存读写且不引入外部依赖；配合 epoch 版本号实现跨服务无循环依赖的主动失效。
 *
 * @param <K> 缓存键类型
 * @param <V> 缓存值类型
 */
public final class TrendMemoryCache<K, V> {
    private final int maxEntries;
    private final Clock clock;
    private final LinkedHashMap<K, Entry<V>> store;

    /**
     * 创建指定上限与时钟的有界热点缓存。
     *
     * @param maxEntries 最大缓存条目数，必须为正数
     * @param clock      统一时钟源，便于单测确定性验证过期边界
     */
    public TrendMemoryCache(int maxEntries, Clock clock) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.maxEntries = maxEntries;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        // accessOrder=true 维持最近访问顺序，超限时直接淘汰最久未读项。
        this.store = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, Entry<V>> eldest) {
                return size() > TrendMemoryCache.this.maxEntries;
            }
        };
    }

    /**
     * 按键与期望版本号读取未过期缓存；版本不一致或已到期时即时移除并返回 null。
     *
     * @param key           缓存键
     * @param expectedEpoch 当前发布代数，用于跨服务逻辑失效
     * @return 命中的有效值，未命中返回 null
     */
    public synchronized V get(K key, long expectedEpoch) {
        if (key == null) {
            return null;
        }
        Entry<V> entry = store.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.epoch() != expectedEpoch || !clock.instant().isBefore(entry.expiresAt())) {
            store.remove(key);
            return null;
        }
        return entry.value();
    }

    /**
     * 写入带有效期和发布代数的缓存条目；空键、空值或非正 TTL 直接忽略。
     *
     * @param key   缓存键
     * @param value 缓存值
     * @param ttl   有效时长
     * @param epoch 写入时的发布代数
     */
    public synchronized void put(K key, V value, Duration ttl, long epoch) {
        if (key == null || value == null || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        store.put(key, new Entry<>(value, clock.instant().plus(ttl), epoch));
    }

    /** 精确删除单个缓存键，用于单日简报更新后的定向失效。 */
    public synchronized void remove(K key) {
        if (key != null) {
            store.remove(key);
        }
    }

    /** 清空全部缓存条目。 */
    public synchronized void clear() {
        store.clear();
    }

    /** 返回当前缓存内条目数（含尚未惰性清理的过期项），便于单测验证容量上限。 */
    public synchronized int size() {
        return store.size();
    }

    private record Entry<V>(V value, Instant expiresAt, long epoch) { }
}
