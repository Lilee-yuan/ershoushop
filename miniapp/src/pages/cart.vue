<template>
  <view class="wrap cart-page">
    <!-- 骨架 -->
    <view v-if="loading">
      <view v-for="n in 3" :key="n" class="card sk-item">
        <view class="sk sk-box" />
        <view class="sk-info">
          <view class="sk sk-line" style="margin: 0 0 16rpx" />
          <view class="sk sk-line short" style="margin: 0 0 24rpx" />
          <view class="sk" style="width: 120rpx; height: 32rpx" />
        </view>
      </view>
    </view>

    <!-- 未登录 -->
    <view v-else-if="!logged" class="empty">
      <view class="empty-circle">袋</view>
      <view class="empty-title">登录后查看购物车</view>
      <view class="empty-sub">把喜欢的旧物先收进来</view>
      <view class="empty-action" @click="goMine">去登录</view>
    </view>

    <!-- 空购物车 -->
    <view v-else-if="!items.length" class="empty">
      <view class="empty-circle">空</view>
      <view class="empty-title">购物车还是空的</view>
      <view class="empty-sub">去首页逛逛，遇到喜欢的先加购</view>
      <view class="empty-action" @click="goHome">去逛逛</view>
    </view>

    <template v-else>
      <view class="cart-head">
        <view class="select-all" @click="toggleAll">
          <view :class="['box', allSelected ? 'on' : '', !sellableCount ? 'disabled' : '']">
            <text v-if="allSelected">✓</text>
          </view>
          <text class="select-label">全选</text>
        </view>
        <text class="hint">共 {{ totalQty }} 件 · 已选 {{ selectedCount }} 件</text>
      </view>

      <view v-if="hasSoldOut" class="soldout-tip">
        <text>有 {{ soldOutCount }} 件商品已售罄，不参与结算</text>
        <text class="tool-link" @click="removeSoldOut">清除失效</text>
      </view>
      <view v-if="selectedCount" class="bulk-row">
        <text class="bulk-link" @click="removeSelected">删除所选（{{ selectedCount }}）</text>
      </view>

      <view
        v-for="it in items"
        :key="it.id"
        class="card item"
        :class="{ 'is-soldout': it.soldOut }"
      >
        <view class="check" @click="toggle(it)">
          <view :class="['box', it.selected && !it.soldOut ? 'on' : '']">
            <text v-if="it.selected && !it.soldOut">✓</text>
          </view>
        </view>

        <view class="thumb" @click="gotoDetail(it)">
          <GoodsCover compact :src="it.image" :type="it.type" :title="it.title" :seed="it.id" />
          <view v-if="it.soldOut" class="thumb-mask">已售罄</view>
        </view>

        <view class="info">
          <view class="name" @click="gotoDetail(it)">{{ it.title }}</view>
          <view class="meta">
            <text class="pill" :class="{ accent: it.type !== 'BOOK' }">{{ typeLabel(it.type) }}</text>
          </view>
          <view class="row-bottom">
            <view class="price"><text class="price-symbol">¥</text><text class="price-num">{{ it.price }}</text></view>
            <view v-if="it.type === 'BOOK'" class="stepper">
              <text class="step" @click="dec(it)">−</text>
              <text class="num">{{ it.quantity }}</text>
              <text class="step" @click="inc(it)">＋</text>
            </view>
            <text v-else class="single">×1</text>
          </view>
        </view>

        <text class="del" @click="remove(it)">删除</text>
      </view>

      <view class="bar-placeholder" />
      <view class="action-bar cart-bar">
        <view class="sum">
          <view class="sum-line">
            <text class="sum-label">合计</text>
            <text class="sum-amount">¥{{ summary.goodsAmount || '0.00' }}</text>
          </view>
          <view class="sum-sub">{{ summary.freight && Number(summary.freight) > 0 ? '另需运费 ¥' + summary.freight : '已享包邮' }}</view>
        </view>
        <button class="settle" :loading="busy" :disabled="!canSettle || busy" @click="settle">
          去结算{{ selectedCount ? '(' + selectedCount + ')' : '' }}
        </button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow, onUnload } from '@dcloudio/uni-app'
