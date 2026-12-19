package cn.shiguang.common;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 统一 Redis 缓存服务（阶段十一）：
 *  - 统一 key 前缀 mall:cache:，值为 JSON；命名空间取 key 第一个冒号前的段（categories/detail/home/hot/list/search）。
 *  - 过期时间加 0~jitterRatio 随机抖动（默认 10%），避免同一批缓存同时过期造成雪崩；
 *  - 空值缓存 60s（写入哨兵 __NULL__），防止不存在商品反复穿透到数据库；
 *  - 详情命名空间热点探测：滑动窗口统计每个 key 的 QPS，达到阈值后 TTL 自动延长到 hot-ttl（默认 30 分钟）；
 *  - 命中/未命中按命名空间计数，并注册 Micrometer 指标 mall_cache_hit_ratio / mall_cache_requests_total；
 *  - 缓存仅供展示，下单/支付/扣减库存均以数据库为准（见 OrderService/PayService）。
 */
@Service
public class CacheService {
    public static final String PREFIX = "mall:cache:";
    private static final String NULL_SENTINEL = "__NULL__";
    private static final Duration NULL_TTL = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(CacheService.class);

    private final StringRedisTemplate redis;
    private final ObjectProvider<MeterRegistry> meters;
    private final boolean enabled;
    private final double jitterRatio;
    private final double hotQpsThreshold;
    private final long hotTtlSeconds;
    private final int hotWindowSeconds;

    private final ConcurrentHashMap<String, LongAdder> hits = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> misses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counter> requestCounters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, HotWindow> hotWindows = new ConcurrentHashMap<>();
    private final java.util.Set<String> gauges = ConcurrentHashMap.newKeySet();

    public CacheService(StringRedisTemplate redis, ObjectProvider<MeterRegistry> meters,
                        @Value("${cache.enabled:true}") boolean enabled,
                        @Value("${cache.jitter-ratio:0.1}") double jitterRatio,
                        @Value("${cache.hot.qps-threshold:10}") double hotQpsThreshold,
                        @Value("${cache.hot.ttl-seconds:1800}") long hotTtlSeconds,
                        @Value("${cache.hot.window-seconds:10}") int hotWindowSeconds) {
        this.redis = redis;
        this.meters = meters;
        this.enabled = enabled;
        this.jitterRatio = Math.max(0, jitterRatio);
        this.hotQpsThreshold = Math.max(0.1, hotQpsThreshold);
        this.hotTtlSeconds = hotTtlSeconds;
        this.hotWindowSeconds = Math.max(2, hotWindowSeconds);
    }

    /** 命中返回缓存值；未命中执行 loader 并写回。loader 返回 null 时写空值哨兵 60s，并返回 null。 */
    public <T> T orLoad(String key, Class<T> type, Duration ttl, Supplier<T> loader) {
        String ns = namespace(key);
        if ("detail".equals(ns)) touchHot(key);
        if (!enabled) {
            record(ns, false);
            return loader.get();
        }
        String raw = null;
        try {
            raw = redis.opsForValue().get(PREFIX + key);
        } catch (Exception e) {
            log.warn("读取缓存失败，回源数据库：key={} err={}", key, e.getMessage());
        }
        if (raw != null) {
            record(ns, true);
            if (NULL_SENTINEL.equals(raw)) return null;
            try {
                return Json.mapper.readValue(raw, type);
            } catch (Exception e) {
                log.warn("缓存反序列化失败，回源数据库：key={} err={}", key, e.getMessage());
            }
        } else {
            record(ns, false);
        }
        T value = loader.get();
        put(key, value, ttl);
        return value;
    }

