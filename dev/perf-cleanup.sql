-- 阶段十一 · 清理压测基准数据（与 dev/perf-seed.sql 对应，可重复执行）。
DELETE l FROM ai_call_log l WHERE l.scene = 'BENCH_EVENT';
DELETE FROM price_change_log WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM inventory_reservation WHERE order_item_id IN (
  SELECT oi.id FROM order_item oi JOIN order_master om ON om.id = oi.order_id
  WHERE om.member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%'));
DELETE oi FROM order_item oi JOIN order_master om ON om.id = oi.order_id
  WHERE om.member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
-- 先清理引用订单的支付/退款记录（压测验证支付回调时可能产生），再删订单主表
DELETE pr FROM pay_record pr JOIN order_master om ON pr.order_id = om.id
  WHERE om.member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE rr FROM refund_record rr JOIN order_master om ON rr.order_id = om.id
  WHERE om.member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM order_master WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member_status_log WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM recycle_order WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member_address WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member_balance WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM inventory_event WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM cart_item WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member WHERE openid LIKE 'bench-%';
DELETE FROM book_sku WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM book_product WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM product WHERE product_code LIKE 'BENCH-P11-%';
DELETE FROM book_isbn_master WHERE isbn LIKE '9789902%';
SELECT (SELECT COUNT(*) FROM product WHERE product_code LIKE 'BENCH-P11-%') AS bench_products,
       (SELECT COUNT(*) FROM member WHERE openid LIKE 'bench-%') AS bench_members,
       (SELECT COUNT(*) FROM order_master WHERE order_no LIKE 'BENCHO%') AS bench_orders;
