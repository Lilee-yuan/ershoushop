<template>
  <view class="recycle-detail">
    <view v-if="loading" class="wrap">
      <view class="sk" style="height: 210rpx; border-radius: 24rpx; margin-bottom: 24rpx" />
      <view class="sk" style="height: 220rpx; border-radius: 24rpx" />
    </view>

    <template v-else-if="order">
      <view class="status-hero" :class="'hero-' + order.status">
        <view class="status-title">{{ statusName(order.status) }}</view>
        <view class="status-sub">{{ channelName(order.channel) }} · 订单号 {{ order.orderNo }}</view>
        <view class="steps" v-if="showSteps">
          <view v-for="(s, i) in stepNames" :key="s" class="step">
            <view :class="['step-dot', i <= activeStep ? 'on' : '']">{{ i < activeStep ? '✓' : i + 1 }}</view>
            <text :class="['step-label', i <= activeStep ? 'on' : '']">{{ s }}</text>
          </view>
        </view>
      </view>

      <view class="wrap body">
        <view class="summary">
          <view class="sum-item">
            <text class="sum-label">物品件数</text>
            <text class="sum-val">{{ order.items.length }} 件</text>
          </view>
          <view class="sum-item">
            <text class="sum-label">预估合计</text>
            <text class="sum-val accent">¥{{ money(estimateTotal) }}</text>
          </view>
          <view class="sum-item">
            <text class="sum-label">成交合计</text>
            <text class="sum-val brand">{{ dealTotal > 0 ? '¥' + money(dealTotal) : '待质检' }}</text>
          </view>
        </view>
        <view v-if="order.status === 'PRICED'" class="quote-tip">
          质检已完成，请核对每件的质检品相、瑕疵说明与成交价后，选择确认接受或拒绝报价；拒绝后回收单终止、物品退回。
        </view>

        <view class="list-label">回收物品（{{ order.items.length }}）</view>
        <view class="card item-card" v-for="it in order.items" :key="it.id">
          <view class="item-top">
            <text class="pill" :class="{ accent: it.itemType !== 'BOOK' }">{{ it.itemType === 'BOOK' ? '图书' : '服装' }}</text>
            <text class="inspect" v-if="it.inspectionResult" :class="it.inspectionResult === 'PASS' ? 'pass' : 'fail'">
              {{ it.inspectionResult === 'PASS' ? '质检通过' : '质检不通过' }}
            </text>
            <text class="inspect pending" v-else>待质检</text>
          </view>
          <view v-if="it.itemType === 'BOOK'">
            <view class="t">{{ it.title || ('ISBN ' + it.isbn) }}</view>
            <view class="sub" v-if="it.author">作者：{{ it.author }} · ISBN {{ it.isbn }}</view>
          </view>
          <view v-else>
            <view class="t">{{ it.categoryName }}<text v-if="it.brand" class="brand"> · {{ it.brand }}</text></view>
            <view class="sub" v-if="it.clothingDesc">{{ it.clothingDesc }}</view>
          </view>
          <view v-if="itemImageList(it).length" class="item-photos">
            <image
              v-for="(img, idx) in itemImageList(it)" :key="img" class="item-photo"
              :src="img" mode="aspectFill" @click="previewItem(it, idx)"
            />
          </view>
          <view v-if="it.selfCondition" class="sub">自查记录：{{ conditionTextByType(it.itemType, it.selfCondition) }}</view>
          <view v-if="it.qcCondition" class="sub">质检记录：{{ conditionTextByType(it.itemType, it.qcCondition) }}</view>
          <view class="grade-line">
            <text class="grade-chip">自查 {{ gradeName(it.selfGrade) }}<text v-if="it.selfConditionScore != null"> · {{ it.selfConditionScore }} 分</text></text>
            <text v-if="it.actualGrade" class="grade-chip actual">质检 {{ gradeName(it.actualGrade) }}<text v-if="it.qcConditionScore != null"> · {{ it.qcConditionScore }} 分</text></text>
          </view>
          <view v-if="it.actualGrade && it.selfGrade && it.actualGrade !== it.selfGrade" class="sub diff">
            质检品相与自查不一致，已按质检清单重新计算成交价；请核对后确认接受或拒绝。
          </view>
          <view v-if="it.flawDesc" class="sub flaw">瑕疵说明：{{ it.flawDesc }}</view>
          <view class="price-row">
            <view class="price-item">
              <text class="label">预估价</text>
              <text class="price">¥{{ money(it.estimatePrice) }}</text>
            </view>
            <view class="price-item" v-if="it.dealPrice != null && it.dealPrice !== ''">
              <text class="label">质检成交价</text>
              <text class="price deal">¥{{ money(it.dealPrice) }}</text>
            </view>
          </view>
        </view>

        <view v-if="order.status === 'PRICED'" class="bar-placeholder" />
        <view v-if="order.status === 'PRICED'" class="action-bar">
          <button class="btn reject" :disabled="busy" @click="confirm(false)">拒绝报价</button>
          <button class="btn accept" :loading="busy" :disabled="busy" @click="confirm(true)">确认接受报价</button>
        </view>
      </view>
    </template>

    <view v-else class="wrap">
      <view class="empty">
        <view class="empty-circle">收</view>
        <view class="empty-title">回收单不存在</view>
        <view class="empty-action" @click="goList">返回回收列表</view>
      </view>
    </view>
  </view>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { request, notify, assetUrl } from '../../request'
