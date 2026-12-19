<template>
  <view class="order-detail">
    <!-- 骨架 -->
    <view v-if="loading" class="wrap">
      <view class="sk" style="height: 190rpx; border-radius: 24rpx; margin-bottom: 24rpx" />
      <view class="sk" style="height: 320rpx; border-radius: 24rpx; margin-bottom: 24rpx" />
      <view class="sk" style="height: 180rpx; border-radius: 24rpx" />
    </view>

    <template v-else-if="order">
      <!-- 状态头 -->
      <view class="status-hero" :class="'hero-' + order.status">
        <view class="status-title">{{ orderStatusLabel(order.status) }}</view>
        <view class="status-hint">{{ orderStatusHint(order.status) }}</view>
        <view v-if="countdown" class="pay-countdown">
          <text class="pc-label">支付剩余时间</text>
          <text class="pc-time">{{ countdown }}</text>
        </view>
        <view class="steps" v-if="showSteps">
          <view v-for="(s, i) in steps" :key="s" class="step">
            <view :class="['step-dot', i <= activeStep ? 'on' : '']">{{ i < activeStep ? '✓' : i + 1 }}</view>
            <text :class="['step-label', i <= activeStep ? 'on' : '']">{{ s }}</text>
            <view v-if="i < steps.length - 1" :class="['step-line', i < activeStep ? 'on' : '']" />
          </view>
        </view>
      </view>

      <view class="wrap body">
        <!-- 退款进度 -->
        <view v-if="order.refund" class="card refund-card" :class="'rf-' + order.refund.status">
          <view class="refund-head">
            <text class="label" style="margin-bottom: 0">退款进度</text>
            <text class="refund-status">{{ refundStatusLabel(order.refund.status) }}</text>
          </view>
          <view class="refund-row"><text class="refund-k">退款金额</text><text class="refund-v">¥{{ order.refund.amount }}</text></view>
          <view v-if="order.refund.reason" class="refund-note">申请原因：{{ order.refund.reason }}</view>
          <view v-if="order.refund.status === 'APPLIED'" class="refund-note">已提交申请，等待商家审核；审核通过后按原支付方式退回。</view>
          <view v-else-if="order.refund.status === 'REQUESTED' || order.refund.status === 'PROCESSING'" class="refund-note">退款处理中，请耐心等待。</view>
          <view v-else-if="order.refund.status === 'SUCCESS'" class="refund-note">{{ order.payChannel === 'BALANCE' ? '已退回您的账户余额，可在「余额」中查看。' : '已原路退回微信支付。' }}</view>
          <view v-else-if="order.refund.status === 'REJECTED'" class="refund-note">驳回原因：{{ order.refund.remark || '商家未通过本次退款申请，可联系商家后重新申请。' }}</view>
          <view v-else-if="order.refund.status === 'FAILED'" class="refund-note">退款未成功，请联系客服处理。</view>
        </view>

        <!-- 商品清单 -->
        <view class="card">
          <view class="label">商品清单</view>
          <view v-for="it in order.items" :key="it.id" class="line">
            <view class="line-thumb">
              <GoodsCover compact :src="it.image" :type="it.type" :title="it.title" :seed="it.id" />
            </view>
            <view class="line-info">
              <view class="nm">{{ it.title }}</view>
              <view class="line-meta"><text class="pill">{{ it.type === 'BOOK' ? '图书' : '服装' }}</text><text class="qty">×{{ it.quantity }}</text></view>
            </view>
            <view class="pr">¥{{ it.unitPrice }}</view>
          </view>
          <view class="amounts">
            <view class="arow"><text>商品金额</text><text>¥{{ order.goodsAmount }}</text></view>
            <view class="arow"><text>运费</text><text>{{ Number(order.freight) > 0 ? '¥' + order.freight : '包邮' }}</text></view>
            <view class="arow total"><text>实付金额</text><text class="money">¥{{ order.totalAmount }}</text></view>
          </view>
        </view>

        <!-- 收货信息 -->
        <view class="card" v-if="order.address">
          <view class="label">收货信息</view>
          <view class="addr-name">{{ order.address.recipient }}　{{ order.address.phone }}</view>
          <view class="addr-detail">{{ order.address.region }} {{ order.address.detail }}</view>
        </view>

        <!-- 物流信息 -->
        <view class="card" v-if="order.trackingNo || order.status === 'SHIPPED' || order.status === 'COMPLETED'">
          <view class="label">物流信息</view>
          <template v-if="order.trackingNo">
            <!-- 已发货时间轴节点：墨绿圆点 + 竖线，下挂公司/单号与轨迹按钮 -->
            <view class="tl">
              <view class="tl-rail"><view class="tl-dot" /><view class="tl-line" /></view>
              <view class="tl-body">
                <view class="tl-head">
                  <text class="tl-title">已发货</text>
                  <text v-if="order.shippedAt" class="tl-time">{{ formatTime(order.shippedAt) }}</text>
                </view>
                <view class="row">
                  <text class="k">快递公司</text>
                  <text class="v">{{ expressInfo(order.trackingNo).name }}</text>
                </view>
                <view class="row">
                  <text class="k">物流单号</text>
                  <view class="v-copy"><text class="v">{{ order.trackingNo }}</text><text class="copy" @click="copy(order.trackingNo, '单号已复制')">复制</text></view>
                </view>
                <button class="btn tl-btn" @click="viewTracking">查看物流轨迹</button>
              </view>
            </view>
          </template>
          <view v-else class="muted-note">商家已发货，物流单号更新中。</view>
        </view>

        <!-- 订单信息 -->
        <view class="card">
          <view class="label">订单信息</view>
          <view class="row">
            <text class="k">订单编号</text>
            <view class="v-copy"><text class="v">{{ order.orderNo }}</text><text class="copy" @click="copy(order.orderNo)">复制</text></view>
          </view>
          <view class="row"><text class="k">下单时间</text><text class="v">{{ formatTime(order.createdAt) }}</text></view>
          <view class="row"><text class="k">订单状态</text><text class="v">{{ orderStatusLabel(order.status) }}</text></view>
          <view v-if="order.payChannel" class="row"><text class="k">支付方式</text><text class="v">{{ order.payChannel === 'BALANCE' ? '账户余额' : '微信支付' }}</text></view>
        </view>

        <view v-if="hasActions" class="bar-placeholder" />
        <!-- 操作栏 -->
        <view v-if="hasActions" class="action-bar">
          <template v-if="order.status === 'CREATED'">
            <template v-if="canUseBalance">
              <button class="btn ghost compact" :disabled="busy" @click="cancel">取消订单</button>
              <button class="btn primary compact" :loading="busy" :disabled="busy" @click="payWithBalance">余额支付</button>
              <button class="btn ghost compact" :loading="busy" :disabled="busy" @click="pay">微信支付</button>
            </template>
            <template v-else>
              <button class="btn ghost" :disabled="busy" @click="cancel">取消订单</button>
              <button class="btn primary" :loading="busy" :disabled="busy" @click="pay">去支付</button>
            </template>
          </template>
          <template v-else-if="order.status === 'SHIPPED'">
            <button v-if="canApplyRefund" class="btn ghost" :disabled="busy" @click="applyRefund">申请退款</button>
            <button class="btn primary" :loading="busy" :disabled="busy" @click="confirm">确认收货</button>
          </template>
          <template v-else-if="order.status === 'COMPLETED'">
            <button class="btn ghost" open-type="contact">联系客服</button>
            <button v-if="canApplyRefund" class="btn ghost" :disabled="busy" @click="applyRefund">申请退款</button>
            <button class="btn primary" @click="goReview">评价晒单</button>
          </template>
          <button v-else-if="canApplyRefund" class="btn ghost wide" :disabled="busy" @click="applyRefund">申请退款</button>
        </view>
      </view>
    </template>

    <view v-else class="wrap">
      <view class="empty">
        <view class="empty-circle">单</view>
        <view class="empty-title">订单不存在或已失效</view>
        <view class="empty-sub">请返回订单列表重试</view>
        <view class="empty-action" @click="goOrders">回到订单列表</view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import GoodsCover from '../../components/GoodsCover.vue'
