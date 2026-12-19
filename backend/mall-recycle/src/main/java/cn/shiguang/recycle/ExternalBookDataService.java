package cn.shiguang.recycle;

import java.util.Optional;

/**
 * 外部图书数据库适配层（遗留系统）。
 *
 * 查询 ISBN 主数据（书名/作者/出版社）。切换 mock/legacy 只改配置，见实现类。
 */
public interface ExternalBookDataService {

    /** 图书主数据（遗留系统返回的字段子集）。 */
    public record BookData(String isbn, String title, String author, String publisher) {}

    /**
     * 按 ISBN 查询图书主数据。未命中返回 empty（调用方标记"未知 ISBN"留待质检补录）。
     */
    Optional<BookData> findBook(String isbn);
}
