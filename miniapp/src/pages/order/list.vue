<template>
  <view class="pages-order-list">
    <!-- 状态筛选 -->
    <view class="tabs-wrap">
      <scroll-view scroll-x class="tabs" :show-scrollbar="false">
        <view
          v-for="t in tabs"
          :key="t.value"
          :class="['tab', active === t.value ? 'on' : '']"
          @click="switchTab(t.value)"
        >{{ t.label }}</view>
      </scroll-view>
    </view>

    <view class="wrap list-body">
      <!-- 骨架 -->
      <template v-if="loading">
        <view v-for="n in 3" :key="n" class="card sk-order">
          <view class="sk sk-line" style="width: 40%; margin: 0 0 24rpx" />
          <view class="sk-row">
            <view class="sk" style="width: 112rpx; height: 112rpx; border-radius: 16rpx" />
            <view style="flex: 1">
              <view class="sk sk-line" style="margin: 0 0 14rpx" />
              <view class="sk sk-line short" style="margin: 0" />
            </view>
          </view>
        </view>
      </template>

      <!-- 未登录 -->
      <view v-else-if="!logged" class="empty">
        <view class="empty-circle">单</view>
        <view class="empty-title">登录后查看订单</view>
        <view class="empty-action" @click="goMine">去登录</view>
      </view>

      <!-- 空 -->
      <view v-else-if="!orders.length" class="empty">
        <view class="empty-circle">单</view>
        <view class="empty-title">暂无相关订单</view>
        <view class="empty-sub">去首页看看有没有喜欢的好物</view>
        <view class="empty-action" @click="goHome">去逛逛</view>
      </view>

      <!-- 订单卡片 -->
      <template v-else>
        <view v-for="o in orders" :key="o.id" class="card order-card" @click="open(o)">
          <view class="order-top">
            <text class="order-no">订单 {{ o.orderNo }}</text>
            <text class="order-status" :class="'st-' + o.status">{{ orderStatusLabel(o.status) }}</text>
          </view>

          <view class="order-body">
            <view class="order-thumbs" v-if="o.items && o.items.length">
              <view v-for="(it, idx) in o.items.slice(0, 3)" :key="idx" class="o-thumb">
                <GoodsCover compact :src="it.image" :type="it.type" :title="it.title" :seed="o.id + '-' + idx" />
              </view>
            </view>
            <view v-else class="order-thumb-ph">拾</view>

            <view class="order-summary">
              <view class="order-title" v-if="o.items && o.items.length">
                {{ o.items[0].title }}{{ (o.items.length > 1 || o.items[0].quantity > 1) ? ' 等' : '' }}
              </view>
              <view class="order-title" v-else>订单金额</view>
              <view class="order-metarow">
                <text class="order-meta">{{ formatShortTime(o.createdAt) }}</text>
                <text v-if="countdownOf(o)" class="o-countdown">{{ countdownOf(o) === '已超时' ? '支付已超时' : '支付剩余 ' + countdownOf(o) }}</text>
              </view>
            </view>

            <view class="order-amount"><text class="unit">¥</text>{{ o.totalAmount }}</view>
          </view>

          <view class="order-foot">
            <text class="order-count">共 {{ o.itemCount || (o.items || []).reduce((s, i) => s + i.quantity, 0) || 1 }} 件</text>
            <view class="order-actions">
              <text class="btn ghost" @click.stop="open(o)">查看详情</text>
              <text v-if="o.status === 'CREATED'" class="btn primary" @click.stop="open(o)">去支付</text>
              <text v-if="o.status === 'SHIPPED'" class="btn primary" @click.stop="open(o)">确认收货</text>
              <text v-if="o.status === 'COMPLETED'" class="btn primary" @click.stop="goReview(o)">评价晒单</text>
            </view>
          </view>
        </view>

        <!-- 游标分页：以当前列表最后一条 id 作为 cursor 继续加载，避免深 offset 扫描 -->
        <view class="more" @click="loadMore">{{ loadingMore ? '加载中…' : hasMore ? '点击加载更多' : '— 没有更多了 —' }}</view>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onHide, onLoad, onPullDownRefresh, onReachBottom, onShow, onUnload } from '@dcloudio/uni-app'
