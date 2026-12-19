package cn.shiguang.ai;

import cn.shiguang.recycle.ExternalBookDataService;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 图书管线步骤 2 · 主数据补全。
 * 本地 book_isbn_master → 阶段六外部适配层 ExternalBookDataService（mock 内置示例书目）。
 * 均未命中：若与既有 ISBN 仅差 1 位 → REVIEW（近似匹配）；否则 REVIEW（主数据缺失，人工补录）。
 * 质检补录模式（QC_BACKFILL）允许主数据缺失，仅回填 ISBN，不阻塞。
 */
@Component
class BookMasterEnrichStep implements PipelineStep {
    private final JdbcTemplate db;
    private final ExternalBookDataService externalBookData;

    BookMasterEnrichStep(JdbcTemplate db, ExternalBookDataService externalBookData) {
        this.db = db;
        this.externalBookData = externalBookData;
    }

    @Override public String taskType() { return PipelineTypes.BOOK; }
    @Override public int order() { return 1; }
    @Override public String name() { return "MASTER_ENRICH"; }

    @Override
    public void execute(PipelineContext ctx) {
        String isbn = ctx.stateText("isbn");
        if (isbn == null) throw new IllegalStateException("缺少 ISBN，无法补全主数据");

        // 人工补录：管理员在 REVIEW 中提交书名等信息，落库为待核验主数据。
        String correctedTitle = ctx.corrected("title");
        if (correctedTitle != null) {
            String title = PipelineSupport.normalizeText(correctedTitle);
            String author = PipelineSupport.normalizeText(ctx.corrected("author"));
            String publisher = PipelineSupport.normalizeText(ctx.corrected("publisher"));
            var existing = db.queryForList("SELECT id FROM book_isbn_master WHERE isbn=?", isbn);
            if (existing.isEmpty()) {
                db.update("""
                    INSERT INTO book_isbn_master(isbn,title,author,publisher,source,data_status)
                    VALUES(?,?,?,?,'AI_MANUAL','PENDING')
                    """, isbn, title, author, publisher);
            } else {
                db.update("""
                    UPDATE book_isbn_master SET title=COALESCE(?,title), author=COALESCE(?,author),
                           publisher=COALESCE(?,publisher), data_status='PENDING' WHERE isbn=?
                    """, title, author, publisher, isbn);
            }
            Map<String, Object> master = new LinkedHashMap<>();
            master.put("isbn", isbn);
            master.put("title", title);
            master.put("author", author);
            master.put("publisher", publisher);
            master.put("source", "MANUAL");
            ctx.putState("master", master);
            ctx.putState("masterMissing", false);
            return;
        }

        var local = db.queryForList("""
            SELECT title,author,publisher,publish_month,list_price,intro FROM book_isbn_master WHERE isbn=?
            """, isbn);
        if (!local.isEmpty()) {
            ctx.putState("master", masterMap(isbn, local.get(0), "LOCAL"));
            ctx.putState("masterMissing", false);
            return;
        }

        Optional<ExternalBookDataService.BookData> ext = externalBookData.findBook(isbn);
        if (ext.isPresent()) {
            var b = ext.get();
            db.update("""
                INSERT INTO book_isbn_master(isbn,title,author,publisher,source,data_status)
                VALUES(?,?,?,?,'AI_PIPELINE','PENDING')
                ON DUPLICATE KEY UPDATE id=id
                """, isbn, b.title(), b.author(), b.publisher());
            Map<String, Object> master = new LinkedHashMap<>();
            master.put("isbn", isbn);
            master.put("title", b.title());
            master.put("author", b.author());
            master.put("publisher", b.publisher());
            master.put("source", "EXTERNAL");
            ctx.putState("master", master);
            ctx.putState("masterCreated", true);
            ctx.putState("masterMissing", false);
            return;
        }

        if (ctx.isQcBackfill()) {
            ctx.putState("masterMissing", true);
            ctx.putState("master", null);
            return;
        }

        // 近似匹配：与本地既有 ISBN 仅差 1 位 → 先让人工确认，避免错误建档。
        List<String> near = new ArrayList<>();
        for (String known : db.queryForList("SELECT isbn FROM book_isbn_master", String.class)) {
            if (IsbnUtils.nearMatch(isbn, known)) near.add(known);
        }
        if (!near.isEmpty()) {
            throw new ReviewException("NEAR_MATCH", "ISBN 与既有书目近似但不完全一致，请人工确认",
                    Map.of("isbn", isbn, "nearCandidates", near));
        }
        throw new ReviewException("MASTER_DATA_MISSING", "本地与外部图书库均未命中该 ISBN，请人工补录书名/作者/出版社",
                Map.of("isbn", isbn, "ocrTexts", String.valueOf(ctx.state.get("ocrTexts"))));
    }

    private Map<String, Object> masterMap(String isbn, Map<String, Object> r, String source) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("isbn", isbn);
        m.put("title", r.get("title"));
        m.put("author", r.get("author"));
        m.put("publisher", r.get("publisher"));
        m.put("publishMonth", r.get("publish_month"));
        m.put("listPrice", r.get("list_price"));
        m.put("intro", r.get("intro"));
        m.put("source", source);
        return m;
    }
}
