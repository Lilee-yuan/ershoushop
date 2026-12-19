package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.core.type.TypeReference;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** AI 供应商配置：ai_provider_config 表驱动，多供应商并存、启用切换；密钥只存环境变量引用名。 */
@Service
class AiProviderConfigService {
    record Provider(String provider, String baseUrl, String model, String keyRef,
                    BigDecimal inputRate, BigDecimal outputRate, String currency, List<String> capabilities) {}

    private static final long TTL_MS = 60_000;
    private final JdbcTemplate db;
    private final Environment env;
    private final String preferProvider;
    private final String preferModel;
    private volatile List<Provider> cache = List.of();
    private volatile long loadedAt = 0;

    AiProviderConfigService(JdbcTemplate db, Environment env,
            @Value("${ai.provider:}") String preferProvider, @Value("${ai.model:}") String preferModel) {
        this.db = db;
        this.env = env;
        this.preferProvider = preferProvider;
        this.preferModel = preferModel;
    }

    /** 选择当前生效的供应商：优先 ai.provider/ai.model 配置，否则取第一个启用配置。 */
    Provider pick() {
        List<Provider> all = enabled();
        if (!preferProvider.isBlank() || !preferModel.isBlank()) {
            return all.stream()
                .filter(p -> (preferProvider.isBlank() || p.provider().equals(preferProvider))
                        && (preferModel.isBlank() || p.model().equals(preferModel)))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_FAILED, "指定的 AI 供应商配置不存在或未启用"));
        }
        if (all.isEmpty()) throw new BusinessException(ErrorCode.AI_FAILED, "未配置可用的 AI 供应商");
        return all.get(0);
    }

    /** 密钥引用解析：key_ref 只存放环境变量名，真实密钥绝不入库、不写死在代码。 */
    String resolveKey(String keyRef) {
        String key = env.getProperty(keyRef);
        if (key == null || key.isBlank()) {
            throw new BusinessException(ErrorCode.AI_FAILED, "AI 密钥未配置：" + keyRef);
        }
        return key;
    }

    private List<Provider> enabled() {
        long now = System.currentTimeMillis();
        if (now - loadedAt > TTL_MS) {
            synchronized (this) {
                if (now - loadedAt > TTL_MS) {
                    List<Provider> list = new ArrayList<>();
                    for (var r : db.queryForList("""
                            SELECT provider,base_url,model,key_ref,input_rate,output_rate,currency,capabilities
                            FROM ai_provider_config WHERE enabled=TRUE
                            """)) {
                        list.add(new Provider(
                            String.valueOf(r.get("provider")),
                            String.valueOf(r.get("base_url")).replaceAll("/+$", ""),
                            String.valueOf(r.get("model")),
                            String.valueOf(r.get("key_ref")),
                            new BigDecimal(String.valueOf(r.get("input_rate"))),
                            new BigDecimal(String.valueOf(r.get("output_rate"))),
                            String.valueOf(r.get("currency")),
                            capabilities(r.get("capabilities"))));
                    }
                    cache = list;
                    loadedAt = now;
                }
            }
        }
        return cache;
    }

    private List<String> capabilities(Object raw) {
        if (raw == null) return List.of();
        try {
            List<String> caps = Json.mapper.readValue(String.valueOf(raw), new TypeReference<List<String>>() {});
            return caps == null ? List.of() : caps;
        } catch (Exception e) {
            return List.of();
        }
    }
}