    /** 写入缓存：空值写 60s 哨兵；详情热点 key 延长 TTL；所有非空 TTL 附加随机抖动。 */
    public void put(String key, Object value, Duration ttl) {
        if (!enabled) return;
        try {
            if (value == null) {
                redis.opsForValue().set(PREFIX + key, NULL_SENTINEL, NULL_TTL);
                return;
            }
            String ns = namespace(key);
            Duration effective = ttl;
            if ("detail".equals(ns) && isHot(key)) {
                Duration hot = Duration.ofSeconds(hotTtlSeconds);
                if (hot.compareTo(effective) > 0) effective = hot;
            }
            long base = effective.toMillis();
            long jitter = (long) (base * jitterRatio * ThreadLocalRandom.current().nextDouble());
            redis.opsForValue().set(PREFIX + key, Json.mapper.writeValueAsString(value), Duration.ofMillis(base + jitter));
        } catch (Exception e) {
            log.warn("写入缓存失败（不影响主流程）：key={} err={}", key, e.getMessage());
        }
    }

    /** 删除单个缓存 key（异常向上抛出，供失效事件重试判定失败）。 */
    public void evict(String key) {
        redis.delete(PREFIX + key);
    }

    /**
     * 单次 pipeline 批量失效：删除若干 key 并递增指定命名空间版本号（1 次网络往返完成，供变更后的缓存失效使用）。
     * 任一步失败都会抛出异常，由调用方记录并等待重试。
     */
    public void evictAndBump(java.util.Collection<String> keys, String versionNamespace) {
        redis.executePipelined((org.springframework.data.redis.connection.RedisConnection conn) -> {
            for (String key : keys) conn.del((PREFIX + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            conn.incr((PREFIX + "ver:" + versionNamespace).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return null;
        });
    }

    /** 命名空间版本号：列表/搜索缓存 key 内嵌版本，版本递增即整体失效（无需 SCAN 删除）。 */
    public String version(String ns) {
        try {
            String v = redis.opsForValue().get(PREFIX + "ver:" + ns);
            return v == null ? "0" : v;
        } catch (Exception e) {
            log.warn("读取缓存命名空间版本失败：ns={} err={}", ns, e.getMessage());
            return "0";
        }
    }

    public long bumpVersion(String ns) {
        Long v = redis.opsForValue().increment(PREFIX + "ver:" + ns);
        return v == null ? 0 : v;
    }

    /** 详情热点探测：记录一次访问并返回该 key 当前 QPS（滑动窗口）。 */
    public double touchHot(String key) {
        HotWindow window = hotWindows.computeIfAbsent(key, k -> new HotWindow(hotWindowSeconds));
        return window.touch();
    }

    public boolean isHot(String key) {
        HotWindow w = hotWindows.get(key);
        return w != null && w.qps() >= hotQpsThreshold;
    }

    public Duration jittered(Duration ttl) {
        long base = ttl.toMillis();
        long jitter = (long) (base * jitterRatio * ThreadLocalRandom.current().nextDouble());
        return Duration.ofMillis(base + jitter);
    }

    public double hotQpsThreshold() {
        return hotQpsThreshold;
    }

    public long hotTtlSeconds() {
        return hotTtlSeconds;
    }

    public boolean enabled() {
        return enabled;
    }

    /** 缓存统计（运营端接口 + 压测/验收查看命中率与热点）。 */
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled);
        long totalHits = 0;
        long totalMisses = 0;
        Map<String, Object> nsMap = new LinkedHashMap<>();
        List<String> namespaces = new ArrayList<>();
        namespaces.addAll(hits.keySet());
        for (String ns : misses.keySet()) if (!namespaces.contains(ns)) namespaces.add(ns);
        namespaces.sort(Comparator.naturalOrder());
        for (String ns : namespaces) {
            long h = hits.getOrDefault(ns, new LongAdder()).sum();
            long m = misses.getOrDefault(ns, new LongAdder()).sum();
            totalHits += h;
            totalMisses += m;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("hits", h);
            row.put("misses", m);
            row.put("requests", h + m);
            row.put("hitRate", rate(h, h + m));
            nsMap.put(ns, row);
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("hits", totalHits);
        totals.put("misses", totalMisses);
        totals.put("requests", totalHits + totalMisses);
        totals.put("hitRate", rate(totalHits, totalHits + totalMisses));
        out.put("totals", totals);
        out.put("namespaces", nsMap);

        List<Map<String, Object>> hotList = new ArrayList<>();
        hotWindows.forEach((key, w) -> {
            Map<String, Object> h = new LinkedHashMap<>();
            double qps = w.qps();
            h.put("key", key);
            h.put("qps", Math.round(qps * 100.0) / 100.0);
            h.put("hot", qps >= hotQpsThreshold);
            hotList.add(h);
        });
        hotList.sort((a, b) -> Double.compare((double) b.get("qps"), (double) a.get("qps")));
        if (hotList.size() > 20) hotList.subList(20, hotList.size()).clear();

        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("prefix", PREFIX);
        cfg.put("jitterRatio", jitterRatio);
        cfg.put("nullTtlSeconds", NULL_TTL.toSeconds());
        cfg.put("hotQpsThreshold", hotQpsThreshold);
        cfg.put("hotWindowSeconds", hotWindowSeconds);
        cfg.put("hotTtlSeconds", hotTtlSeconds);
        cfg.put("catalogVersion", version("catalog"));
        out.put("config", cfg);
        out.put("hot", hotList);
        return out;
    }

    private void record(String ns, boolean hit) {
        (hit ? hits : misses).computeIfAbsent(ns, k -> new LongAdder()).increment();
        MeterRegistry reg = meters.getIfAvailable();
        if (reg == null) return;
        if (gauges.add(ns)) {
            Gauge.builder("mall_cache_hit_ratio", this, c -> c.hitRatio(ns))
                    .description("缓存命中率（按命名空间）").tag("namespace", ns).register(reg);
        }
        String ck = ns + ":" + (hit ? "hit" : "miss");
        Counter counter = requestCounters.get(ck);
        if (counter == null) {
            Counter created = Counter.builder("mall_cache_requests")
                    .description("缓存请求次数").tag("namespace", ns).tag("result", hit ? "hit" : "miss")
                    .register(reg);
            counter = requestCounters.putIfAbsent(ck, created);
            if (counter == null) counter = created;
        }
        counter.increment();
    }

    private double hitRatio(String ns) {
        long h = hits.getOrDefault(ns, new LongAdder()).sum();
        long m = misses.getOrDefault(ns, new LongAdder()).sum();
        return rate(h, h + m);
    }

    private static double rate(long hit, long total) {
        if (total == 0) return 0.0;
        return Math.round((double) hit / total * 10000.0) / 10000.0;
    }

    private static String namespace(String key) {
        int i = key.indexOf(':');
        return i > 0 ? key.substring(0, i) : key;
    }

    /**
     * 滑动窗口 QPS 计数器：按秒分桶，窗口长度可配（默认 10 秒）。
     * 桶计数使用 AtomicLongArray，热点商品高并发读时仅在跨秒时短暂加锁清理旧桶，避免每请求互斥。
     */
    private static final class HotWindow {
        private final java.util.concurrent.atomic.AtomicLongArray buckets;
        private final java.util.concurrent.atomic.AtomicLong lastSecond = new java.util.concurrent.atomic.AtomicLong(-1);

        HotWindow(int windowSeconds) {
            this.buckets = new java.util.concurrent.atomic.AtomicLongArray(windowSeconds);
        }

        double touch() {
            long now = System.currentTimeMillis() / 1000;
            long last = lastSecond.get();
            if (now != last) advance(now, last);
            buckets.incrementAndGet((int) Math.floorMod(now, buckets.length()));
            return qps();
        }

        private synchronized void advance(long now, long seen) {
            long last = lastSecond.get();
            if (now == last) return;
            if (last < 0) {
                lastSecond.set(now);
                return;
            }
            if (now < last) return;
            long delta = now - last;
            if (delta >= buckets.length()) {
                for (int i = 0; i < buckets.length(); i++) buckets.set(i, 0L);
            } else {
                for (long k = 1; k <= delta; k++) buckets.set((int) Math.floorMod(last + k, buckets.length()), 0L);
            }
            lastSecond.set(now);
        }

        double qps() {
            long now = System.currentTimeMillis() / 1000;
            long last = lastSecond.get();
            if (last < 0 || now - last >= buckets.length()) return 0.0;
            long sum = 0;
            for (int i = 0; i < buckets.length(); i++) sum += buckets.get(i);
            return (double) sum / buckets.length();
        }
    }
}
