-- 阶段十一 · 性能压测与 SQL 优化专用基准数据（独立于 Flyway，可重复执行；仅用于开发/压测库）。
-- 生成内容：
--   1) 2000 本 BENCH-P11-B0001..B2000 在售图书（每本 1 个 GOOD SKU、库存 5），用于商品列表 / 搜索 / 详情与 EXPLAIN；
--   2) 1 个 BENCH-P11-ORDER 下单专用图书（库存 2,000,000），配合 100 个压测会员（appid=bench, openid=bench-1..bench-100）用于下单压测；
--   3) 1 个 bench-history 会员 + 20000 笔历史订单（15000 COMPLETED / 5000 CANCELLED），用于订单列表深分页与索引对比；
--   4) 1 本 BENCH 商品 5000 条调价日志 + 2000 条 ai_call_log（scene=BENCH_EVENT），用于价格历史与监控指标/索引验证。
-- 清理：见 dev/perf-cleanup.sql。
SET SESSION cte_max_recursion_depth = 100000;

-- ---------- 清理旧压测数据（按标识删除，可重复执行） ----------
DELETE l FROM ai_call_log l WHERE l.scene = 'BENCH_EVENT';
DELETE FROM price_change_log WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM inventory_reservation WHERE order_item_id IN (
  SELECT oi.id FROM order_item oi JOIN order_master om ON om.id = oi.order_id
  WHERE om.member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%'));
DELETE oi FROM order_item oi JOIN order_master om ON om.id = oi.order_id
  WHERE om.member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM order_master WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM inventory_event WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM cart_item WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member_address WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member_balance WHERE member_id IN (SELECT id FROM member WHERE openid LIKE 'bench-%');
DELETE FROM member WHERE openid LIKE 'bench-%';
DELETE FROM book_sku WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM book_product WHERE product_id IN (SELECT id FROM product WHERE product_code LIKE 'BENCH-P11-%');
DELETE FROM product WHERE product_code LIKE 'BENCH-P11-%';
DELETE FROM book_isbn_master WHERE isbn LIKE '9789902%';

-- ---------- 1) 2000 本压测图书 ----------
INSERT INTO book_isbn_master(isbn,title,author,publisher,publish_month,list_price,category_id,source,data_status)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 2000)
SELECT CONCAT('9789902', LPAD(n, 6, '0')), CONCAT('压测图书 #', n), '压测作者', '压测出版社', '2021-01',
       30 + (n % 70), 1, 'BENCH', 'OK' FROM seq;

INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,market_price,stock_mode,status,source,
                    published_at,inbound_status,inbound_confirmed_at,created_at,description)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 2000)
SELECT CONCAT('BENCH-P11-B', LPAD(n, 4, '0')), 'BOOK',
       CONCAT('压测图书 #', n, CASE WHEN n % 5 = 0 THEN ' 算法导论' WHEN n % 7 = 0 THEN ' 机器学习实战' ELSE ' 文学小说' END),
       1, '/api/file/demo', 20 + (n % 80), 30 + (n % 70), 'QTY', 'ON_SALE', 'MANUAL',
       NOW(3) - INTERVAL n HOUR, 'CONFIRMED', NOW(3),
       NOW(3) - INTERVAL n DAY, CONCAT('阶段十一压测数据，第 ', n, ' 本，用于列表/搜索/详情与 EXPLAIN 分析。')
FROM seq;

INSERT INTO book_product(product_id,product_type,isbn)
SELECT p.id, 'BOOK', CONCAT('9789902', LPAD(SUBSTRING_INDEX(p.product_code, 'B', -1), 6, '0'))
FROM product p WHERE p.product_code LIKE 'BENCH-P11-B%';

INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty)
SELECT p.id, CONCAT('9789902', LPAD(SUBSTRING_INDEX(p.product_code, 'B', -1), 6, '0')), 'GOOD', p.sale_price, 5, 0
FROM product p WHERE p.product_code LIKE 'BENCH-P11-B%';

-- ---------- 2) 下单压测专用图书（大库存，避免压测期间售罄） ----------
INSERT INTO book_isbn_master(isbn,title,author,publisher,publish_month,list_price,category_id,source,data_status)
VALUES('9789902999999','压测下单专用图书','压测作者','压测出版社','2022-01',15.00,1,'BENCH','OK');
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,market_price,stock_mode,status,source,
                    published_at,inbound_status,inbound_confirmed_at,created_at,description)