import { request, notify, clearPublicCache } from '../../request'
import { subscribe } from '../../subscribe'
import { countdownText, formatTime, orderStatusHint, orderStatusLabel, parseDate } from '../../utils'

type Item = { id: string; productId?: string; type?: string; title: string; image?: string | null; unitPrice: string; quantity: number }
type Refund = {
  refundNo: string; amount: string; status: string; reason?: string | null; remark?: string | null
  initiator?: string | null; createdAt?: string | null
}
type Order = {
  id: string
  orderNo: string
  status: string
  goodsAmount: string
  freight: string
  totalAmount: string
  createdAt: string
  expiresAt?: string | null
  trackingNo?: string | null
  shippedAt?: string | null
  payChannel?: string | null
  refund?: Refund | null
  address?: { recipient: string; phone: string; region: string; detail: string }
  items: Item[]
}

const steps = ['提交订单', '完成支付', '商家发货', '确认收货']
const order = ref<Order>()
const balance = ref('0')
const busy = ref(false)
const loading = ref(true)
let orderId = ''
let loadedOnce = false
let refreshing = false
const now = ref(Date.now())
let tickTimer: ReturnType<typeof setInterval> | undefined
let expireRetryTimer: ReturnType<typeof setTimeout> | undefined
let expireRetries = 0

