<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import 'element-plus/es/components/button/style/css'

const props = defineProps<{ token: string; role?: 'ADMIN' | 'OPERATOR' }>()
const isAdmin = computed(() => props.role === 'ADMIN')

type OrderItem = {
  productId: string; type: string; title: string; image?: string | null
  unitPrice?: string; quantity: number; grade?: string | null
}
type RefundInfo = {
  refundNo: string; amount: string; status: string; reason?: string | null; initiator?: string | null
  remark?: string | null; createdAt?: string | null; updatedAt?: string | null
}
type PayInfo = { payNo: string; channel: string; amount: string; status: string; transactionNo?: string | null; createdAt?: string | null }
type OrderRow = {
  id: string; orderNo: string; memberId: string; memberNickname?: string | null; memberPhone?: string | null
  status: string; goodsAmount?: string; totalAmount: string; items: OrderItem[]; itemCount: number
  trackingNo?: string | null; shippedAt?: string | null; refundStatus?: string | null; refundNo?: string | null
  refundInitiator?: string | null; createdAt?: string | null
}
type OrderDetail = OrderRow & {
  freight?: string; address?: Record<string, string> | null; pay?: PayInfo | null; refund?: RefundInfo | null
}
type WithdrawRow = {
  id: string; memberId: string; memberNickname?: string | null; memberPhone?: string | null; withdrawNo: string
  amount: string; accountType: string; accountInfo: string; status: string; remark?: string | null
  handledAt?: string | null; createdAt?: string | null
}
type WithdrawPage = { items: WithdrawRow[]; total: number; page: number; size: number }
type ConfirmState = {
  kind: 'refund' | 'rejectRefund' | 'withdrawApprove' | 'withdrawReject'
  orderId?: string; withdrawId?: string; title: string; body: string; remarkLabel?: string; remarkPlaceholder?: string
}

const orderStatusText: Record<string, string> = {
  CREATED: '待支付', CLOSING: '关闭中', PAID: '待发货', SHIPPED: '已发货', COMPLETED: '已完成', CANCELLED: '已取消'
}
const refundStatusText: Record<string, string> = {
  APPLIED: '退款待审核', REQUESTED: '退款处理中', PROCESSING: '退款处理中', SUCCESS: '已退款',
  FAILED: '退款失败', REJECTED: '退款已驳回'
}
const channelText: Record<string, string> = { WECHAT: '微信支付', BALANCE: '余额支付' }
const withdrawStatusText: Record<string, string> = { REQUESTED: '待打款', PAID: '已打款', REJECTED: '已驳回' }
const accountTypeText: Record<string, string> = { WECHAT: '微信', ALIPAY: '支付宝', BANK: '银行卡' }

const busy = ref(false)
const busyKey = ref('')
const error = ref('')
const notice = ref('')
let toastTimer: number | undefined
watch([error, notice], ([err, ok]) => {
  if (toastTimer) window.clearTimeout(toastTimer)
  if (err || ok) toastTimer = window.setTimeout(() => { error.value = ''; notice.value = '' }, err ? 12000 : 7000)
})

const section = ref<'orders' | 'withdraws'>('orders')

