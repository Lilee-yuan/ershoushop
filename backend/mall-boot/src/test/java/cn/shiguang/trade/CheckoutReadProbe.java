package cn.shiguang.trade;

import cn.shiguang.common.Identity;
import java.util.Arrays;
import org.springframework.jdbc.core.JdbcTemplate;

/** 可选实验，仅测 50 行图书的 JDBC 调用。时间与执行计划依赖机器和表统计，不设置速度断言。 */
final class CheckoutReadProbe {
    private CheckoutReadProbe() {}

    static void run(JdbcTemplate db, CartService carts, Identity user) {
        String plan = db.queryForObject("EXPLAIN ANALYZE " + CartSnapshot.QUERY + CartSnapshot.LIST_ORDER,
                String.class, user.id());
        System.out.println("CART_PLAN\n" + plan);
        Runnable baseline = () -> {
            var rows = db.queryForList("""
                SELECT c.id,c.product_id,c.product_type,c.sku_id,c.quantity,c.selected,p.title,p.main_image
                FROM cart_item c JOIN product p ON p.id=c.product_id
                WHERE c.member_id=? AND p.deleted=FALSE ORDER BY c.id DESC
                """, user.id());
            for (var row : rows) {
                db.queryForList("SELECT sale_price FROM book_sku WHERE sku_id=?", row.get("sku_id"));
                db.queryForList("SELECT stock_qty FROM book_sku WHERE sku_id=?", row.get("sku_id"));
            }
        };
        Runnable current = () -> carts.list(user);
        long[] old = new long[30], joined = new long[30];
        for (int i = 0; i < 5; i++) { baseline.run(); current.run(); }
        for (int i = 0; i < old.length; i++) {
            if (i % 2 == 0) {
                old[i] = time(baseline);
                joined[i] = time(current);
            } else {
                joined[i] = time(current);
                old[i] = time(baseline);
            }
        }
        report("baseline", old);
        report("joined", joined);
    }

    private static long time(Runnable work) {
        long start = System.nanoTime();
        work.run();
        return System.nanoTime() - start;
    }

    private static void report(String label, long[] times) {
        Arrays.sort(times);
        System.out.printf(java.util.Locale.ROOT, "CART_TIME %s n=%d median_ms=%.3f p95_ms=%.3f%n",
                label, times.length, (times[14] + times[15]) / 2e6, times[28] / 1e6);
    }
}
