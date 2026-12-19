# 对已导入演示数据的开发库执行。每项测试独立事务，退出连接自动回滚。
param([int]$Port=3306, [string]$Database='secondhand_mall', [string]$User='mall')
function Test-Statement([string]$Sql, [string]$Expected) {
    $result = "START TRANSACTION; $Sql; ROLLBACK;" | mysql --no-defaults --host=127.0.0.1 --port=$Port --user=$User --batch --skip-column-names $Database 2>&1
    if ($Expected -match '^ERROR') {
        if ($LASTEXITCODE -eq 0 -or "$result" -notmatch $Expected) { throw "Expected $Expected, got $result" }
    } elseif ($LASTEXITCODE -ne 0 -or "$result" -ne $Expected) { throw "Expected $Expected, got $result" }
    Write-Output "PASS $Expected"
}
Test-Statement "SELECT COUNT(*) FROM member WHERE appid='demo'" '2'
Test-Statement "SELECT COUNT(*) FROM book_isbn_master WHERE source='DEMO'" '8'
Test-Statement "SELECT COUNT(*) FROM product p JOIN book_product b ON p.id=b.product_id JOIN book_sku s ON b.isbn=s.isbn WHERE p.product_code LIKE 'demo-%'" '16'
Test-Statement "SELECT COUNT(*) FROM product p JOIN clothing_item c ON p.id=c.product_id WHERE p.product_code LIKE 'demo-%'" '6'
Test-Statement "INSERT INTO book_sku(product_id,isbn,grade,sale_price) SELECT product_id,isbn,grade,sale_price FROM book_sku LIMIT 1" 'ERROR 1062'
Test-Statement "SELECT COUNT(*) FROM (SELECT b.isbn FROM book_product b JOIN book_sku s ON b.isbn=s.isbn JOIN product p ON b.product_id=p.id WHERE p.product_code LIKE 'demo-%' GROUP BY b.isbn HAVING COUNT(DISTINCT grade)=2) g" '8'
Test-Statement "UPDATE book_sku SET stock_qty=-1 LIMIT 1" 'ERROR 3819'
Test-Statement "UPDATE book_sku SET locked_qty=-1 LIMIT 1" 'ERROR 3819'
Test-Statement "UPDATE clothing_item SET item_code='verify-dup' LIMIT 2" 'ERROR 1062'
Test-Statement "
INSERT INTO order_master(order_no,member_id,request_key,request_hash,goods_amount,total_amount,status,address_snapshot,expires_at)
SELECT UUID(),id,UUID(),SHA2(UUID(),256),1,1,'CREATED',JSON_OBJECT(),NOW() FROM member WHERE appid='demo' LIMIT 1;
SET @oid=LAST_INSERT_ID();
INSERT INTO order_item(order_id,product_id,product_type,sku_id,title,unit_price,quantity)
SELECT @oid,product_id,'BOOK',sku_id,'demo',1,1 FROM book_sku LIMIT 1;
SET @line=LAST_INSERT_ID();
INSERT INTO inventory_reservation(order_item_id,quantity,status) VALUES (@line,1,'RESERVED'),(@line,1,'RESERVED')" 'ERROR 1062'