import GoodsCover from '../components/GoodsCover.vue'
import { request, notify, session } from '../request'

type Item = {
  id: string
  productId: string
  type: string
  skuId?: string
  title: string
  image?: string | null
  price: string
  quantity: number
  selected: boolean
  soldOut: boolean
}
type Summary = { itemCount: number; goodsAmount: string; freight: string; totalAmount: string }

const items = ref<Item[]>([])
const summary = ref<Summary>({ itemCount: 0, goodsAmount: '0.00', freight: '0', totalAmount: '0.00' })
const loading = ref(true)
const logged = ref(!!session())
const busy = ref(false)
let loadedOnce = false
let summaryTimer: ReturnType<typeof setTimeout> | undefined
let summarySeq = 0

// 同一购物车条目的修改按顺序合并发送：请求进行中再次点击只标记 dirty，完成后用最新数量/勾选再发一次。
type SyncState = { dirty: boolean; epoch: number }
const syncing = new Map<string, SyncState>()
const activeSyncs = new Set<Promise<void>>()
let syncEpoch = 0

onShow(() => { void load() })
onUnload(() => { if (summaryTimer) clearTimeout(summaryTimer) })

async function load() {
  syncEpoch++
  syncing.clear()
  if (summaryTimer) { clearTimeout(summaryTimer); summaryTimer = undefined }
  logged.value = !!session()
  if (!logged.value) { items.value = []; loading.value = false; return }
  if (!loadedOnce) loading.value = true
  try {
    const [list, sum] = await Promise.all([
      request<Item[]>('/api/cart'),
      request<Summary>('/api/cart/summary')
    ])
    items.value = list || []
    summary.value = sum
    loadedOnce = true
  } catch (e) {
    if (!session()) { logged.value = false; items.value = [] }
    else notify(e)
  } finally {
    loading.value = false
  }
}

const totalQty = computed(() => items.value.reduce((s, i) => s + i.quantity, 0))
const sellable = computed(() => items.value.filter(i => !i.soldOut))
const sellableCount = computed(() => sellable.value.length)
const selectedCount = computed(() => sellable.value.filter(i => i.selected).length)
const allSelected = computed(() => sellableCount.value > 0 && selectedCount.value === sellableCount.value)
const hasSoldOut = computed(() => items.value.some(i => i.soldOut))
const soldOutCount = computed(() => items.value.filter(i => i.soldOut).length)
const canSettle = computed(() => selectedCount.value > 0)

function queueSync(it: Item) {
  const state = syncing.get(it.id)
  if (state) { state.dirty = true; return }
  const next: SyncState = { dirty: false, epoch: syncEpoch }
  syncing.set(it.id, next)
  const task = syncLoop(it, next).finally(() => { activeSyncs.delete(task) })
  activeSyncs.add(task)
}

async function syncLoop(it: Item, state: SyncState) {
  try {
    while (state.epoch === syncEpoch && items.value.some(x => x.id === it.id)) {
      state.dirty = false
      const payload = { quantity: it.quantity, selected: it.selected }
      await request('/api/cart/' + it.id, 'PUT', payload)
      if (state.epoch !== syncEpoch) return
      if (!state.dirty) break
    }
  } catch (e) {
    if (state.epoch === syncEpoch) {
      notify(e)
      await load()
    }
    return
  } finally {
    if (syncing.get(it.id) === state) syncing.delete(it.id)
  }
}

/** 等待所有进行中的数量/勾选更新落库后再做批量操作或跳转结算。 */
async function waitForSyncIdle() {
  while (activeSyncs.size) await Promise.allSettled([...activeSyncs])
}

async function toggleAll() {
  const targets = sellable.value
  if (!targets.length || busy.value) return
  const next = !allSelected.value
  targets.forEach(it => { it.selected = next })
  applyOptimisticSummary()
  busy.value = true
  try {
    await waitForSyncIdle()
    await request('/api/cart/selection', 'PUT', { ids: targets.map(it => Number(it.id)), selected: next })
  } catch (e) {
    notify(e)
    await load()
  } finally { busy.value = false }
}