const expireAt = computed(() => parseDate(order.value?.expiresAt)?.getTime())
const remainMs = computed(() => (expireAt.value ? expireAt.value - now.value : 0))
const countdown = computed(() => {
  if (order.value?.status !== 'CREATED' || !expireAt.value) return ''
  return remainMs.value > 0 ? countdownText(remainMs.value) : '已超时'
})

function stopTick() {
  if (tickTimer) { clearInterval(tickTimer); tickTimer = undefined }
  if (expireRetryTimer) { clearTimeout(expireRetryTimer); expireRetryTimer = undefined }
}
function scheduleExpireRefresh() {
  // 服务端超时关单任务约 30 秒一轮，到期后低频刷新订单状态（最多约 12 次）
  if (expireRetryTimer || expireRetries >= 12) return
  expireRetryTimer = setTimeout(async () => {
    expireRetryTimer = undefined
    expireRetries++
    try { await reload() } catch { /* 下次页面展示时重新拉取 */ }
  }, 2500)
}
function startTick() {
  stopTick()
  tickTimer = setInterval(() => {
    now.value = Date.now()
    if (order.value?.status === 'CREATED' && expireAt.value && remainMs.value <= 0) {
      scheduleExpireRefresh()
    }
  }, 1000)
}

onLoad(async (options) => {
  if (!options?.id) { loading.value = false; return }
  orderId = String(options.id)
  await reload(true)
  loadedOnce = true
})
onShow(() => {
  if (!loadedOnce || !orderId || refreshing) return
  // 从其他页面或后台返回时静默刷新订单状态（如运营已发货、支付回调已入账）。
  refreshing = true
  void reload().catch(() => { /* 保留当前内容，下次展示再刷新 */ }).finally(() => { refreshing = false })
})
onUnload(stopTick)

