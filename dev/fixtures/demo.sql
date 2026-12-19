-- 仅供独立开发库使用。重跑不会重置价格、库存或会员资料。
SET NAMES utf8mb4;
START TRANSACTION;

INSERT INTO member (appid,openid,nickname) VALUES
    ('demo','demo-a','林间'),
    ('demo','demo-b','小舟')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO category (category_code,name) VALUES
    ('demo-books','图书'),
    ('demo-clothes','服装')
ON DUPLICATE KEY UPDATE id=id;

SET @books = (SELECT id FROM category WHERE category_code='demo-books');
SET @clothes = (SELECT id FROM category WHERE category_code='demo-clothes');
INSERT INTO category (category_code,name,parent_id) VALUES
    ('demo-fiction','小说',@books),
    ('demo-essay','散文',@books),
    ('demo-literature','文学',@books),
    ('demo-history','历史',@books),
    ('demo-children','童书',@books),
    ('demo-textbook','教材教辅',@books),
    ('demo-tops','上衣',@clothes),
    ('demo-coats','外套',@clothes),
    ('demo-pants','裤装',@clothes),
    ('demo-dress','裙装',@clothes),
    ('demo-shoes','鞋靴',@clothes),
    ('demo-accessories','包袋配饰',@clothes)
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO product (product_code,product_type,title,category_id,sale_price,stock_mode,status,source) VALUES
    ('demo-9787000000001','BOOK','山谷来信',(SELECT id FROM category WHERE category_code='demo-fiction'),12,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000018','BOOK','雨后街巷',(SELECT id FROM category WHERE category_code='demo-fiction'),13,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000025','BOOK','晚风书店',(SELECT id FROM category WHERE category_code='demo-fiction'),14,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000032','BOOK','纸上行舟',(SELECT id FROM category WHERE category_code='demo-fiction'),15,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000049','BOOK','北方的树',(SELECT id FROM category WHERE category_code='demo-essay'),16,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000056','BOOK','城市散步',(SELECT id FROM category WHERE category_code='demo-essay'),17,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000063','BOOK','旧日花园',(SELECT id FROM category WHERE category_code='demo-essay'),18,'QTY','ON_SALE','MANUAL'),
    ('demo-9787000000070','BOOK','四季小记',(SELECT id FROM category WHERE category_code='demo-essay'),19,'QTY','ON_SALE','MANUAL'),
    ('demo-C00','CLOTHING','棉质白衬衫',(SELECT id FROM category WHERE category_code='demo-tops'),39,'UNIQUE','ON_SALE','MANUAL'),
    ('demo-C01','CLOTHING','薄荷绿针织衫',(SELECT id FROM category WHERE category_code='demo-tops'),49,'UNIQUE','ON_SALE','MANUAL'),
    ('demo-C02','CLOTHING','条纹短袖',(SELECT id FROM category WHERE category_code='demo-tops'),59,'UNIQUE','ON_SALE','MANUAL'),
    ('demo-C03','CLOTHING','海军蓝风衣',(SELECT id FROM category WHERE category_code='demo-coats'),69,'UNIQUE','ON_SALE','MANUAL'),
    ('demo-C04','CLOTHING','灯芯绒夹克',(SELECT id FROM category WHERE category_code='demo-coats'),79,'UNIQUE','ON_SALE','MANUAL'),
    ('demo-C05','CLOTHING','羊毛短大衣',(SELECT id FROM category WHERE category_code='demo-coats'),89,'UNIQUE','ON_SALE','MANUAL')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO product (product_code,product_type,title,category_id,sale_price,stock_mode,status,source,published_at,inbound_status,inbound_confirmed_at) VALUES
    ('demo-9787000001008','BOOK','灯下手记',(SELECT id FROM category WHERE category_code='demo-literature'),18,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001015','BOOK','雨夜书简',(SELECT id FROM category WHERE category_code='demo-literature'),22,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001022','BOOK','旧城春秋',(SELECT id FROM category WHERE category_code='demo-history'),24,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001039','BOOK','河岸纪年',(SELECT id FROM category WHERE category_code='demo-history'),28,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001046','BOOK','星星邮局',(SELECT id FROM category WHERE category_code='demo-children'),16,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001053','BOOK','小狐狸的秋天',(SELECT id FROM category WHERE category_code='demo-children'),20,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001060','BOOK','数学思维入门',(SELECT id FROM category WHERE category_code='demo-textbook'),15,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-9787000001077','BOOK','英语阅读进阶',(SELECT id FROM category WHERE category_code='demo-textbook'),19,'QTY','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C06','CLOTHING','棉质休闲裤',(SELECT id FROM category WHERE category_code='demo-pants'),59,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C07','CLOTHING','高腰阔腿裤',(SELECT id FROM category WHERE category_code='demo-pants'),69,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C08','CLOTHING','碎花连衣裙',(SELECT id FROM category WHERE category_code='demo-dress'),89,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C09','CLOTHING','百褶半身裙',(SELECT id FROM category WHERE category_code='demo-dress'),79,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C10','CLOTHING','复古乐福鞋',(SELECT id FROM category WHERE category_code='demo-shoes'),99,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C11','CLOTHING','帆布低帮鞋',(SELECT id FROM category WHERE category_code='demo-shoes'),79,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C12','CLOTHING','帆布托特包',(SELECT id FROM category WHERE category_code='demo-accessories'),49,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3)),
    ('demo-C13','CLOTHING','羊毛围巾',(SELECT id FROM category WHERE category_code='demo-accessories'),39,'UNIQUE','ON_SALE','MANUAL',NOW(3),'CONFIRMED',NOW(3))
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO book_isbn_master (isbn,title,author,publisher,category_id,source,data_status) VALUES
    ('9787000000001','山谷来信','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-fiction'),'DEMO','VERIFIED'),
    ('9787000000018','雨后街巷','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-fiction'),'DEMO','VERIFIED'),
    ('9787000000025','晚风书店','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-fiction'),'DEMO','VERIFIED'),
    ('9787000000032','纸上行舟','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-fiction'),'DEMO','VERIFIED'),
    ('9787000000049','北方的树','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-essay'),'DEMO','VERIFIED'),
    ('9787000000056','城市散步','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-essay'),'DEMO','VERIFIED'),
    ('9787000000063','旧日花园','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-essay'),'DEMO','VERIFIED'),
    ('9787000000070','四季小记','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-essay'),'DEMO','VERIFIED')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO book_product (product_id,isbn) VALUES
    ((SELECT id FROM product WHERE product_code='demo-9787000000001'),'9787000000001'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000018'),'9787000000018'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000025'),'9787000000025'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000032'),'9787000000032'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000049'),'9787000000049'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000056'),'9787000000056'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000063'),'9787000000063'),
    ((SELECT id FROM product WHERE product_code='demo-9787000000070'),'9787000000070')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO book_sku (product_id,isbn,grade,sale_price,stock_qty) VALUES
    ((SELECT id FROM product WHERE product_code='demo-9787000000001'),'9787000000001','GOOD',12,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000001'),'9787000000001','LIKE_NEW',17,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000018'),'9787000000018','GOOD',13,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000018'),'9787000000018','LIKE_NEW',18,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000025'),'9787000000025','GOOD',14,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000025'),'9787000000025','LIKE_NEW',19,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000032'),'9787000000032','GOOD',15,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000032'),'9787000000032','LIKE_NEW',20,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000049'),'9787000000049','GOOD',16,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000049'),'9787000000049','LIKE_NEW',21,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000056'),'9787000000056','GOOD',17,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000056'),'9787000000056','LIKE_NEW',22,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000063'),'9787000000063','GOOD',18,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000063'),'9787000000063','LIKE_NEW',23,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000000070'),'9787000000070','GOOD',19,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000000070'),'9787000000070','LIKE_NEW',24,1)