// ---------- 请求辅助 ----------
async function api<T>(path: string, method = 'GET', body?: object): Promise<T> {
  const res = await fetch('/api/' + path, {
    method, signal: AbortSignal.timeout(30000),
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + props.token },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  if (!res.headers.get('content-type')?.includes('json')) throw new Error('后端未连接，请确认服务已启动')
  const result = await res.json()
  if (!res.ok || result.code !== 0) throw new Error(result.message || '请求失败')
  return result.data as T
}
async function run(fn: () => Promise<void>, key = '') {
  if (busy.value) return
  busy.value = true
  busyKey.value = key
  error.value = ''
  notice.value = ''
  try {
    await fn()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '操作失败，请稍后重试'
  } finally {
    busy.value = false
    busyKey.value = ''
  }
}
function timeText(v?: string | null) {
  if (!v) return '—'
  return String(v).replace('T', ' ').slice(0, 16)
}
function money(v?: string | number | null) {
  if (v === null || v === undefined || v === '') return '0.00'
  const n = Number(v)
  return Number.isFinite(n) ? n.toFixed(2) : String(v)
}
function hideImg(e: Event) {
  const el = e.target as HTMLImageElement | null
  if (el) el.style.display = 'none'
}

// ---------- 订单履约 ----------
const orderFilters = ref({ status: '', refundStatus: '', keyword: '' })
const orderPage = ref(1)
const orderSize = 10
const orders = ref<OrderRow[]>([])
const selectedId = ref<string | null>(null)
const orderDetail = ref<OrderDetail | null>(null)
const detailRef = ref<HTMLElement | null>(null)
const trackingInput = ref('')

async function loadOrders(p = orderPage.value) {
  const q = new URLSearchParams()
  if (orderFilters.value.status) q.set('status', orderFilters.value.status)
  if (orderFilters.value.refundStatus) q.set('refundStatus', orderFilters.value.refundStatus)
  if (orderFilters.value.keyword.trim()) q.set('keyword', orderFilters.value.keyword.trim())
  q.set('page', String(p))
  q.set('size', String(orderSize))
  orders.value = await api<OrderRow[]>('admin/order?' + q.toString())
  orderPage.value = p
}
async function loadOrderDetail(id: string, scroll = true) {
  const d = await api<OrderDetail>('admin/order/' + id)
  orderDetail.value = d
  trackingInput.value = d.trackingNo || ''
  if (scroll) nextTick(() => detailRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
}
function switchSection(next: 'orders' | 'withdraws') {
  if (section.value === next) return
  section.value = next
  run(async () => {
    if (next === 'orders') {
      await loadOrders()
      if (selectedId.value) await loadOrderDetail(selectedId.value, false)
    } else {
      await loadWithdraws()
    }
  }, 'section')
}
function searchOrders() {
  run(() => loadOrders(1), 'search')
}
function applyOrderFilter() {
  if (orderFilters.value.status) orderFilters.value.refundStatus = ''
  run(() => loadOrders(1), 'filter')
}
function filterRefundApplied() {
  orderFilters.value.status = ''
  orderFilters.value.refundStatus = orderFilters.value.refundStatus === 'APPLIED' ? '' : 'APPLIED'
  run(() => loadOrders(1), 'filter')
}
function resetOrderFilter() {
  orderFilters.value = { status: '', refundStatus: '', keyword: '' }
  run(() => loadOrders(1), 'filter')
}
function goOrderPage(p: number) {
  if (p < 1) return
  run(() => loadOrders(p), 'page')
}
function openOrder(o: OrderRow) {
  selectedId.value = o.id
  run(() => loadOrderDetail(o.id), 'open-' + o.id)
}
async function refreshAll() {
  if (busy.value) return
  run(async () => {
    if (section.value === 'orders') {
      await loadOrders()
      if (selectedId.value) await loadOrderDetail(selectedId.value, false)
    } else {
      await loadWithdraws()
    }
  }, 'refresh')
}
function refreshDetail() {
  if (!orderDetail.value) return
  run(() => loadOrderDetail(orderDetail.value!.id, false), 'refresh-detail')
}
function ship() {
  const d = orderDetail.value
  if (!d) return
  run(async () => {
    const trackingNo = trackingInput.value.trim()
    if (!trackingNo) throw new Error('请填写物流单号后再发货')
    await api('admin/order/' + d.id + '/ship', 'POST', { trackingNo })
    await Promise.all([loadOrders(), loadOrderDetail(d.id, false)])
    notice.value = `订单 ${d.orderNo} 已发货（物流单号 ${trackingNo}），会员可在小程序订单详情查看`
  }, 'ship')
}

const refundActive = computed(() => {
  const s = orderDetail.value?.refund?.status
  return s === 'APPLIED' || s === 'REQUESTED' || s === 'PROCESSING'
})
const canShip = computed(() => orderDetail.value?.status === 'PAID' && !refundActive.value)
const canRefund = computed(() => {
  const d = orderDetail.value
  if (!d || !isAdmin.value) return false
  if (!['PAID', 'SHIPPED', 'COMPLETED'].includes(d.status)) return false
  const rs = d.refund?.status
  return !rs || rs === 'FAILED' || rs === 'REJECTED'
})
const refundApplied = computed(() => orderDetail.value?.refund?.status === 'APPLIED')

function askRefund(kind: 'refund' | 'rejectRefund', d: OrderDetail) {
  if (kind === 'refund') {
    const channel = d.pay?.channel === 'BALANCE' ? '余额支付，将原路退回会员余额' : '微信支付，将原路退回微信'
    const effect = d.status === 'PAID'
      ? '订单将取消并退回库存。'
      : '订单已发货或已完成，退款不会自动把商品退回可售库存，请确认已与会员协商退回实物。'
    confirmState.value = {
      kind: 'refund', orderId: d.id,
      title: d.refund?.status === 'APPLIED' ? '同意会员退款申请' : '确认发起整单退款',
      body: `订单 ${d.orderNo}，退款金额 ¥${money(d.pay?.amount ?? d.totalAmount)}（${channel}）。${effect}`
    }
  } else {
    confirmState.value = {
      kind: 'rejectRefund', orderId: d.id, title: '驳回退款申请',
      body: `订单 ${d.orderNo} 保持当前状态不变，会员可补充说明后重新申请。`,
      remarkLabel: '驳回原因（选填，会员可在订单详情看到）', remarkPlaceholder: '例如：请先联系客服确认退货方式'
    }
  }
  confirmRemark.value = ''
}

// ---------- 提现审核 ----------
const withdrawFilter = ref('REQUESTED')
const withdrawPage = ref(1)
const withdrawSize = 10
const withdraws = ref<WithdrawRow[]>([])
const withdrawTotal = ref(0)
const selectedWithdrawId = ref<string | null>(null)
const selectedWithdraw = computed(() => withdraws.value.find(w => w.id === selectedWithdrawId.value) || null)

async function loadWithdraws(p = 1) {
  const q = new URLSearchParams()
  if (withdrawFilter.value) q.set('status', withdrawFilter.value)
  q.set('page', String(p))
  q.set('size', String(withdrawSize))
  const res = await api<WithdrawPage>('admin/withdraws?' + q.toString())
  withdraws.value = res.items || []
  withdrawTotal.value = res.total || 0
  withdrawPage.value = res.page || p
  if (selectedWithdrawId.value && !withdraws.value.some(w => w.id === selectedWithdrawId.value)) {
    selectedWithdrawId.value = null
  }
}
function changeWithdrawFilter(status: string) {
  withdrawFilter.value = status
  selectedWithdrawId.value = null
  run(() => loadWithdraws(1), 'withdraw-filter')
}
function goWithdrawPage(p: number) {
  if (p < 1) return
  const maxPage = Math.max(1, Math.ceil(withdrawTotal.value / withdrawSize))
  if (p > maxPage) return
  run(() => loadWithdraws(p), 'withdraw-page')
}
function openWithdraw(w: WithdrawRow) {
  selectedWithdrawId.value = selectedWithdrawId.value === w.id ? null : w.id
}
function askWithdraw(kind: 'withdrawApprove' | 'withdrawReject', w: WithdrawRow) {
  if (kind === 'withdrawApprove') {
    confirmState.value = {
      kind, withdrawId: w.id, title: '确认已完成打款',
      body: `向会员 ${w.memberNickname || ('#' + w.memberId)} 打款 ¥${money(w.amount)}（${accountTypeText[w.accountType] || w.accountType}：${w.accountInfo}）。确认后申请标记为已打款，不可撤销。`,
      remarkLabel: '打款备注（选填，如转账单号）', remarkPlaceholder: '例如：微信转账单号 1000xxxx'
    }
  } else {
    confirmState.value = {
      kind, withdrawId: w.id, title: '驳回提现申请',
      body: `驳回后 ¥${money(w.amount)} 将原路退回会员 ${w.memberNickname || ('#' + w.memberId)} 的账户余额。`,
      remarkLabel: '驳回原因（选填，会员可见）', remarkPlaceholder: '例如：收款账号信息有误，请核对后重新提交'
    }
  }
  confirmRemark.value = ''
}

// ---------- 二次确认 ----------
const confirmState = ref<ConfirmState | null>(null)
const confirmRemark = ref('')

function submitConfirm() {
  const c = confirmState.value
  if (!c) return
  const remark = confirmRemark.value.trim()
  run(async () => {
    if (c.kind === 'refund' && c.orderId) {
      const before = orderDetail.value
      const res = await api<{ status: string }>('admin/order/' + c.orderId + '/refund', 'POST')
      confirmState.value = null
      await Promise.all([loadOrders(), loadOrderDetail(c.orderId, false)])
      if (res.status === 'SUCCESS') {
        const parts: string[] = []
        parts.push(before?.pay?.channel === 'BALANCE' ? '已原路退回会员余额' : '已原路退回微信')
        if (before?.status === 'PAID') parts.push('订单已取消并退回库存')
        else parts.push('已发货/已完成订单未自动退回库存，请线下确认退货')
        notice.value = '退款已完成：' + parts.join('，')
      } else if (res.status === 'REQUESTED') {
        notice.value = '退款已登记，系统将按原退款单号核对渠道结果，请勿重复发起'
      } else if (res.status === 'FAILED') {
        notice.value = '渠道已关闭本次退款，请核对退款单后再操作'
      } else {
        notice.value = '退款处理中，系统会自动查询并同步退款结果'
      }
    } else if (c.kind === 'rejectRefund' && c.orderId) {
      await api('admin/order/' + c.orderId + '/refund-reject', 'POST', { remark: remark || null })
      confirmState.value = null
      await Promise.all([loadOrders(), loadOrderDetail(c.orderId, false)])
      notice.value = '已驳回退款申请，订单保持原状态；会员可重新申请退款'
    } else if (c.kind === 'withdrawApprove' && c.withdrawId) {
      await api('admin/withdraws/' + c.withdrawId + '/approve', 'POST', { remark: remark || null })
      confirmState.value = null
      await loadWithdraws(withdrawPage.value)
      notice.value = '提现申请已标记为已打款'
    } else if (c.kind === 'withdrawReject' && c.withdrawId) {
      await api('admin/withdraws/' + c.withdrawId + '/reject', 'POST', { remark: remark || null })
      confirmState.value = null
      await loadWithdraws(withdrawPage.value)
      notice.value = '已驳回提现申请，金额已退回会员余额'
    }
  }, 'confirm')
}

onMounted(() => {
  run(() => loadOrders(1), 'init')
})
</script>

<template>
  <div v-if="error || notice" class="ow-toast" :class="{ err: !!error }" role="status" aria-live="polite">
    <span>{{ error || notice }}</span>
    <button type="button" aria-label="关闭提示" @click="error = ''; notice = ''">×</button>
  </div>

  <section class="panel card">
    <div class="line">
      <div class="ow-tabs">
        <ElButton size="small" :type="section === 'orders' ? 'primary' : ''" :disabled="busy" @click="switchSection('orders')">订单履约</ElButton>
        <ElButton size="small" :type="section === 'withdraws' ? 'primary' : ''" :disabled="busy" @click="switchSection('withdraws')">提现审核</ElButton>
      </div>
      <div class="ow-actions">
        <span v-if="!isAdmin" class="muted">当前为运营人员账号：可查看订单与发货；退款、提现审核需管理员操作</span>
        <ElButton size="small" :loading="busyKey === 'refresh'" :disabled="busy" @click="refreshAll">刷新</ElButton>
      </div>
    </div>
  </section>

  <template v-if="section === 'orders'">
    <section class="panel card">
      <div class="line">
        <div>
          <h3>订单列表</h3>
          <p class="muted">先查看订单与物流，待发货订单填写物流单号发货；会员可在小程序订单详情看到物流单号，并可申请退款。</p>
        </div>
        <div class="ow-filters">
          <select v-model="orderFilters.status" class="ow-select" :disabled="busy" aria-label="订单状态" @change="applyOrderFilter">
            <option value="">全部状态</option>
            <option value="CREATED">待支付</option>
            <option value="PAID">待发货</option>
            <option value="SHIPPED">已发货</option>
            <option value="COMPLETED">已完成</option>
            <option value="CANCELLED">已取消</option>
          </select>
          <ElButton size="small" :type="orderFilters.refundStatus === 'APPLIED' ? 'warning' : ''" :disabled="busy" @click="filterRefundApplied">待审退款</ElButton>
          <input
            v-model="orderFilters.keyword" class="ow-input" placeholder="订单号 / 会员昵称 / 手机号"
            :disabled="busy" @keyup.enter="searchOrders"
          />
          <ElButton size="small" :loading="busyKey === 'search'" :disabled="busy" @click="searchOrders">搜索</ElButton>
          <ElButton size="small" :disabled="busy" @click="resetOrderFilter">重置</ElButton>
        </div>
      </div>
      <div class="table-wrap">
        <table>
          <thead>
            <tr><th>订单号 / 下单时间</th><th>商品</th><th>会员</th><th>实付</th><th>状态</th><th>物流 / 退款</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="o in orders" :key="o.id" :class="{ picked: selectedId === o.id }">
            <td><b>{{ o.orderNo }}</b><div class="muted">#{{ o.id }} · {{ timeText(o.createdAt) }}</div></td>
            <td>
              <div v-for="it in o.items.slice(0, 2)" :key="it.productId + it.title" class="ow-item-cell">
                <img v-if="it.image" :src="it.image + '?w=120'" alt="" class="ow-thumb" @error="hideImg" />
                <span>{{ it.title }} ×{{ it.quantity }}</span>
              </div>
              <div v-if="o.itemCount > 0" class="muted">共 {{ o.itemCount }} 件</div>
            </td>
            <td>{{ o.memberNickname || '—' }}<div class="muted">{{ o.memberPhone || ('会员 #' + o.memberId) }}</div></td>
            <td>¥{{ money(o.totalAmount) }}</td>
            <td>
              <span class="badge" :class="'st-' + o.status">{{ orderStatusText[o.status] || o.status }}</span>
              <div v-if="o.refundStatus" class="ow-refund-tag">
                <span class="badge" :class="'rf-' + o.refundStatus">{{ refundStatusText[o.refundStatus] || o.refundStatus }}</span>
              </div>
            </td>
            <td>
              <div v-if="o.trackingNo" class="muted">{{ o.trackingNo }}</div>
              <span v-else class="muted">—</span>
            </td>
            <td>
              <ElButton size="small" :loading="busyKey === 'open-' + o.id" :disabled="busy" @click="openOrder(o)">查看</ElButton>
            </td>
          </tr>
        </tbody>
        </table>
      </div>
      <div v-if="!orders.length && !busy" class="empty">暂无符合条件的订单</div>
      <div class="line ow-pager">
        <ElButton size="small" :disabled="busy || orderPage === 1" @click="goOrderPage(orderPage - 1)">上一页</ElButton>
        <span class="muted">第 {{ orderPage }} 页 · 每页 {{ orderSize }} 单</span>
        <ElButton size="small" :disabled="busy || orders.length < orderSize" @click="goOrderPage(orderPage + 1)">下一页</ElButton>
      </div>
    </section>

    <section v-if="orderDetail" ref="detailRef" class="panel card">
      <div class="line">
        <div>
          <h3>订单 {{ orderDetail.orderNo }}（#{{ orderDetail.id }}）</h3>
          <span class="muted">会员 {{ orderDetail.memberNickname || '—' }}（{{ orderDetail.memberPhone || ('#' + orderDetail.memberId) }}）· 下单于 {{ timeText(orderDetail.createdAt) }}</span>
        </div>
        <div class="ow-detail-head">
          <span class="badge" :class="'st-' + orderDetail.status">{{ orderStatusText[orderDetail.status] || orderDetail.status }}</span>
          <ElButton size="small" :loading="busyKey === 'refresh-detail'" :disabled="busy" @click="refreshDetail">刷新订单</ElButton>
        </div>
      </div>

      <p v-if="orderDetail.refund" class="ow-banner" :class="'rf-' + orderDetail.refund.status">
        <b>{{ refundStatusText[orderDetail.refund.status] || orderDetail.refund.status }}</b>
        <span>
          退款单 {{ orderDetail.refund.refundNo }} · ¥{{ money(orderDetail.refund.amount) }}
          · 发起方{{ orderDetail.refund.initiator === 'MEMBER' ? '会员' : '管理员' }}
          <template v-if="orderDetail.refund.reason"> · 原因：{{ orderDetail.refund.reason }}</template>
          <template v-if="orderDetail.refund.remark"> · 处理备注：{{ orderDetail.refund.remark }}</template>
        </span>
      </p>
      <p v-if="orderDetail.status === 'PAID' && !refundActive" class="ow-banner ow-banner-info">
        会员已支付，等待发货。填写物流单号并点击「确认发货」后，会员可在小程序查看物流并确认收货。
      </p>
      <p v-if="orderDetail.status === 'SHIPPED' && orderDetail.trackingNo" class="ow-banner ow-banner-info">
        已于 {{ timeText(orderDetail.shippedAt) }} 发货，物流单号 <b>{{ orderDetail.trackingNo }}</b>；等待会员确认收货。
      </p>

      <div class="ow-cols">
        <div>
          <h4>收货信息</h4>
          <template v-if="orderDetail.address">
            <div>{{ orderDetail.address.recipient }}　{{ orderDetail.address.phone }}</div>
            <div class="muted">{{ orderDetail.address.region }} {{ orderDetail.address.detail }}</div>
          </template>
          <div v-else class="muted">无地址快照</div>
        </div>
        <div>
          <h4>支付信息</h4>
          <template v-if="orderDetail.pay">
            <div>{{ channelText[orderDetail.pay.channel] || orderDetail.pay.channel }} · ¥{{ money(orderDetail.pay.amount) }} · {{ orderDetail.pay.status }}</div>
            <div class="muted">支付单 {{ orderDetail.pay.payNo }}<template v-if="orderDetail.pay.transactionNo"> · 微信单号 {{ orderDetail.pay.transactionNo }}</template></div>
            <div class="muted">{{ timeText(orderDetail.pay.createdAt) }}</div>
          </template>
          <div v-else class="muted">尚未发起支付</div>
        </div>
      </div>

      <div class="table-wrap">
        <table class="ow-items-table">
          <thead><tr><th>商品</th><th>类型 / 品相</th><th>单价</th><th>数量</th><th>小计</th></tr></thead>
        <tbody>
          <tr v-for="it in orderDetail.items" :key="it.productId + it.title">
            <td>
              <div class="ow-item-cell">
                <img v-if="it.image" :src="it.image + '?w=120'" alt="" class="ow-thumb" @error="hideImg" />
                <span>{{ it.title }}</span>
              </div>
            </td>
            <td>{{ it.type === 'BOOK' ? '图书' : '服装' }}<span v-if="it.grade" class="muted"> · {{ it.grade }}</span></td>
            <td>¥{{ money(it.unitPrice) }}</td>
            <td>{{ it.quantity }}</td>
            <td>¥{{ money(Number(it.unitPrice || 0) * it.quantity) }}</td>
          </tr>
        </tbody>
        </table>
      </div>
      <div class="ow-amounts">
        <span>商品金额 ¥{{ money(orderDetail.goodsAmount ?? orderDetail.totalAmount) }}</span>
        <span>运费 {{ Number(orderDetail.freight || 0) > 0 ? '¥' + money(orderDetail.freight) : '包邮' }}</span>
        <b>实付 ¥{{ money(orderDetail.totalAmount) }}</b>
      </div>

      <div class="ow-operate">
        <template v-if="canShip">
          <label class="ow-ship-label">物流单号
            <input
              v-model="trackingInput" class="ow-input ow-ship-input" maxlength="80"
              placeholder="例如：SF1234567890" :disabled="busy" @keyup.enter="ship"
            />
          </label>
          <ElButton color="#195744" :loading="busyKey === 'ship'" :disabled="busy" @click="ship">确认发货</ElButton>
        </template>
        <p v-else-if="orderDetail.status === 'PAID' && refundActive" class="muted">
          该订单存在退款申请或退款处理中，暂不能发货；请先在下方处理退款，或等待渠道退款结果。
        </p>

        <template v-if="refundApplied && isAdmin">
          <ElButton color="#195744" :disabled="busy" @click="askRefund('refund', orderDetail)">同意退款</ElButton>
          <ElButton :disabled="busy" @click="askRefund('rejectRefund', orderDetail)">驳回申请</ElButton>
        </template>
        <template v-else-if="canRefund">
          <ElButton type="danger" plain :disabled="busy" @click="askRefund('refund', orderDetail)">发起整单退款</ElButton>
          <span class="muted">未发货订单退款将取消订单并退回库存；已发货/已完成订单不自动退回库存。</span>
        </template>
        <template v-else-if="!isAdmin && ['PAID', 'SHIPPED', 'COMPLETED'].includes(orderDetail.status) && !refundActive && !refundApplied && (!orderDetail.refund || ['FAILED', 'REJECTED'].includes(orderDetail.refund.status))">
          <span class="muted">发起退款需管理员账号操作。</span>
        </template>
        <p v-else-if="orderDetail.refund && ['REQUESTED', 'PROCESSING'].includes(orderDetail.refund.status)" class="muted">
          退款渠道处理中，系统会通过回调或补偿任务自动更新结果，无需重复发起。
        </p>
      </div>
    </section>
  </template>

  <template v-else>
    <section class="panel card">
      <div class="line">
        <div>
          <h3>提现申请</h3>
          <p class="muted">会员提交提现时余额已扣减；管理员完成打款后点「确认已打款」，若无法打款则驳回并退回会员余额。</p>
        </div>
        <div class="ow-filters">
          <ElButton size="small" :type="withdrawFilter === 'REQUESTED' ? 'primary' : ''" :disabled="busy" @click="changeWithdrawFilter('REQUESTED')">待打款</ElButton>
          <ElButton size="small" :type="withdrawFilter === 'PAID' ? 'primary' : ''" :disabled="busy" @click="changeWithdrawFilter('PAID')">已打款</ElButton>
          <ElButton size="small" :type="withdrawFilter === 'REJECTED' ? 'primary' : ''" :disabled="busy" @click="changeWithdrawFilter('REJECTED')">已驳回</ElButton>
          <ElButton size="small" :type="withdrawFilter === '' ? 'primary' : ''" :disabled="busy" @click="changeWithdrawFilter('')">全部</ElButton>
        </div>
      </div>
      <div class="table-wrap">
        <table>
          <thead>
            <tr><th>申请单号 / 时间</th><th>会员</th><th>金额</th><th>收款方式与账号</th><th>状态</th><th>处理备注</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="w in withdraws" :key="w.id" :class="{ picked: selectedWithdrawId === w.id }">
            <td><b>{{ w.withdrawNo }}</b><div class="muted">#{{ w.id }} · {{ timeText(w.createdAt) }}</div></td>
            <td>{{ w.memberNickname || '—' }}<div class="muted">{{ w.memberPhone || ('会员 #' + w.memberId) }}</div></td>
            <td>¥{{ money(w.amount) }}</td>
            <td>{{ accountTypeText[w.accountType] || w.accountType }}<div class="muted">{{ w.accountInfo }}</div></td>
            <td><span class="badge" :class="'wd-' + w.status">{{ withdrawStatusText[w.status] || w.status }}</span></td>
            <td>
              <span v-if="w.remark">{{ w.remark }}</span>
              <span v-else class="muted">—</span>
              <div v-if="w.handledAt" class="muted">{{ timeText(w.handledAt) }}</div>
            </td>
            <td>
              <ElButton size="small" :disabled="busy" @click="openWithdraw(w)">{{ selectedWithdrawId === w.id ? '收起' : (w.status === 'REQUESTED' ? '查看/处理' : '查看') }}</ElButton>
            </td>
          </tr>
        </tbody>
        </table>
      </div>
      <div v-if="!withdraws.length && !busy" class="empty">该状态下暂无提现申请</div>
      <div class="line ow-pager">
        <ElButton size="small" :disabled="busy || withdrawPage === 1" @click="goWithdrawPage(withdrawPage - 1)">上一页</ElButton>
        <span class="muted">第 {{ withdrawPage }} 页 · 共 {{ withdrawTotal }} 笔</span>
        <ElButton size="small" :disabled="busy || withdrawPage * withdrawSize >= withdrawTotal" @click="goWithdrawPage(withdrawPage + 1)">下一页</ElButton>
      </div>
    </section>

    <section v-if="selectedWithdraw" class="panel card">
      <div class="line">
        <h3>提现单 {{ selectedWithdraw.withdrawNo }}（#{{ selectedWithdraw.id }}）</h3>
        <span class="badge" :class="'wd-' + selectedWithdraw.status">{{ withdrawStatusText[selectedWithdraw.status] || selectedWithdraw.status }}</span>
      </div>
      <div class="ow-facts">
        <span>会员：{{ selectedWithdraw.memberNickname || '—' }}（{{ selectedWithdraw.memberPhone || ('#' + selectedWithdraw.memberId) }}）</span>
        <span>提现金额：<b>¥{{ money(selectedWithdraw.amount) }}</b></span>
        <span>收款方式：{{ accountTypeText[selectedWithdraw.accountType] || selectedWithdraw.accountType }}</span>
        <span>收款账号：<b>{{ selectedWithdraw.accountInfo }}</b></span>
        <span>申请时间：{{ timeText(selectedWithdraw.createdAt) }}</span>
        <span v-if="selectedWithdraw.handledAt">处理时间：{{ timeText(selectedWithdraw.handledAt) }}</span>
        <span v-if="selectedWithdraw.remark">处理备注：{{ selectedWithdraw.remark }}</span>
      </div>
      <div v-if="selectedWithdraw.status === 'REQUESTED'" class="ow-operate">
        <template v-if="isAdmin">
          <ElButton color="#195744" :disabled="busy" @click="askWithdraw('withdrawApprove', selectedWithdraw)">确认已打款</ElButton>
          <ElButton type="danger" plain :disabled="busy" @click="askWithdraw('withdrawReject', selectedWithdraw)">驳回并退回余额</ElButton>
          <span class="muted">请先在微信/支付宝/银行完成转账，再点击「确认已打款」。</span>
        </template>
        <span v-else class="muted">提现审核需管理员账号操作。</span>
      </div>
      <p v-else-if="selectedWithdraw.status === 'PAID'" class="muted">该申请已打款完成。</p>
      <p v-else class="muted">该申请已驳回，金额已退回会员余额。</p>
    </section>
  </template>

  <div v-if="confirmState" class="ow-overlay" role="dialog" aria-modal="true" @click.self="confirmState = null">
    <section>
      <h3>{{ confirmState.title }}</h3>
      <p class="ow-confirm-body">{{ confirmState.body }}</p>
      <label v-if="confirmState.remarkLabel" class="ow-remark-label">
        {{ confirmState.remarkLabel }}
        <input
          v-model="confirmRemark" class="ow-input ow-input-wide" maxlength="200"
          :placeholder="confirmState.remarkPlaceholder || ''" :disabled="busy"
        />
      </label>
      <div class="line">
        <ElButton :disabled="busy" @click="confirmState = null">取消</ElButton>
        <ElButton color="#195744" :loading="busyKey === 'confirm'" :disabled="busy" @click="submitConfirm">确认</ElButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.ow-toast {
  position: fixed; top: 18px; right: 22px; z-index: 60; max-width: min(540px, calc(100vw - 44px));
  display: flex; align-items: flex-start; gap: 12px; padding: 12px 14px 12px 16px;
  background: #e5f3e6; color: #14533d; border: 1px solid #bfdcc7; border-radius: 12px;
  box-shadow: 0 10px 28px rgba(18, 52, 38, .16); font-size: 13.5px; line-height: 1.5;
}
.ow-toast.err { background: #fbe9e4; color: #8f2a18; border-color: #efbfb4; }
.ow-toast button { flex: none; border: 0; background: transparent; color: inherit; font-size: 18px; line-height: 1; cursor: pointer; padding: 0 2px; opacity: .7; }
.ow-toast button:hover { opacity: 1; }
.panel { border-radius: 16px; padding: 14px 20px; background: #fff; }
.table-wrap { overflow-x: auto; }
.card { padding: 18px 22px; margin-bottom: 18px; border-radius: 16px; }
.card h3 { margin: 6px 0 8px; font-size: 16px; }
.card h4 { margin: 10px 0 6px; font-size: 14px; }
.line { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin: 10px 0; }
.ow-tabs { display: flex; align-items: center; gap: 6px; }
.ow-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.ow-filters { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ow-input, .ow-select {
  padding: 7px 10px; border: 1px solid #d5ddd4; border-radius: 8px; font: 13.5px/1.5 inherit;
  background: #fbfcf9; color: inherit; transition: border-color .15s, box-shadow .15s;
}
.ow-input { min-width: 200px; }
.ow-select { min-width: 110px; }
.ow-input:focus, .ow-select:focus { outline: none; border-color: #2f6f57; box-shadow: 0 0 0 3px rgba(47, 111, 87, .14); }
.ow-input:disabled, .ow-select:disabled { background: #f1f3ef; color: #8b958e; }
.ow-input-wide { display: block; width: 100%; min-width: 0; margin-top: 6px; box-sizing: border-box; }
.ow-ship-input { min-width: 240px; }
table { width: 100%; border-collapse: collapse; text-align: left; min-width: 720px; }
.ow-items-table { min-width: 560px; }
td, th { padding: 10px 8px; border-bottom: 1px solid #eef0ec; overflow-wrap: anywhere; font-size: 13.5px; vertical-align: top; }
th { font-size: 12.5px; color: #68786f; font-weight: 600; white-space: nowrap; }
tr.picked { background: #eef6ef; }
.empty { color: #806446; margin: 14px 0; }
.muted { color: #68786f; font-size: 12.5px; overflow-wrap: anywhere; }
.badge { display: inline-block; padding: 2px 9px; border-radius: 12px; font-size: 12px; background: #eef1ec; color: #44554c; white-space: nowrap; }
.badge.st-PAID { background: #fff4d9; color: #8a6414; }
.badge.st-SHIPPED { background: #e6effa; color: #24548a; }
.badge.st-COMPLETED { background: #e5f3e6; color: #176d48; }
.badge.st-CANCELLED, .badge.st-CLOSING { background: #eef1ec; color: #68786f; }
.badge.rf-APPLIED { background: #fdebd3; color: #8a4b0a; }
.badge.rf-PROCESSING, .badge.rf-REQUESTED { background: #e6effa; color: #24548a; }
.badge.rf-SUCCESS { background: #e5f3e6; color: #176d48; }
.badge.rf-FAILED, .badge.rf-REJECTED { background: #fbe9e4; color: #8f2a18; }
.badge.wd-REQUESTED { background: #fdebd3; color: #8a4b0a; }
.badge.wd-PAID { background: #e5f3e6; color: #176d48; }
.badge.wd-REJECTED { background: #fbe9e4; color: #8f2a18; }
.ow-item-cell { display: flex; align-items: center; gap: 8px; min-width: 0; }
.ow-thumb { width: 38px; height: 38px; object-fit: cover; border-radius: 8px; border: 1px solid #e3e8e0; flex: none; }
.ow-refund-tag { margin-top: 4px; }
.ow-pager { justify-content: center; margin-top: 12px; }
.ow-detail-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ow-banner {
  display: flex; flex-direction: column; gap: 2px; margin: 8px 0 12px; padding: 10px 14px;
  border-radius: 10px; font-size: 13px; line-height: 1.55; background: #f4f7f2; color: #44554c; overflow-wrap: anywhere;
}
.ow-banner.rf-APPLIED { background: #fdf3e4; color: #7a4708; }
.ow-banner.rf-SUCCESS { background: #e9f5ec; color: #14533d; }
.ow-banner.rf-FAILED, .ow-banner.rf-REJECTED { background: #fbe9e4; color: #8f2a18; }
.ow-banner-info { background: #eef4fb; color: #24466d; }
.ow-cols { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; margin: 12px 0; font-size: 13.5px; }
.ow-items-table { margin-top: 6px; }
.ow-amounts { display: flex; justify-content: flex-end; gap: 18px; flex-wrap: wrap; margin-top: 10px; font-size: 13px; color: #44554c; }
.ow-amounts b { color: #a33322; }
.ow-operate { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-top: 14px; padding-top: 14px; border-top: 1px dashed #dce3da; }
.ow-operate .muted { flex-basis: 100%; margin: 0; }
.ow-ship-label { display: flex; align-items: center; gap: 8px; font-size: 13px; color: #44554c; }
.ow-facts { display: flex; flex-wrap: wrap; gap: 8px 22px; padding: 10px 14px; margin: 8px 0 12px; background: #f4f7f2; border-radius: 10px; font-size: 13px; color: #44554c; }
.ow-overlay { position: fixed; inset: 0; background: rgba(13, 38, 29, .45); display: grid; place-items: center; z-index: 70; padding: 20px; }
.ow-overlay section { border-radius: 18px; max-width: 480px; width: 100%; padding: 24px; background: #fff; box-shadow: 0 24px 60px rgba(13, 38, 29, .28); overflow-wrap: anywhere; }
.ow-overlay h3 { margin: 0 0 10px; font-size: 17px; }
.ow-confirm-body { margin: 0 0 12px; font-size: 13.5px; line-height: 1.65; color: #44554c; }
.ow-remark-label { display: block; font-size: 12.5px; color: #5b6b62; margin-bottom: 6px; }
.ow-overlay .line { justify-content: flex-end; margin-top: 16px; }
@media (max-width: 960px) {
  .card { padding: 16px 14px; }
  td, th { padding: 8px 5px; font-size: 13px; }
  .ow-ship-input { min-width: 180px; }
}
@media (max-width: 720px) { .ow-cols { grid-template-columns: 1fr; } }
</style>