const showSteps = computed(() => {
  const st = order.value?.status
  return !!st && st !== 'CANCELLED' && st !== 'CLOSING'
})
const activeStep = computed(() => {
  const st = order.value?.status
  if (st === 'CREATED') return 0
  if (st === 'PAID') return 1
  if (st === 'SHIPPED') return 2
  if (st === 'COMPLETED') return 3
  return 0
})
const canUseBalance = computed(() => {
  const o = order.value
  if (!o || o.status !== 'CREATED') return false
  const bal = Number(balance.value)
  const total = Number(o.totalAmount)
  return Number.isFinite(bal) && Number.isFinite(total) && bal >= total && total > 0
})
const canApplyRefund = computed(() => {
  const o = order.value
  if (!o || !['PAID', 'SHIPPED', 'COMPLETED'].includes(o.status)) return false
  const st = o.refund?.status
  return !st || st === 'REJECTED' || st === 'FAILED'
})
const hasActions = computed(() => {
  const st = order.value?.status
  return st === 'CREATED' || st === 'SHIPPED' || st === 'COMPLETED' || !!canApplyRefund.value
})
function refundStatusLabel(status: string) {
  return ({
    APPLIED: '待商家审核', REQUESTED: '退款处理中', PROCESSING: '退款处理中', SUCCESS: '已退款',
    REJECTED: '申请被驳回', FAILED: '退款失败'
  } as Record<string, string>)[status] || status
}

async function reload(first = false) {
  if (!orderId) return
  if (first) loading.value = true
  try {
    order.value = await request<Order>('/api/order/' + orderId)
    if (order.value?.status === 'CREATED') {
      now.value = Date.now()
      startTick()
      try {
        const b = await request<{ balance: string | number }>('/api/recycle/balance')
        balance.value = String(b.balance ?? '0')
      } catch { /* 余额读取失败不影响订单展示，按余额不足处理 */ }
    } else {
      expireRetries = 0
      stopTick()
    }
  } catch (e) {
    if (first) notify(e)
    else throw e
  } finally {
    if (first) loading.value = false
  }
}

function copy(text: string, toast?: string) {
  uni.setClipboardData({
    data: text,
    success: () => {
      // 未指定文案时依赖系统默认提示；指定则以自定义提示覆盖
      if (toast) uni.showToast({ title: toast, icon: 'none' })
    }
  })
}

/**
 * 根据物流单号前缀识别快递公司（纯前端规则映射，仅作展示提示）。
 * 规则：SF 开头→顺丰速运；75/76 开头 12 位数字→申通/中通段号，无法区分时归中通快递；
 * YT 开头→圆通速递；ZTO 或 7 开头→中通快递；JD 开头→京东物流；
 * E 开头且位数较长（含 EMS 前缀）→中国邮政 EMS；9 开头 13 位数字→韵达/邮政段号，归邮政快递包裹；
 * 其余无法识别的统称"快递公司"。code 为微信物流助手的快递公司编码（deliveryId）。
 */
function expressInfo(no?: string | null): { name: string; code: string } {
  const s = (no || '').trim().toUpperCase()
  if (s.startsWith('SF')) return { name: '顺丰速运', code: 'SF' }
  if (/^(75|76)\d{10}$/.test(s)) return { name: '中通快递', code: 'ZTO' }
  if (s.startsWith('YT')) return { name: '圆通速递', code: 'YTO' }
  if (s.startsWith('ZTO') || s.startsWith('7')) return { name: '中通快递', code: 'ZTO' }
  if (s.startsWith('JD')) return { name: '京东物流', code: 'JD' }
  if (s.startsWith('E') && s.length >= 10) return { name: '中国邮政 EMS', code: 'EMS' }
  if (/^9\d{12}$/.test(s)) return { name: '邮政快递包裹', code: 'YZPY' }
  return { name: '快递公司', code: '' }
}

/**
 * 查看物流轨迹：微信物流助手标准能力（openBusinessView logisticDetail）。
 * 生产环境接入微信物流助手并由服务端下发真实 deliveryId/waybillToken 后自动生效；
 * 本地未接入或低版本基础库无此 API 时，弹窗引导用户复制单号去官方渠道查询。
 */
function viewTracking() {
  const no = order.value?.trackingNo
  if (!no) return
  // 兜底提示：轨迹能力未就绪时的引导文案
  const fallback = () => {
    uni.showModal({
      title: '查看物流',
      content: '物流轨迹查询即将开放，可复制单号在快递官方渠道查询，或联系在线客服',
      confirmText: '知道了',
      showCancel: false
    })
  }
  try {
    const openBusinessView = (uni as any).openBusinessView
    // 低版本基础库无此 API，直接走兜底提示
    if (typeof openBusinessView !== 'function') { fallback(); return }
    openBusinessView({
      businessType: 'logisticDetail',
      // waybill_token 需生产环境由物流助手下发，本地必然 fail 并走兜底提示
      query: `delivery_id=${expressInfo(no).code}&waybill_token=${no}`,
      success: () => {},
      fail: fallback
    })
  } catch { fallback() }
}