import GoodsCover from '../../components/GoodsCover.vue'
import { request, notify, session } from '../../request'
import { countdownText, formatShortTime, orderStatusLabel, parseDate } from '../../utils'

type OrderItem = { title: string; image?: string | null; type?: string; quantity: number }
type Order = {
  id: string
  orderNo: string
  status: string
  totalAmount: string
  createdAt: string
  expiresAt?: string | null
  items?: OrderItem[]
  itemCount?: number
}

const tabs = [
  { label: '全部', value: '' },
  { label: '待支付', value: 'CREATED' },
  { label: '待发货', value: 'PAID' },
  { label: '待收货', value: 'SHIPPED' },
  { label: '已完成', value: 'COMPLETED' },
  { label: '已取消', value: 'CANCELLED' }
]
const PAGE_SIZE = 20
const orders = ref<Order[]>([])
const active = ref('')
const loading = ref(true)
const loadingMore = ref(false)
const hasMore = ref(false)
const logged = ref(!!session())
let cursor: string | null = null
let seq = 0
const now = ref(Date.now())
let tickTimer: ReturnType<typeof setInterval> | undefined
let expireReloaded = false

onLoad((options) => {
  const st = options?.status ? String(options.status) : ''
  if (tabs.some(t => t.value === st)) active.value = st
})
onShow(() => { expireReloaded = false; load() })
onHide(stopTick)
onUnload(stopTick)
onReachBottom(() => { if (hasMore.value && !loading.value) loadMore() })
onPullDownRefresh(async () => {
  await load()
  uni.stopPullDownRefresh()
})

function countdownOf(o: Order) {
  if (o.status !== 'CREATED') return ''
  const end = parseDate(o.expiresAt)?.getTime()
  if (!end) return ''
  const ms = end - now.value
  return ms > 0 ? countdownText(ms) : '已超时'
}
function stopTick() {
  if (tickTimer) { clearInterval(tickTimer); tickTimer = undefined }
}
function syncTick() {
  const hasPending = orders.value.some(o => o.status === 'CREATED' && !!parseDate(o.expiresAt))
  if (!hasPending) { stopTick(); return }
  if (tickTimer) return
  tickTimer = setInterval(() => {
    now.value = Date.now()
    if (expireReloaded) return
    const expired = orders.value.some(o => o.status === 'CREATED' && countdownOf(o) === '已超时')
    if (expired) {
      // 服务端定时关单稍有延迟，超时后重新拉取一次列表状态
      expireReloaded = true
      stopTick()
      setTimeout(() => { load() }, 1500)
    }
  }, 1000)
}

function buildQuery(): string {
  const parts = ['size=' + PAGE_SIZE]
  if (active.value) parts.push('status=' + active.value)
  return '?' + parts.join('&')
}

async function load() {
  logged.value = !!session()
  if (!logged.value) { orders.value = []; loading.value = false; hasMore.value = false; return }
  const current = ++seq
  loading.value = true
  cursor = null
  try {
    const list = await request<Order[]>('/api/order' + buildQuery())
    if (current !== seq) return
    orders.value = list || []
    hasMore.value = orders.value.length >= PAGE_SIZE
    if (orders.value.length) cursor = orders.value[orders.value.length - 1].id
    now.value = Date.now()
    syncTick()
  } catch (e) {
    if (current !== seq) return
    if (!session()) logged.value = false
    else notify(e)
  } finally {
    if (current === seq) loading.value = false
  }
}

async function loadMore() {
  if (loading.value || loadingMore.value || !hasMore.value || !cursor) return
  loadingMore.value = true
  try {
    const list = await request<Order[]>('/api/order' + buildQuery() + '&page=1&cursor=' + encodeURIComponent(cursor))
    orders.value = orders.value.concat(list || [])
    hasMore.value = (list || []).length >= PAGE_SIZE
    if (list && list.length) cursor = list[list.length - 1].id
  } catch (e) { notify(e) } finally { loadingMore.value = false }
}