ON DUPLICATE KEY UPDATE sku_id=sku_id;

INSERT INTO clothing_item (product_id,item_code,kind,color,size,grade,flaw_desc,status) VALUES
    ((SELECT id FROM product WHERE product_code='demo-C00'),'demo-C00','上衣','白色','S','GOOD','袖口轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C01'),'demo-C01','上衣','薄荷绿','M','GOOD','袖口轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C02'),'demo-C02','上衣','蓝白','L','GOOD','袖口轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C03'),'demo-C03','外套','海军蓝','S','GOOD','袖口轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C04'),'demo-C04','外套','棕色','M','GOOD','袖口轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C05'),'demo-C05','外套','灰色','L','GOOD','袖口轻微磨损','IN_STOCK')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO book_isbn_master (isbn,title,author,publisher,category_id,source,data_status) VALUES
    ('9787000001008','灯下手记','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-literature'),'DEMO','VERIFIED'),
    ('9787000001015','雨夜书简','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-literature'),'DEMO','VERIFIED'),
    ('9787000001022','旧城春秋','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-history'),'DEMO','VERIFIED'),
    ('9787000001039','河岸纪年','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-history'),'DEMO','VERIFIED'),
    ('9787000001046','星星邮局','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-children'),'DEMO','VERIFIED'),
    ('9787000001053','小狐狸的秋天','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-children'),'DEMO','VERIFIED'),
    ('9787000001060','数学思维入门','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-textbook'),'DEMO','VERIFIED'),
    ('9787000001077','英语阅读进阶','示例作者','示例出版社',(SELECT id FROM category WHERE category_code='demo-textbook'),'DEMO','VERIFIED')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO book_product (product_id,isbn) VALUES
    ((SELECT id FROM product WHERE product_code='demo-9787000001008'),'9787000001008'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001015'),'9787000001015'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001022'),'9787000001022'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001039'),'9787000001039'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001046'),'9787000001046'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001053'),'9787000001053'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001060'),'9787000001060'),
    ((SELECT id FROM product WHERE product_code='demo-9787000001077'),'9787000001077')