function goOrders() { uni.redirectTo({ url: '/pages/order/list' }) }
function goReview() { if (order.value) uni.navigateTo({ url: '/pages/review/create?id=' + order.value.id }) }

async function pay() {
  if (!order.value || busy.value) return
  busy.value = true
  try {
    const res = await request<{ orderId: string; payNo: string; mock: boolean; prepay?: Record<string, string> }>(
      '/api/order/' + order.value.id + '/pay', 'POST')
    if (res.mock) {
      // mock 模式（本地/测试）：直接触发模拟支付成功回调。
      const result = await request<{ paid: boolean }>('/api/pay/notify', 'POST', {
        payNo: res.payNo, success: true, transactionNo: 'mock-txn-' + res.payNo
      })
      clearPublicCache()
      if (!result.paid) {
        await reload()
        throw new Error('订单已取消，请查看退款进度')
      }
      uni.showToast({ title: '支付成功', icon: 'success' })
      setTimeout(() => reload(), 600)
    } else {
      // 真实模式（微信支付 V3 JSAPI）：用后端签名的调起参数唤起微信支付，再轮询支付结果等待微信异步回调入账。
      const p = res.prepay || {}
      await new Promise<void>((resolve, reject) => {
        uni.requestPayment({
          provider: 'wxpay',
          timeStamp: p.timeStamp,
          nonceStr: p.nonceStr,
          package: p.package,
          signType: p.signType || 'RSA',
          paySign: p.paySign,
          success: () => resolve(),
          fail: (err: any) => {
            const msg = String(err?.errMsg || '')
            reject(new Error(msg.includes('cancel') ? '已取消支付' : '支付失败，请稍后重试'))
          }
        } as any)
      })
      await waitPaid()
      clearPublicCache()
      uni.showToast({ title: '支付成功', icon: 'success' })
      await reload()
    }
  } catch (e) { notify(e) } finally { busy.value = false }
}

async function payWithBalance() {
  if (!order.value || busy.value) return
  const r = await uni.showModal({
    title: '余额支付',
    content: `将使用账户余额支付 ¥${Number(order.value.totalAmount).toFixed(2)}，确认后立即从余额扣除。`
  })
  if (!r.confirm) return
  busy.value = true
  try {
    await request('/api/order/' + order.value.id + '/pay-balance', 'POST')
    clearPublicCache()
    uni.showToast({ title: '支付成功', icon: 'success' })
    await reload()
  } catch (e) { notify(e) } finally { busy.value = false }
}

async function applyRefund() {
  if (!order.value || busy.value) return
  subscribe(['refundResult'])
  const r: any = await uni.showModal({
    title: '申请退款',
    editable: true,
    placeholderText: '请填写退款原因（选填）',
    confirmText: '提交申请',
    content: ''
  } as any)
  if (!r?.confirm) return
  busy.value = true
  try {
    const reason = String((r as any).content || '').trim()
    await request('/api/order/' + order.value.id + '/refund-apply', 'POST', { reason: reason || null })
    clearPublicCache()
    uni.showToast({ title: '已提交退款申请', icon: 'success' })
    await reload()
  } catch (e) { notify(e) } finally { busy.value = false }
}

/** 微信支付成功后由渠道异步回调更新订单，客户端轮询订单支付状态（最多约 12 秒，间隔 1.5 秒）。 */
async function waitPaid() {
  for (let i = 0; i < 8; i++) {
    if (!order.value) return
    const st = await request<{ paid: boolean; orderStatus: string }>('/api/order/' + order.value.id + '/pay-status')
    if (st.paid) return
    if (st.orderStatus === 'CANCELLED') {
      await reload()
      throw new Error('订单已取消，请查看退款进度')
    }
    if (i < 7) await new Promise((resolve) => setTimeout(resolve, 1500))
  }
  throw new Error('支付结果确认中，请稍后在订单详情查看')
}

