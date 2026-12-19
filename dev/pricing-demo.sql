-- 阶段十 · 智能定价演示数据（独立于 Flyway V11 结构迁移，可重复执行）。
-- 构造场景：
--   1) DEMO-P10-SLOW  滞销图书：成本 80 + 履约 5，库龄 150 天（超 90 天后满 2 档 × 5% = 10% 折价），无历史成交 → cold_start 纯规则降价；
--   2) DEMO-P10-HOT   热销图书：近 30 天净成交 11 笔（≥2×5 阈值），热销上浮 10%，样本 11 < 12 仍 cold_start，最终涨幅 ≤10%；
--   3) DEMO-P10-L2    统计样本书：近 90 天 17 笔净成交（前 60 天 14 笔训练 + 后 30 天 3 笔验证），L2 分位数加权生效；
--   4) DEMO-P10-DEV   偏差挂起书：现价 100，成本 107 + 履约 5 → 基准 140（+40% > 30% 直接挂起转人工，即使模型判断正常）；
--   5) DEMO-P10-LOWM  低毛利书：ACCEPTABLE 品相折后毛利率低于 8% → 转人工（用于验证异常单「忽略」）；
--   6) DEMO-P10-AI    AI 异常书：成本 82 + 履约 5 → 108.75（+8.75%），用于验证 L3 异常标记与异常单「采纳」；
--   7) DEMO-P10-CLOTH 服装一物一品：入库一次性出价（REPRICE，参考同品类历史区间 + 品相系数，可验证异常单「改价」）；
--   8) DEMO-P10-OVER  库存积压书：库存 6 册、近 30 天 0 成交，快照后回收联动系数下调为 0.85；每日定价先触及 15% 降幅下限 76.50；
--   9) 回收联动热销：DEMO-P10-HOT 库存 3（< 积压阈值 4）且近 30 天销量 11 ≥ 3 → 回收系数上浮 1.05。
--   8) 人工改价不覆盖验证：使用 SLOW 的 SKU（先改价再尝试执行旧调价单，应冲突作废）。
-- 说明：演示成交订单号统一以 DEMO10- 开头，属于正常样本（测试数据剔除规则为 TEST% 前缀）；均为已完成订单（COMPLETED）。
SET @today = CURDATE();

-- ---------- 清理旧演示数据 ----------
DROP TEMPORARY TABLE IF EXISTS tmp_demo_pids;
CREATE TEMPORARY TABLE tmp_demo_pids (id BIGINT PRIMARY KEY);
INSERT INTO tmp_demo_pids(id) SELECT id FROM product WHERE product_code LIKE 'DEMO-P10-%';

DELETE FROM price_adjust_task WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE ci FROM price_cost_issue ci JOIN price_cost_batch b ON b.id = ci.batch_id WHERE b.product_id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM price_cost_batch WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM price_change_log WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM price_factor_snapshot WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE oi FROM order_item oi JOIN order_master om ON om.id = oi.order_id WHERE om.order_no LIKE 'DEMO10-%';
DELETE FROM order_master WHERE order_no LIKE 'DEMO10-%';
DELETE FROM clothing_item WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM book_sku WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM book_product WHERE product_id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM product WHERE id IN (SELECT id FROM tmp_demo_pids);
DELETE FROM book_isbn_master WHERE isbn IN ('9789900000101','9789900000102','9789900000103','9789900000104','9789900000105','9789900000106','9789900000107');

-- ---------- 图书主数据 ----------
INSERT INTO book_isbn_master(isbn,title,author,publisher,publish_month,list_price,category_id,source,data_status) VALUES
('9789900000101','定价演示·滞销旧书','演示作者','演示出版社','2020-01',98.00,1,'DEMO','PENDING'),
('9789900000102','定价演示·热销图书','演示作者','演示出版社','2021-05',120.00,1,'DEMO','PENDING'),
('9789900000103','定价演示·统计样本书','演示作者','演示出版社','2019-08',90.00,1,'DEMO','PENDING'),
('9789900000104','定价演示·偏差挂起书','演示作者','演示出版社','2022-03',150.00,1,'DEMO','PENDING'),
('9789900000105','定价演示·低毛利书','演示作者','演示出版社','2018-11',60.00,1,'DEMO','PENDING'),
('9789900000106','定价演示·AI异常书','演示作者','演示出版社','2023-02',110.00,1,'DEMO','PENDING'),
('9789900000107','定价演示·积压库存书','演示作者','演示出版社','2020-06',100.00,1,'DEMO','PENDING');

-- ---------- 1) 滞销图书：库龄 150 天、库存 3、无成交 ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-SLOW','BOOK','定价演示·滞销旧书',1,'/api/file/demo',100.00,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 150 DAY);
SET @slow = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@slow,'BOOK','9789900000101');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@slow,'9789900000101','GOOD',100.00,3,0);
SET @slow_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@slow,@slow_sku,NULL,'MANUAL',NULL,@today - INTERVAL 150 DAY,3,3,80.00);

