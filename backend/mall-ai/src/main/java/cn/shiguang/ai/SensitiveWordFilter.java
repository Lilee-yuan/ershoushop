package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.*;
import org.springframework.stereotype.Component;

/** 敏感词过滤：调用前后双向校验。词表放 resources 文件，默认空表，按行配置，# 开头为注释。 */
@Component
class SensitiveWordFilter {
    private static final Logger log = LoggerFactory.getLogger(SensitiveWordFilter.class);
    private volatile List<String> words = List.of();

    SensitiveWordFilter(@Value("${ai.sensitive-words:classpath:sensitive-words.txt}") String location) {
        try {
            Resource r = location.startsWith("classpath:")
                    ? new ClassPathResource(location.substring("classpath:".length()))
                    : new FileSystemResource(location);
            try (BufferedReader br = new BufferedReader(new InputStreamReader(r.getInputStream(), StandardCharsets.UTF_8))) {
                words = br.lines().map(String::trim)
                        .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                        .toList();
            }
        } catch (IOException e) {
            log.warn("敏感词表加载失败，按空表处理：{}", e.getMessage());
            words = List.of();
        }
    }

    void check(String text) {
        if (text == null || text.isBlank() || words.isEmpty()) return;
        for (String w : words) {
            if (text.contains(w)) throw new BusinessException(ErrorCode.INVALID, "内容包含敏感词，已拦截");
        }
    }
}
