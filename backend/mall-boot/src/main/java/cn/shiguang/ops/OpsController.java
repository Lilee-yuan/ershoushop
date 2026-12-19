package cn.shiguang.ops;

import cn.shiguang.common.CacheService;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段十一 · 运维可观测接口（仅 ADMIN/OPERATOR）：
 * 缓存命中率统计（分命名空间/热点详情 QPS）与缓存失效事件队列状态（PENDING/FAILED/DEAD 可核对重试效果）。
 * 指标原始数据同步通过 /actuator/prometheus 暴露（mall_cache_hit_ratio 等）。
 */
@RestController
@RequestMapping("/api/admin/ops")
@NeedLogin({"ADMIN", "OPERATOR"})
class OpsController {
    private final CacheService cache;
    private final JdbcTemplate db;

    OpsController(CacheService cache, JdbcTemplate db) {
        this.cache = cache;
        this.db = db;
    }

    @GetMapping("/cache-stats")
    Result<?> cacheStats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cache", cache.stats());
        Map<String, Object> invalidation = new LinkedHashMap<>();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (var r : db.queryForList("SELECT status, COUNT(*) AS c FROM cache_invalidation_event GROUP BY status")) {
            byStatus.put(String.valueOf(r.get("status")), ((Number) r.get("c")).longValue());
        }
        invalidation.put("counts", byStatus);
        List<Map<String, Object>> recent = new ArrayList<>();
        for (var r : db.queryForList("""
                SELECT id,product_id,status,attempts,last_error,created_at,updated_at,next_retry_at
                FROM cache_invalidation_event ORDER BY id DESC LIMIT 10
                """)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(r.get("id")));
            m.put("productId", r.get("product_id") == null ? null : String.valueOf(r.get("product_id")));
            m.put("status", r.get("status"));
            m.put("attempts", r.get("attempts"));
            m.put("lastError", r.get("last_error"));
            m.put("createdAt", r.get("created_at"));
            m.put("updatedAt", r.get("updated_at"));
            m.put("nextRetryAt", r.get("next_retry_at"));
            recent.add(m);
        }
        invalidation.put("recent", recent);
        out.put("invalidation", invalidation);
        return Result.ok(out);
    }
}