-- ---------- 2) 热销图书：近 30 天 11 笔净成交（样本 11 < 12 冷启动；销量 11 ≥ 2×5 → 热销上浮 10%） ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-HOT','BOOK','定价演示·热销图书',1,'/api/file/demo',106.25,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 10 DAY);
SET @hot = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@hot,'BOOK','9789900000102');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@hot,'9789900000102','GOOD',106.25,3,0);
SET @hot_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@hot,@hot_sku,NULL,'MANUAL',NULL,@today - INTERVAL 10 DAY,3,3,80.00);

INSERT INTO order_master(order_no,member_id,request_key,request_hash,goods_amount,freight,total_amount,status,address_snapshot,expires_at,created_at) VALUES
('DEMO10-HOT-01',1,'demo10-hot-01',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 28 DAY),
('DEMO10-HOT-02',1,'demo10-hot-02',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 26 DAY),
('DEMO10-HOT-03',1,'demo10-hot-03',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 24 DAY),
('DEMO10-HOT-04',1,'demo10-hot-04',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 22 DAY),
('DEMO10-HOT-05',1,'demo10-hot-05',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 20 DAY),
('DEMO10-HOT-06',1,'demo10-hot-06',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 18 DAY),
('DEMO10-HOT-07',1,'demo10-hot-07',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 16 DAY),
('DEMO10-HOT-08',1,'demo10-hot-08',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 14 DAY),
('DEMO10-HOT-09',1,'demo10-hot-09',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 12 DAY),
('DEMO10-HOT-10',1,'demo10-hot-10',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 9 DAY),
('DEMO10-HOT-11',1,'demo10-hot-11',REPEAT('a',64),106.25,0,106.25,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 6 DAY);
INSERT INTO order_item(order_id,product_id,product_type,sku_id,title,unit_price,quantity)
SELECT id,@hot,'BOOK',@hot_sku,'定价演示·热销图书',106.25,1 FROM order_master WHERE order_no LIKE 'DEMO10-HOT-%' ORDER BY id;

-- ---------- 3) 统计样本书：前 60 天 14 笔训练样本 + 后 30 天 3 笔验证样本（17 笔，≥ 12 → L2 生效） ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-L2','BOOK','定价演示·统计样本书',1,'/api/file/demo',100.00,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 20 DAY);
SET @l2 = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@l2,'BOOK','9789900000103');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@l2,'9789900000103','GOOD',100.00,4,0);
SET @l2_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@l2,@l2_sku,NULL,'MANUAL',NULL,@today - INTERVAL 20 DAY,4,4,75.00);

INSERT INTO order_master(order_no,member_id,request_key,request_hash,goods_amount,freight,total_amount,status,address_snapshot,expires_at,created_at) VALUES
('DEMO10-L2-T01',1,'demo10-l2-t01',REPEAT('b',64),88.00,0,88.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 85 DAY),
('DEMO10-L2-T02',1,'demo10-l2-t02',REPEAT('b',64),90.00,0,90.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 82 DAY),
('DEMO10-L2-T03',1,'demo10-l2-t03',REPEAT('b',64),92.00,0,92.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 79 DAY),
('DEMO10-L2-T04',1,'demo10-l2-t04',REPEAT('b',64),94.00,0,94.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 76 DAY),
('DEMO10-L2-T05',1,'demo10-l2-t05',REPEAT('b',64),96.00,0,96.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 73 DAY),
('DEMO10-L2-T06',1,'demo10-l2-t06',REPEAT('b',64),98.00,0,98.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 70 DAY),
('DEMO10-L2-T07',1,'demo10-l2-t07',REPEAT('b',64),100.00,0,100.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 67 DAY),
('DEMO10-L2-T08',1,'demo10-l2-t08',REPEAT('b',64),102.00,0,102.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 64 DAY),
('DEMO10-L2-T09',1,'demo10-l2-t09',REPEAT('b',64),104.00,0,104.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 61 DAY),
('DEMO10-L2-T10',1,'demo10-l2-t10',REPEAT('b',64),106.00,0,106.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 58 DAY),
('DEMO10-L2-T11',1,'demo10-l2-t11',REPEAT('b',64),108.00,0,108.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 55 DAY),
('DEMO10-L2-T12',1,'demo10-l2-t12',REPEAT('b',64),109.00,0,109.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 52 DAY),
('DEMO10-L2-T13',1,'demo10-l2-t13',REPEAT('b',64),110.00,0,110.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 49 DAY),
('DEMO10-L2-T14',1,'demo10-l2-t14',REPEAT('b',64),111.00,0,111.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 46 DAY),
('DEMO10-L2-V01',1,'demo10-l2-v01',REPEAT('b',64),110.00,0,110.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 20 DAY),
('DEMO10-L2-V02',1,'demo10-l2-v02',REPEAT('b',64),112.00,0,112.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 12 DAY),
('DEMO10-L2-V03',1,'demo10-l2-v03',REPEAT('b',64),115.00,0,115.00,'COMPLETED','{"recipient":"演示","phone":"13800000000","region":"演示","detail":"演示"}',NOW(),NOW() - INTERVAL 5 DAY);
INSERT INTO order_item(order_id,product_id,product_type,sku_id,title,unit_price,quantity)
SELECT id,@l2,'BOOK',@l2_sku,'定价演示·统计样本书',
       CASE
         WHEN order_no='DEMO10-L2-T01' THEN 88.00 WHEN order_no='DEMO10-L2-T02' THEN 90.00
         WHEN order_no='DEMO10-L2-T03' THEN 92.00 WHEN order_no='DEMO10-L2-T04' THEN 94.00
         WHEN order_no='DEMO10-L2-T05' THEN 96.00 WHEN order_no='DEMO10-L2-T06' THEN 98.00
         WHEN order_no='DEMO10-L2-T07' THEN 100.00 WHEN order_no='DEMO10-L2-T08' THEN 102.00
         WHEN order_no='DEMO10-L2-T09' THEN 104.00 WHEN order_no='DEMO10-L2-T10' THEN 106.00
         WHEN order_no='DEMO10-L2-T11' THEN 108.00 WHEN order_no='DEMO10-L2-T12' THEN 109.00
         WHEN order_no='DEMO10-L2-T13' THEN 110.00 WHEN order_no='DEMO10-L2-T14' THEN 111.00
         WHEN order_no='DEMO10-L2-V01' THEN 110.00 WHEN order_no='DEMO10-L2-V02' THEN 112.00
         ELSE 115.00
       END,1