VALUES('BENCH-P11-ORDER','BOOK','压测下单专用图书',1,'/api/file/demo',10.00,15.00,'QTY','ON_SALE','MANUAL',
       NOW(3), 'CONFIRMED', NOW(3), NOW(3), '阶段十一下单压测专用，库存充足。');
SET @order_pid = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@order_pid, 'BOOK', '9789902999999');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@order_pid, '9789902999999', 'GOOD', 10.00, 2000000, 0);
SET @order_sku = LAST_INSERT_ID();

-- ---------- 3) 100 个压测会员 + 收货地址 ----------
INSERT INTO member(appid,openid,nickname,status,auth_version)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 100)
SELECT 'bench', CONCAT('bench-', n), CONCAT('压测会员', n), 'ACTIVE', 0 FROM seq;

INSERT INTO member_address(member_id,recipient,phone,region,detail,is_default)
SELECT id, CONCAT('压测收货人', id), '13800000000', '上海市 压测区', '压测路 1 号', 0
FROM member WHERE openid LIKE 'bench-%' AND openid <> 'bench-history';

-- ---------- 4) 历史会员 + 20000 笔历史订单（深分页/索引对比） ----------
INSERT INTO member(appid,openid,nickname,status,auth_version) VALUES('bench','bench-history','压测历史订单会员','ACTIVE',0);
SET @hist_member = LAST_INSERT_ID();
INSERT INTO member_address(member_id,recipient,phone,region,detail,is_default)
VALUES(@hist_member, '压测历史会员', '13800000000', '上海市 压测区', '压测路 2 号', 0);

INSERT INTO order_master(order_no,member_id,request_key,request_hash,goods_amount,freight,total_amount,status,
                         address_snapshot,expires_at,created_at,updated_at)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 20000)
SELECT CONCAT('BENCHO', LPAD(n, 6, '0')), @hist_member, CONCAT('bench-hist-', n), REPEAT('c', 64),
       50.00, 0.00, 50.00, IF(n % 4 = 0, 'CANCELLED', 'COMPLETED'),
       '{"recipient":"压测历史会员","phone":"13800000000","region":"上海市 压测区","detail":"压测路 2 号"}',
       NOW(3), NOW(3) - INTERVAL n MINUTE, NOW(3) - INTERVAL n MINUTE
FROM seq;

-- ---------- 5) 调价日志 5000 条（商品+时间索引）与 AI 调用日志 2000 条（监控与索引） ----------
SET @pcl_pid = (SELECT id FROM product WHERE product_code = 'BENCH-P11-B0001');
SET @pcl_sku = (SELECT sku_id FROM book_sku WHERE product_id = @pcl_pid LIMIT 1);
INSERT INTO price_change_log(product_id,sku_id,old_price,new_price,reason,trigger_type,pricing_object,item_code,adjust_task_id,business_date,created_at)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 5000)
SELECT @pcl_pid, @pcl_sku, 50 + (n % 30), 50 + ((n + 1) % 30), CONCAT('压测调价记录 #', n), 'RULE', 'BOOK_SKU', NULL, NULL,
       DATE(NOW(3) - INTERVAL n * 30 MINUTE), NOW(3) - INTERVAL n * 30 MINUTE
FROM seq;

INSERT INTO ai_call_log(created_at,scene,provider,model,prompt_tokens,completion_tokens,cost,currency,duration_ms,success,mock,prompt_version)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 2000)
SELECT NOW(3) - INTERVAL n * 5 MINUTE, 'BENCH_EVENT', 'mock', 'mock-llm', 100, 50, 0.00120000, 'CNY', 120, 1, 1, 'BENCH@v1'
FROM seq;

-- 输出关键 ID 供压测脚本核对
SELECT @order_pid AS order_product_id, @order_sku AS order_sku_id, @hist_member AS history_member_id,
       (SELECT COUNT(*) FROM product WHERE product_code LIKE 'BENCH-P11-B%') AS bench_books,
       (SELECT COUNT(*) FROM order_master WHERE member_id = @hist_member) AS history_orders;
