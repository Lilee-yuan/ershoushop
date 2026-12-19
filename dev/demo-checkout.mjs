// 仅用于带 demo.sql 的本地模拟环境。默认取消订单，避免重复演示耗尽库存。
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'

const port = Number(process.env.API_HOST_PORT || 8080)
assert(Number.isInteger(port) && port > 0 && port <= 65535, '无效的 API_HOST_PORT')
const base = `http://127.0.0.1:${port}/api`
const mode = process.argv[2] || '--cancel'
assert(['--cancel', '--pay', '--late'].includes(mode), '可用参数 --cancel、--pay、--late')
let token

async function api(path, body) {
  const res = await fetch(base + path, {
    method: body === undefined ? 'GET' : 'POST', redirect: 'error', signal: AbortSignal.timeout(10000),
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: 'Bearer ' + token }) },
    body: JSON.stringify(body)
  })
  const result = await res.json()
  assert(res.ok && result.code === 0, `${path} HTTP ${res.status} ${result.message}`)
  return result.data
}

async function run() {
  token = (await api('/auth/login', { code: randomUUID() })).token
  assert(token, '请在 local 模式启用 WX_MOCK')
  assert.equal((await api('/cart')).length, 0, '演示账号购物车不为空，已停止，避免提交其他商品')
  const books = await api('/product/list?size=50')
  const book = books.items.find(b => b.type === 'BOOK' && b.title === '山谷来信' && !b.soldOut)
  assert(book, '请在独立环境导入 dev/fixtures/demo.sql，并确认《山谷来信》有库存')
  const sku = (await api('/product/' + book.id)).skus.find(s => s.stockQty > 0)
  assert(sku, '没有可用 SKU')
  const recipient = '交易演示'
  const address = (await api('/member/address')).find(a => a.recipient === recipient) ||
    await api('/member/address', { recipient, phone: '13800000000', region: '上海市 上海市 浦东新区', detail: '示例路 10 号' })
  await api('/cart', { productId: book.id, skuId: sku.skuId, quantity: 1 })
  const checkout = await api('/cart/checkout')
  assert.equal(checkout.items.length, 1)
  assert.match(checkout.checkoutToken, /^[a-f0-9]{64}$/)
  const payload = { requestKey: randomUUID(), addressId: address.id, checkoutToken: checkout.checkoutToken }
  const orders = await Promise.all(Array.from({ length: 8 }, () => api('/order', payload)))
  const { orderId, totalAmount } = orders[0]
  assert(orderId && orders.every(o => o.orderId === orderId))
  assert.equal((await api('/cart')).length, 0)
  console.log(`8 次并发请求 → 1 个订单 #${orderId}，金额 ¥${totalAmount}`)
  const path = '/order/' + orderId
  const pay = await api(path + '/pay', {})
  assert.equal(pay.mock, true, '必须使用模拟支付，停止演示')
  if (mode !== '--pay') await api(path + '/cancel', {})
  if (mode !== '--cancel') {
    const notice = { payNo: pay.payNo, success: true, transactionNo: 'demo-' + pay.payNo }
    await Promise.all([api('/pay/notify', notice), api('/pay/notify', notice)])
  }
  const status = await api(path + '/pay-status')
  assert.equal(status.orderStatus, mode === '--pay' ? 'PAID' : 'CANCELLED')
  assert.equal(status.payStatus, mode === '--cancel' ? 'CLOSED' : 'SUCCESS')
  console.log(`订单 ${status.orderStatus}，支付单 ${status.payStatus}`)
  if (mode === '--late') {
    const refund = (await api(path)).refund
    assert.equal(refund?.initiator, 'SYSTEM')
    assert(['REQUESTED', 'SUCCESS'].includes(refund.status))
    console.log(`迟到付款 → 退款单 ${refund.refundNo}，状态 ${refund.status}`)
  }
}

try {
  await run()
} finally {
  if (token) await api('/auth/logout', {}).catch(() => console.warn('退出模拟登录失败'))
}