ON DUPLICATE KEY UPDATE id=id;

INSERT INTO book_sku (product_id,isbn,grade,sale_price,stock_qty) VALUES
    ((SELECT id FROM product WHERE product_code='demo-9787000001008'),'9787000001008','GOOD',18,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001008'),'9787000001008','LIKE_NEW',23,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001015'),'9787000001015','GOOD',22,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001015'),'9787000001015','LIKE_NEW',27,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001022'),'9787000001022','GOOD',24,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001022'),'9787000001022','LIKE_NEW',29,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001039'),'9787000001039','GOOD',28,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001039'),'9787000001039','LIKE_NEW',33,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001046'),'9787000001046','GOOD',16,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001046'),'9787000001046','LIKE_NEW',21,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001053'),'9787000001053','GOOD',20,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001053'),'9787000001053','LIKE_NEW',25,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001060'),'9787000001060','GOOD',15,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001060'),'9787000001060','LIKE_NEW',20,1),
    ((SELECT id FROM product WHERE product_code='demo-9787000001077'),'9787000001077','GOOD',19,2),
    ((SELECT id FROM product WHERE product_code='demo-9787000001077'),'9787000001077','LIKE_NEW',24,1)
ON DUPLICATE KEY UPDATE sku_id=sku_id;

INSERT INTO clothing_item (product_id,item_code,kind,brand,color,material,size,grade,flaw_desc,status) VALUES
    ((SELECT id FROM product WHERE product_code='demo-C06'),'demo-C06','裤装','拾光制衣','卡其','棉','M','GOOD','裤脚轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C07'),'demo-C07','裤装','拾光制衣','黑色','牛仔布','S','GOOD','腰头轻微褪色','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C08'),'demo-C08','连衣裙','拾光制衣','碎花','雪纺','M','GOOD','裙摆轻微勾丝','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C09'),'demo-C09','半身裙','拾光制衣','藏青','聚酯纤维','M','GOOD','腰带扣轻微划痕','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C10'),'demo-C10','鞋靴','拾光制衣','棕色','牛皮','38','GOOD','鞋头轻微折痕','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C11'),'demo-C11','鞋靴','拾光制衣','白色','帆布','39','GOOD','鞋底轻微磨损','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C12'),'demo-C12','包袋配饰','拾光制衣','米白','帆布','均码','GOOD','边角轻微磨白','IN_STOCK'),
    ((SELECT id FROM product WHERE product_code='demo-C13'),'demo-C13','包袋配饰','拾光制衣','格纹','羊毛','均码','GOOD','流苏轻微起球','IN_STOCK')
ON DUPLICATE KEY UPDATE id=id;

-- 演示成本假设为售价的 40%，仅补齐没有任何批次的演示库存，重跑不重置已消耗批次。
INSERT INTO price_cost_batch(product_id,sku_id,source_type,inbound_date,qty_in,qty_remaining,unit_cost)
SELECT s.product_id,s.sku_id,'MANUAL',CURRENT_DATE(),s.stock_qty,s.stock_qty,ROUND(s.sale_price*0.40,2)
FROM book_sku s JOIN product p ON p.id=s.product_id
WHERE p.product_code LIKE 'demo-%' AND s.stock_qty>0
  AND NOT EXISTS (SELECT 1 FROM price_cost_batch b WHERE b.product_id=s.product_id AND b.sku_id=s.sku_id);

INSERT INTO price_cost_batch(product_id,item_code,source_type,inbound_date,qty_in,qty_remaining,unit_cost)
SELECT i.product_id,i.item_code,'MANUAL',CURRENT_DATE(),1,1,ROUND(p.sale_price*0.40,2)
FROM clothing_item i JOIN product p ON p.id=i.product_id
WHERE p.product_code LIKE 'demo-%' AND i.status='IN_STOCK'
  AND NOT EXISTS (SELECT 1 FROM price_cost_batch b WHERE b.product_id=i.product_id AND b.item_code=i.item_code);

COMMIT;
