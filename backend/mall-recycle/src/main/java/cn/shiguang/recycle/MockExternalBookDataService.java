package cn.shiguang.recycle;

import java.util.Map;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 图书主数据 Mock 实现（默认启用）。
 *
 * 内置若干示例书目，用于本地无遗留系统时回显书名/作者/出版社。
 * 切换真实遗留系统时设置 recycle.external.mock=false。
 */
@Component
@ConditionalOnProperty(name = "recycle.external.mock", havingValue = "true", matchIfMissing = true)
class MockExternalBookDataService implements ExternalBookDataService {

    private static final Map<String, BookData> SAMPLE = Map.of(
        "9787000000001", new BookData("9787000000001", "山谷来信", "示例作者", "示例出版社"),
        "9787000000018", new BookData("9787000000018", "雨后街巷", "示例作者", "示例出版社"),
        "9787000000025", new BookData("9787000000025", "晚风书店", "示例作者", "示例出版社"),
        "9787000000100", new BookData("9787000000100", "海边的旧书店", "林间", "拾光文艺出版社"),
        "9787000000124", new BookData("9787000000124", "灯下漫笔", "小舟", "拾光文艺出版社")
    );

    @Override
    public Optional<BookData> findBook(String isbn) {
        return Optional.ofNullable(SAMPLE.get(isbn));
    }
}