async function batchRemove(targets: Item[], title: string, content: string) {
  if (!targets.length || busy.value) return
  busy.value = true
  try {
    const r = await uni.showModal({ title, content })
    if (!r.confirm) return
    await waitForSyncIdle()
    await request('/api/cart/batch-remove', 'POST', { ids: targets.map(t => Number(t.id)) })
    const ids = new Set(targets.map(t => t.id))
    items.value = items.value.filter(i => !ids.has(i.id))
    applyOptimisticSummary()
    uni.showToast({ title: '已删除', icon: 'success' })
  } catch (e) {
    notify(e)
    await load()
  } finally { busy.value = false }
}
function removeSelected() {
  const targets = sellable.value.filter(i => i.selected)
  return batchRemove(targets, '删除所选商品', `确认从购物车删除选中的 ${targets.length} 件商品吗？`)
}
function removeSoldOut() {
  const targets = items.value.filter(i => i.soldOut)
  return batchRemove(targets, '清除失效商品', `确认清除 ${targets.length} 件已售罄商品吗？`)
}

function typeLabel(type: string) { return type === 'BOOK' ? '二手图书' : '服装 · 孤品' }

function localGoodsAmount() {
  return items.value
    .filter(i => i.selected && !i.soldOut)
    .reduce((s, i) => s + Number(i.price) * i.quantity, 0)
    .toFixed(2)
}

function applyOptimisticSummary() {
  summarySeq++
  summary.value = { ...summary.value, goodsAmount: localGoodsAmount() }
  if (summaryTimer) clearTimeout(summaryTimer)
  summaryTimer = setTimeout(() => {
    summaryTimer = undefined
    void refreshSummary()
  }, 500)
}

async function refreshSummary() {
  const seq = summarySeq
  try {
    const sum = await request<Summary>('/api/cart/summary')
    if (seq === summarySeq) summary.value = sum
  } catch { /* 汇总失败不阻断操作 */ }
}

function toggle(it: Item) {
  if (it.soldOut) { notify(new Error('该商品已售罄，请移除后再结算')); return }
  if (busy.value) return
  it.selected = !it.selected
  applyOptimisticSummary()
  queueSync(it)
}

function updateQty(it: Item, next: number) {
  if (next < 1 || busy.value) return
  it.quantity = next
  applyOptimisticSummary()
  queueSync(it)
}
function inc(it: Item) { updateQty(it, it.quantity + 1) }
function dec(it: Item) { if (it.quantity > 1) updateQty(it, it.quantity - 1) }

async function remove(it: Item) {
  if (busy.value) return
  const res = await uni.showModal({ title: '移除商品', content: '确认从购物车移除该商品吗？' })
  if (!res.confirm) return
  busy.value = true
  try {
    await waitForSyncIdle()
    await request('/api/cart/' + it.id, 'DELETE')
    items.value = items.value.filter(x => x.id !== it.id)
    applyOptimisticSummary()
  } catch (e) {
    notify(e)
    await load()
  } finally { busy.value = false }
}

async function settle() {
  if (!canSettle.value) { notify(new Error('请先勾选要结算的商品')); return }
  if (busy.value) return
  busy.value = true
  try {
    await waitForSyncIdle()
    if (!session()) { logged.value = false; busy.value = false; return }
    if (!items.value.some(i => i.selected && !i.soldOut)) {
      notify(new Error('请先勾选要结算的商品'))
      busy.value = false
      return
    }
    uni.navigateTo({
      url: '/pages/order/confirm',
      fail: () => { busy.value = false }
    })
    setTimeout(() => { busy.value = false }, 600)
  } catch {
    busy.value = false
  }
}

function gotoDetail(it: Item) { uni.navigateTo({ url: '/pages/goods/detail?id=' + it.productId }) }
function goHome() { uni.switchTab({ url: '/pages/index' }) }
function goMine() { uni.switchTab({ url: '/pages/mine' }) }
</script>