FROM order_master WHERE order_no LIKE 'DEMO10-L2-%' ORDER BY id;

-- ---------- 4) 偏差挂起书：现价 100，成本 107 + 履约 5 → 基准 140（+40% > 30% 挂起） ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-DEV','BOOK','定价演示·偏差挂起书',1,'/api/file/demo',100.00,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 2 DAY);
SET @dev = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@dev,'BOOK','9789900000104');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@dev,'9789900000104','GOOD',100.00,2,0);
SET @dev_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@dev,@dev_sku,NULL,'MANUAL',NULL,@today - INTERVAL 1 DAY,2,2,107.00);

-- ---------- 5) 低毛利书：ACCEPTABLE 品相折后毛利率低于最低毛利 → 转人工（验证忽略） ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-LOWM','BOOK','定价演示·低毛利书',1,'/api/file/demo',125.00,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 5 DAY);
SET @lowm = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@lowm,'BOOK','9789900000105');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@lowm,'9789900000105','ACCEPTABLE',125.00,1,0);
SET @lowm_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@lowm,@lowm_sku,NULL,'MANUAL',NULL,@today - INTERVAL 5 DAY,1,1,100.00);

-- ---------- 6) AI 异常书：成本 82 + 履约 5 → 108.75（+8.75%），正常可执行；带 mock 异常钩子时转人工（验证采纳） ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-AI','BOOK','定价演示·AI异常书',1,'/api/file/demo',100.00,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 5 DAY);
SET @ai = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@ai,'BOOK','9789900000106');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@ai,'9789900000106','GOOD',100.00,2,0);
SET @ai_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@ai,@ai_sku,NULL,'MANUAL',NULL,@today - INTERVAL 5 DAY,2,2,82.00);

-- ---------- 7) 服装一物一品：入库一次性出价（REPRICE），成本 50 + 履约 5 → 68.75 ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-CLOTH','CLOTHING','定价演示·棉质黑外套',6,'/api/file/demo',79.00,'UNIQUE','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 3 DAY);
SET @cloth = LAST_INSERT_ID();
INSERT INTO clothing_item(product_id,product_type,item_code,kind,brand,color,material,size,grade,images,flaw_desc,status)
VALUES(@cloth,'CLOTHING','DEMO-P10-C1','外套','演示品牌','黑色','棉','M','GOOD','["/api/file/demo"]','袖口轻微磨损','IN_STOCK');
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@cloth,NULL,'DEMO-P10-C1','MANUAL',NULL,@today - INTERVAL 3 DAY,1,1,50.00);

-- ---------- 8) 库存积压书：库存 6 册、近 30 天无成交（回收联动系数 0.85；每日降价触及 15% 限幅） ----------
INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at,created_at)
VALUES('DEMO-P10-OVER','BOOK','定价演示·积压库存书',1,'/api/file/demo',90.00,'QTY','ON_SALE','MANUAL','CONFIRMED',NOW(3),NOW(3) - INTERVAL 5 DAY);
SET @over = LAST_INSERT_ID();
INSERT INTO book_product(product_id,product_type,isbn) VALUES(@over,'BOOK','9789900000107');
INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(@over,'9789900000107','GOOD',90.00,6,0);
SET @over_sku = LAST_INSERT_ID();
INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
VALUES(@over,@over_sku,NULL,'MANUAL',NULL,@today - INTERVAL 5 DAY,6,6,50.00);

-- 演示关键 ID（便于验收脚本引用）
SELECT @slow AS slow_product, @slow_sku AS slow_sku, @hot AS hot_product, @hot_sku AS hot_sku,
       @l2 AS l2_product, @l2_sku AS l2_sku, @dev AS dev_product, @dev_sku AS dev_sku,
       @lowm AS lowm_product, @lowm_sku AS lowm_sku, @ai AS ai_product, @ai_sku AS ai_sku, @cloth AS cloth_product,
       @over AS over_product, @over_sku AS over_sku;