function switchTab(v: string) {
  if (active.value === v) return
  active.value = v
  load()
}
function open(o: Order) { uni.navigateTo({ url: '/pages/order/detail?id=' + o.id }) }
function goReview(o: Order) { uni.navigateTo({ url: '/pages/review/create?id=' + o.id }) }
function goHome() { uni.switchTab({ url: '/pages/index' }) }
function goMine() { uni.switchTab({ url: '/pages/mine' }) }
</script>

<style scoped>
.pages-order-list { min-height: 100vh; }
.tabs-wrap {
  position: sticky;
  top: 0;
  z-index: 10;
  background: var(--bg);
  padding: 16rpx 0 4rpx;
}
.tabs { white-space: nowrap; padding: 0 28rpx; }
.tab {
  display: inline-block;
  padding: 12rpx 30rpx;
  margin-right: 12rpx;
  border-radius: 999rpx;
  background: var(--card);
  color: var(--text-2);
  font-size: 26rpx;
  box-shadow: var(--shadow);
}
.tab.on { background: var(--brand-deep); color: #FFFFFF; font-weight: 600; }

.list-body { padding-top: 20rpx; }
.sk-order { padding: 28rpx; }
.sk-row { display: flex; gap: 18rpx; align-items: center; }

.order-card { padding: 26rpx 26rpx 20rpx; }
.order-top { display: flex; align-items: center; justify-content: space-between; padding-bottom: 20rpx; border-bottom: 1rpx solid var(--line); }
.order-no { min-width: 0; margin-right: 12rpx; overflow-wrap: anywhere; font-size: 22rpx; color: var(--text-3); }
.order-status { flex-shrink: 0; font-size: 25rpx; font-weight: 600; color: var(--accent); }
.order-status.st-PAID, .order-status.st-SHIPPED { color: var(--brand); }
.order-status.st-COMPLETED { color: var(--text-2); }
.order-status.st-CANCELLED, .order-status.st-CLOSING { color: var(--text-3); }

.order-body { display: flex; align-items: center; gap: 18rpx; padding: 22rpx 0 18rpx; }
.order-thumbs { display: flex; gap: 10rpx; flex-shrink: 0; }
.o-thumb { width: 112rpx; height: 112rpx; border-radius: 16rpx; overflow: hidden; background: #EAE5D8; }
.o-thumb + .o-thumb { margin-left: -28rpx; border: 4rpx solid var(--card); box-sizing: border-box; width: 100rpx; height: 100rpx; }
.order-thumb-ph {
  width: 112rpx;
  height: 112rpx;
  border-radius: 16rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-family: "Songti SC", serif;
  font-size: 44rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.order-summary { flex: 1; min-width: 0; }
.order-title {
  font-size: 27rpx;
  font-weight: 600;
  color: var(--text);
  line-height: 1.42;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
}
.order-metarow { display: flex; align-items: center; flex-wrap: wrap; gap: 12rpx; margin-top: 10rpx; }
.order-meta { font-size: 22rpx; color: var(--text-3); }
.o-countdown { font-size: 22rpx; color: var(--accent); font-weight: 600; font-variant-numeric: tabular-nums; }
.order-amount { flex-shrink: 0; font-size: 32rpx; font-weight: 700; color: var(--text); }
.order-amount .unit { font-size: 22rpx; margin-right: 2rpx; color: var(--accent); }
.order-amount { color: var(--accent); }

.order-foot { display: flex; align-items: center; justify-content: space-between; padding-top: 18rpx; border-top: 1rpx solid var(--line); }
.order-count { font-size: 23rpx; color: var(--text-3); }
.order-actions { display: flex; gap: 16rpx; }
.btn { padding: 10rpx 28rpx; border-radius: 999rpx; font-size: 24rpx; }
.btn.ghost { border: 1rpx solid var(--line); color: var(--text-2); background: var(--card); }
.btn.primary { background: var(--brand-deep); color: #FFFFFF; font-weight: 600; }

.more { text-align: center; color: var(--text-3); font-size: 23rpx; padding: 20rpx 0 50rpx; }
</style>