<style scoped>
.cart-head { display: flex; align-items: center; justify-content: space-between; padding: 8rpx 6rpx 20rpx; }
.select-all { display: flex; align-items: center; gap: 10rpx; padding: 4rpx 8rpx 4rpx 0; }
.box.disabled { opacity: 0.4; }
.select-label { font-size: 27rpx; font-weight: 600; color: var(--text); }
.count { font-size: 30rpx; font-weight: 700; color: var(--text); }
.hint { font-size: 22rpx; color: var(--text-3); }
.soldout-tip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16rpx;
  margin: 0 0 18rpx;
  padding: 16rpx 22rpx;
  border-radius: 16rpx;
  background: var(--accent-soft);
  color: #7A4A2A;
  font-size: 23rpx;
}
.tool-link { flex-shrink: 0; color: var(--accent); font-weight: 600; }
.bulk-row { display: flex; justify-content: flex-end; padding: 0 6rpx 16rpx; }
.bulk-link { font-size: 23rpx; color: var(--accent); padding: 4rpx 0 4rpx 16rpx; }

.sk-item { display: flex; gap: 20rpx; }
.sk-box { width: 170rpx; height: 170rpx; border-radius: 20rpx; flex-shrink: 0; }
.sk-info { flex: 1; padding-top: 8rpx; }

.item { display: flex; align-items: stretch; gap: 16rpx; padding: 22rpx 20rpx 22rpx 16rpx; position: relative; }
.item.is-soldout .thumb, .item.is-soldout .info { opacity: 0.6; }
.check { display: flex; align-items: center; padding: 0 4rpx; }
.box {
  width: 42rpx;
  height: 42rpx;
  border-radius: 50%;
  border: 2rpx solid #D9D4C6;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24rpx;
  color: #FFFFFF;
  background: #FFFFFF;
}
.box.on { background: var(--brand-deep); border-color: var(--brand-deep); }
.thumb { position: relative; width: 170rpx; height: 170rpx; border-radius: 20rpx; overflow: hidden; flex-shrink: 0; background: #EAE5D8; }
.thumb-mask {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background: rgba(28, 26, 22, 0.45);
  color: #FFFFFF;
  font-size: 24rpx;
  display: flex;
  align-items: center;
  justify-content: center;
}
.info { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.name {
  font-size: 27rpx;
  font-weight: 600;
  line-height: 1.42;
  color: var(--text);
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  padding-right: 56rpx;
}
.meta { margin-top: 8rpx; }
.row-bottom { display: flex; align-items: center; justify-content: space-between; margin-top: auto; padding-top: 12rpx; }
.row-bottom .price-num { font-size: 32rpx; }
.stepper { display: flex; align-items: center; gap: 8rpx; }
.step {
  width: 48rpx;
  height: 48rpx;
  line-height: 44rpx;
  text-align: center;
  border-radius: 12rpx;
  background: var(--bg);
  color: var(--text);
  font-size: 30rpx;
  border: 1rpx solid var(--line);
}
.num { min-width: 44rpx; text-align: center; font-size: 26rpx; color: var(--text); }
.single { font-size: 24rpx; color: var(--text-3); }
.del {
  position: absolute;
  right: 20rpx;
  top: 20rpx;
  font-size: 22rpx;
  color: var(--text-3);
  padding: 6rpx 4rpx;
}

.cart-bar { justify-content: space-between; }
.sum { flex: 1; min-width: 0; }
.sum-line { display: flex; align-items: baseline; gap: 8rpx; }
.sum-label { font-size: 24rpx; color: var(--text-2); }
.sum-amount { font-size: 40rpx; font-weight: 700; color: var(--accent); }
.sum-sub { font-size: 21rpx; color: var(--text-3); margin-top: 2rpx; }
.settle {
  margin: 0;
  padding: 0 44rpx;
  height: 78rpx;
  line-height: 78rpx;
  background: var(--brand-deep);
  color: #FFFFFF;
  font-size: 28rpx;
  font-weight: 600;
  border-radius: 999rpx;
  flex-shrink: 0;
}
.settle[disabled] { opacity: 0.45; color: #FFFFFF; }
</style>