import { gradeName } from '../../utils'
import { conditionTextByType } from '../../book-condition'

type Detail = { id: number; orderNo: string; channel: string; status: string; items: any[] }
const stepNames = ['提交', '取件', '质检', '报价', '结算']
const order = ref<Detail>()
const loading = ref(true)
const busy = ref(false)
let orderId = ''

function money(v: unknown) {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(2) : '0.00'
}
const estimateTotal = computed(() =>
  (order.value?.items || []).reduce((sum: number, it: any) => sum + Number(it.estimatePrice || 0), 0))
const dealTotal = computed(() =>
  (order.value?.items || []).reduce((sum: number, it: any) => sum + Number(it.dealPrice || 0), 0))
function itemImageList(it: any): string[] {
  if (!it?.images) return []
  try {
    const arr = typeof it.images === 'string' ? JSON.parse(it.images) : it.images
    return Array.isArray(arr) ? arr.map((x: any) => assetUrl(String(x))).filter(Boolean) : []
  } catch { return [] }
}
function previewItem(it: any, idx: number) {
  const urls = itemImageList(it)
  if (!urls.length) return
  uni.previewImage({ urls, current: urls[idx] })
}

function statusName(s: string) {
  return ({
    SUBMITTED: '已提交', COLLECTED: '已取件', QUALITY_CHECKING: '质检中', PRICED: '待确认报价',
    USER_CONFIRMED: '已确认报价', USER_REJECTED: '已拒绝报价', SETTLED: '已结算'
  } as Record<string, string>)[s] || s
}
function channelName(c: string) { return c === 'HOME' ? '上门取件' : '快递寄卖' }

const showSteps = computed(() => {
  const st = order.value?.status
  return !!st && st !== 'USER_REJECTED'
})
const activeStep = computed(() => {
  const st = order.value?.status
  if (st === 'SUBMITTED') return 0
  if (st === 'COLLECTED') return 1
  if (st === 'QUALITY_CHECKING') return 2
  if (st === 'PRICED') return 3
  if (st === 'USER_CONFIRMED') return 3
  if (st === 'SETTLED') return 4
  return 0
})

onLoad(async (q) => {
  orderId = String(q?.id || '')
  try {
    order.value = await request<Detail>('/api/recycle/order/' + orderId)
  } catch (e) { notify(e) } finally { loading.value = false }
})

