-- 修复超时关单停留在 CLOSING 的历史数据。
-- 阶段十二排查发现：expireOrders 先置 CLOSING 再调用 releaseOrder，而旧 releaseOrder 仅把 CREATED 置为 CANCELLED，
-- 导致库存已释放、支付单已关闭的超时订单永久停留 CLOSING。仅修复无 RESERVED/CONSUMED 预留（即库存已释放）的订单，可重复执行。
UPDATE order_master o
SET o.status = 'CANCELLED'
WHERE o.status = 'CLOSING'
  AND NOT EXISTS (
    SELECT 1 FROM order_item i
    JOIN inventory_reservation r ON r.order_item_id = i.id
    WHERE i.order_id = o.id AND r.status IN ('RESERVED', 'CONSUMED')
  );