async function cancel() {
  if (!order.value || busy.value) return
  const r = await uni.showModal({ title: '取消订单', content: '确认取消该订单吗？' })
  if (!r.confirm) return
  busy.value = true
  try {
    await request('/api/order/' + order.value.id + '/cancel', 'POST')
    clearPublicCache()
    await reload()
  } catch (e) {
    // 渠道查单可能刚确认支付成功，重新加载以移除已失效的支付和取消按钮。
    await reload().catch(() => {})
    notify(e)
  } finally { busy.value = false }
}

async function confirm() {
  if (!order.value || busy.value) return
  const r = await uni.showModal({ title: '确认收货', content: '确认已收到商品且无误吗？' })
  if (!r.confirm) return
  busy.value = true
  try {
    await request('/api/order/' + order.value.id + '/confirm', 'POST')
    clearPublicCache()
    uni.showToast({ title: '已确认收货', icon: 'success' })
    await reload()
  } catch (e) { notify(e) } finally { busy.value = false }
}
</script>

<style scoped>
.order-detail { min-height: 100vh; }

.status-hero {
  padding: 44rpx 40rpx 34rpx;
  background: linear-gradient(135deg, #244A3F 0%, #3B6657 100%);
  color: #FBF7EC;
}
.status-hero.hero-CANCELLED, .status-hero.hero-CLOSING { background: linear-gradient(135deg, #5A564D 0%, #7C776B 100%); }
.status-hero.hero-COMPLETED { background: linear-gradient(135deg, #2F5B4E 0%, #517C6D 100%); }
.status-title { font-size: 42rpx; font-weight: 700; letter-spacing: 2rpx; }
.status-hint { margin-top: 10rpx; font-size: 24rpx; opacity: 0.82; }
.pay-countdown {
  display: inline-flex;
  align-items: center;
  gap: 14rpx;
  margin-top: 20rpx;
  padding: 10rpx 26rpx;
  border-radius: 999rpx;
  background: rgba(251, 247, 236, 0.18);
}
.pc-label { font-size: 23rpx; opacity: 0.9; }
.pc-time { font-size: 30rpx; font-weight: 700; letter-spacing: 2rpx; font-variant-numeric: tabular-nums; }

.steps { display: flex; margin-top: 36rpx; }
.step { flex: 1; display: flex; flex-direction: column; align-items: center; position: relative; }
.step-dot {
  width: 40rpx;
  height: 40rpx;
  line-height: 40rpx;
  text-align: center;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.2);
  color: rgba(255, 255, 255, 0.7);
  font-size: 20rpx;
  font-weight: 600;
  position: relative;
  z-index: 1;
}
.step-dot.on { background: #FBF7EC; color: var(--brand-deep); }
.step-label { margin-top: 10rpx; font-size: 20rpx; color: rgba(255, 255, 255, 0.62); }
.step-label.on { color: #FBF7EC; }
.step-line {
  position: absolute;
  top: 19rpx;
  left: 50%;
  width: 100%;
  height: 2rpx;
  background: rgba(255, 255, 255, 0.22);
  z-index: 0;
}
.step-line.on { background: rgba(251, 247, 236, 0.8); }

.body { padding-top: 24rpx; }
.label { font-size: 29rpx; font-weight: 700; color: var(--text); margin-bottom: 16rpx; }

.line { display: flex; align-items: center; gap: 18rpx; padding: 18rpx 0; border-bottom: 1rpx solid var(--line); }
.line-thumb { width: 112rpx; height: 112rpx; border-radius: 16rpx; overflow: hidden; flex-shrink: 0; background: #EAE5D8; }
.line-info { flex: 1; min-width: 0; }
.nm {
  font-size: 27rpx;
  font-weight: 600;
  color: var(--text);
  line-height: 1.4;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
}
.line-meta { display: flex; align-items: center; gap: 12rpx; margin-top: 10rpx; }
.qty { font-size: 24rpx; color: var(--text-3); }
.pr { font-size: 27rpx; font-weight: 700; color: var(--accent); }

.amounts { padding-top: 16rpx; }
.arow { display: flex; justify-content: space-between; padding: 9rpx 0; font-size: 26rpx; color: var(--text-2); }
.arow.total { margin-top: 8rpx; padding-top: 18rpx; border-top: 1rpx solid var(--line); color: var(--text); font-weight: 600; }
.money { font-size: 38rpx; font-weight: 700; color: var(--accent); }

.addr-name { font-size: 29rpx; font-weight: 600; color: var(--text); }
.addr-detail { margin-top: 10rpx; font-size: 26rpx; color: var(--text-2); line-height: 1.65; }

.row { display: flex; justify-content: space-between; align-items: center; padding: 13rpx 0; font-size: 26rpx; }
.row .k { color: var(--text-2); flex-shrink: 0; }
.row .v { color: var(--text); word-break: break-all; text-align: right; }
.v-copy { display: flex; align-items: center; gap: 14rpx; min-width: 0; margin-left: 16rpx; }
.v-copy .v { min-width: 0; font-size: 22rpx; }
.v-copy .copy { flex-shrink: 0; white-space: nowrap; }
.copy { font-size: 22rpx; padding: 4rpx 16rpx; border-radius: 999rpx; background: var(--brand-soft); color: var(--brand); }

.btn {
  height: 80rpx;
  line-height: 80rpx;
  margin: 0;
  padding: 0 40rpx;
  font-size: 28rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.btn.ghost { flex: 1; background: var(--card); color: var(--text-2); box-shadow: var(--shadow); }
.btn.primary { flex: 2; background: var(--brand-deep); color: #FFFFFF; }
.btn.wide { flex: 1; background: var(--brand-deep); color: #FFFFFF; }
.btn.ghost.wide { background: var(--card); color: var(--text-2); box-shadow: var(--shadow); }
.btn.compact { flex: 1; padding: 0 20rpx; font-size: 26rpx; }
.btn[disabled] { opacity: 0.5; }

.refund-card { border-left: 8rpx solid #d9a441; }
.refund-card.rf-SUCCESS { border-left-color: #2f8060; }
.refund-card.rf-REJECTED, .refund-card.rf-FAILED { border-left-color: #c0563f; }
.refund-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10rpx; }
.refund-status { font-size: 28rpx; font-weight: 700; color: var(--brand-deep); }
.refund-row { display: flex; justify-content: space-between; font-size: 26rpx; color: var(--text-2); padding: 4rpx 0; }
.refund-v { color: var(--accent); font-weight: 700; }
.refund-note { margin-top: 8rpx; font-size: 24rpx; line-height: 1.6; color: var(--text-3); overflow-wrap: anywhere; }
.muted-note { font-size: 25rpx; color: var(--text-3); line-height: 1.6; }

/* 物流信息：墨绿圆点 + 竖线时间轴 */
.tl { display: flex; gap: 22rpx; }
.tl-rail { display: flex; flex-direction: column; align-items: center; flex-shrink: 0; }
.tl-dot { width: 16rpx; height: 16rpx; border-radius: 50%; background: var(--brand); margin-top: 10rpx; }
.tl-line { flex: 1; width: 3rpx; margin-top: 10rpx; background: var(--line); }
.tl-body { flex: 1; min-width: 0; }
.tl-head { display: flex; align-items: baseline; gap: 14rpx; padding: 2rpx 0; }
.tl-title { font-size: 29rpx; font-weight: 700; color: var(--brand-deep); }
.tl-time { font-size: 23rpx; color: var(--text-3); }
.tl-btn { margin-top: 16rpx; width: 100%; background: var(--brand-soft); color: var(--brand-deep); }
</style>