async function confirm(accept: boolean) {
  if (!order.value || busy.value) return
  const r = await uni.showModal({
    title: accept ? '确认接受报价' : '拒绝报价',
    content: accept ? '确认后将按报价结算至余额' : '拒绝后回收单将终止，物品退回'
  })
  if (!r.confirm) return
  busy.value = true
  try {
    await request('/api/recycle/order/' + order.value.id + (accept ? '/confirm-accept' : '/confirm-reject'), 'POST')
    uni.showToast({ title: accept ? '已确认' : '已拒绝', icon: 'success' })
    order.value = await request<Detail>('/api/recycle/order/' + order.value.id)
  } catch (e) { notify(e) } finally { busy.value = false }
}
function goList() { uni.redirectTo({ url: '/pages/recycle/list' }) }
</script>
<style scoped>
.status-hero {
  padding: 44rpx 40rpx 34rpx;
  background: linear-gradient(135deg, #244A3F 0%, #3B6657 100%);
  color: #FBF7EC;
}
.status-hero.hero-USER_REJECTED { background: linear-gradient(135deg, #5A564D 0%, #7C776B 100%); }
.status-title { font-size: 42rpx; font-weight: 700; letter-spacing: 2rpx; }
.status-sub { margin-top: 10rpx; font-size: 23rpx; opacity: 0.82; }
.steps { display: flex; margin-top: 34rpx; }
.step { flex: 1; display: flex; flex-direction: column; align-items: center; }
.step-dot {
  width: 38rpx;
  height: 38rpx;
  line-height: 38rpx;
  text-align: center;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.2);
  color: rgba(255, 255, 255, 0.7);
  font-size: 19rpx;
  font-weight: 600;
}
.step-dot.on { background: #FBF7EC; color: var(--brand-deep); }
.step-label { margin-top: 8rpx; font-size: 20rpx; color: rgba(255, 255, 255, 0.62); }
.step-label.on { color: #FBF7EC; }

.body { padding-top: 24rpx; }
.summary {
  display: flex;
  gap: 12rpx;
  margin-bottom: 20rpx;
  padding: 22rpx 18rpx;
  border-radius: 20rpx;
  background: var(--card);
  box-shadow: var(--shadow);
}
.sum-item { flex: 1; display: flex; flex-direction: column; align-items: center; gap: 6rpx; }
.sum-label { font-size: 21rpx; color: var(--text-3); }
.sum-val { font-size: 28rpx; font-weight: 700; color: var(--text); }
.sum-val.accent { color: var(--accent); }
.sum-val.brand { color: var(--brand); }
.quote-tip {
  margin-bottom: 20rpx;
  padding: 18rpx 20rpx;
  border-radius: 16rpx;
  background: var(--accent-soft);
  color: #8A4E27;
  font-size: 22rpx;
  line-height: 1.6;
}
.list-label { font-size: 28rpx; font-weight: 700; color: var(--text); margin: 4rpx 4rpx 18rpx; }
.item-card { padding: 26rpx 28rpx; }
.item-top { display: flex; align-items: center; gap: 14rpx; margin-bottom: 14rpx; }
.inspect { font-size: 22rpx; }
.inspect.pass { color: var(--brand); }
.inspect.fail { color: var(--accent); }
.inspect.pending { color: var(--text-3); }
.t { font-size: 29rpx; font-weight: 600; color: var(--text); }
.brand { font-weight: 400; color: var(--text-2); }
.sub { color: var(--text-2); font-size: 24rpx; margin-top: 8rpx; line-height: 1.6; }
.flaw { color: var(--accent); background: var(--accent-soft, #F7EAE1); padding: 10rpx 16rpx; border-radius: 12rpx; }
.diff { color: #8A4E27; background: var(--accent-soft, #F7EAE1); padding: 10rpx 16rpx; border-radius: 12rpx; }
.grade-line { display: flex; flex-wrap: wrap; gap: 10rpx; margin-top: 14rpx; }
.grade-chip {
  padding: 5rpx 16rpx;
  border-radius: 999rpx;
  background: var(--bg);
  color: var(--text-2);
  font-size: 21rpx;
}
.grade-chip.actual { background: var(--brand-soft); color: var(--brand); font-weight: 600; }
.item-photos { display: flex; flex-wrap: wrap; gap: 12rpx; margin-top: 14rpx; }
.item-photo { width: 140rpx; height: 140rpx; border-radius: 14rpx; background: var(--bg); }
.price-row { display: flex; gap: 48rpx; margin-top: 20rpx; padding-top: 18rpx; border-top: 1rpx solid var(--line); }
.price-item { display: flex; align-items: baseline; gap: 10rpx; }
.label { font-size: 22rpx; color: var(--text-2); }
.price { font-size: 32rpx; font-weight: 700; color: var(--accent); }
.price.deal { color: var(--brand); }

.btn { flex: 1; height: 80rpx; line-height: 80rpx; margin: 0; font-size: 28rpx; font-weight: 600; border-radius: 999rpx; }
.btn.accept { flex: 2; background: var(--brand-deep); color: #FFFFFF; }
.btn.reject { background: var(--card); color: var(--accent); box-shadow: var(--shadow); }
.btn[disabled] { opacity: 0.5; }
</style>
