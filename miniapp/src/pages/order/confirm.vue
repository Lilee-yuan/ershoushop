<template>
  <view class="wrap confirm-page">
    <!-- 骨架 -->
    <view v-if="loading">
      <view class="sk" style="height: 150rpx; border-radius: 24rpx; margin-bottom: 24rpx" />
      <view class="sk" style="height: 420rpx; border-radius: 24rpx" />
    </view>

    <!-- 未登录 -->
    <view v-else-if="!logged" class="empty">
      <view class="empty-circle">袋</view>
      <view class="empty-title">请先登录后结算</view>
      <view class="empty-action" @click="goMine">去登录</view>
    </view>

    <template v-else>
      <!-- 收货地址 -->
      <view class="card addr" @click="pickAddress">
        <template v-if="address">
          <view class="addr-top">
            <text class="addr-tag">寄送至</text>
            <text class="addr-name">{{ address.recipient }} {{ address.phone }}</text>
          </view>
          <view class="addr-detail">{{ address.region }} {{ address.detail }}</view>
        </template>
        <view v-else class="addr-empty">
          <view class="addr-empty-title">请选择收货地址</view>
          <view class="addr-empty-sub">添加地址后即可下单</view>
        </view>
        <text class="addr-arrow">›</text>
      </view>

      <!-- 商品清单 -->
      <view v-if="items.length" class="card items-card">
        <view class="card-head">
          <text class="card-title">商品清单</text>
          <text class="card-more">共 {{ itemCount }} 件</text>
        </view>
        <view v-for="it in items" :key="it.id" class="line">
          <view class="line-thumb">
            <GoodsCover compact :src="it.image" :type="it.type" :title="it.title" :seed="it.id" />
          </view>
          <view class="line-info">
            <view class="nm">{{ it.title }}</view>
            <view class="line-meta">
              <text class="pill">{{ it.type === 'BOOK' ? '图书' : '服装' }}</text>
              <text class="qty">×{{ it.quantity }}</text>
            </view>
          </view>
          <view class="pr">¥{{ it.price }}</view>
        </view>

        <view class="summary-rows">
          <view class="srow"><text>商品金额</text><text>¥{{ summary.goodsAmount || '0.00' }}</text></view>
          <view class="srow"><text>运费</text><text>{{ Number(summary.freight) > 0 ? '¥' + summary.freight : '包邮' }}</text></view>
          <view class="srow total"><text>应付合计</text><text class="money">¥{{ summary.totalAmount || summary.goodsAmount || '0.00' }}</text></view>
        </view>
      </view>

      <view v-else class="empty">
        <view class="empty-circle">空</view>
        <view class="empty-title">没有待结算的商品</view>
        <view class="empty-sub">请先在购物车勾选要购买的商品</view>
        <view class="empty-action" @click="goCart">去购物车</view>
      </view>

      <view v-if="items.length" class="note">提交订单后请在有效期内完成支付，超时订单将自动关闭并释放库存。</view>

      <view v-if="items.length" class="bar-placeholder" />
      <view v-if="items.length" class="action-bar">
        <view class="bar-total">
          <text class="bar-label">合计</text>
          <text class="bar-money">¥{{ summary.totalAmount || summary.goodsAmount || '0.00' }}</text>
        </view>
        <button class="submit" :loading="busy" :disabled="busy || !address || !items.length" @click="submit">提交订单</button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import GoodsCover from '../../components/GoodsCover.vue'
import { request, notify, session, clearPublicCache, HttpError } from '../../request'
import { subscribe } from '../../subscribe'

type Item = { id: string; productId: string; type: string; skuId?: string; title: string; image?: string | null; price: string; quantity: number; selected: boolean; soldOut?: boolean }
type Summary = { itemCount: number; goodsAmount: string; freight: string; totalAmount: string }
type Address = { id: string; recipient: string; phone: string; region: string; detail: string; isDefault: boolean }
type Order = { orderId: string; orderNo: string; status: string; totalAmount: string }

const SELECTED_ADDR_KEY = 'mall-selected-address'
const items = ref<Item[]>([])
let checkoutToken = ''
const summary = ref<Summary>({ itemCount: 0, goodsAmount: '0.00', freight: '0', totalAmount: '0.00' })
const address = ref<Address>()
const busy = ref(false)
const loading = ref(true)
const logged = ref(!!session())

const itemCount = computed(() => items.value.reduce((s, i) => s + i.quantity, 0))
// 同一次结算（商品与地址未变）固定复用同一个幂等键：网络超时重点击不会重复建单。
let requestKey = ''
let checkoutSig = ''

onShow(() => { load() })

function currentSig() {
  return [address.value?.id || '', checkoutToken].join('|')
}

async function load() {
  logged.value = !!session()
  if (!logged.value) { loading.value = false; return }
  try {
    const [checkout, addrs] = await Promise.all([
      request<{ items: Item[]; summary: Summary; checkoutToken: string }>('/api/cart/checkout'),
      request<Address[]>('/api/member/address')
    ])
    items.value = checkout.items
    summary.value = checkout.summary
    checkoutToken = checkout.checkoutToken
    const pickedId = String(uni.getStorageSync(SELECTED_ADDR_KEY) || '')
    address.value = (pickedId && (addrs || []).find(a => String(a.id) === pickedId))
      || (addrs || []).find(a => a.isDefault)
      || (addrs || [])[0]
    const sig = currentSig()
    if (sig !== checkoutSig) { checkoutSig = sig; requestKey = '' }
  } catch (e) {
    if (!session()) logged.value = false
    notify(e)
  } finally {
    loading.value = false
  }
}

function pickAddress() {
  uni.navigateTo({ url: '/pages/address?select=1' })
}

async function submit() {
  if (!address.value) return notify(new Error('请选择收货地址'))
  if (busy.value) return
  subscribe(['orderShipped'])
  busy.value = true
  try {
    if (!requestKey) requestKey = 'rk-' + Date.now() + '-' + Math.random().toString(36).slice(2, 10)
    const order = await request<Order>('/api/order', 'POST', {
      requestKey, addressId: address.value.id, checkoutToken
    })
    requestKey = ''
    checkoutSig = ''
    uni.removeStorageSync(SELECTED_ADDR_KEY)
    clearPublicCache()
    uni.showToast({ title: '下单成功', icon: 'success' })
    await new Promise(resolve => setTimeout(resolve, 600))
    // 跳转完成前保持 busy，避免成功提示期间再次点击生成重复订单。
    uni.redirectTo({
      url: '/pages/order/detail?id=' + order.orderId,
      fail: () => { busy.value = false }
    })
  } catch (e) {
    notify(e)
    if (e instanceof HttpError && e.status === 409) await load()
    busy.value = false
  }
}

function goCart() { uni.navigateTo({ url: '/pages/cart' }) }
function goMine() { uni.switchTab({ url: '/pages/mine' }) }
</script>

<style scoped>
.addr { position: relative; padding-right: 64rpx; }
.addr-top { display: flex; align-items: center; gap: 14rpx; }
.addr-tag {
  font-size: 20rpx;
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  background: var(--brand-soft);
  color: var(--brand);
}
.addr-name { font-weight: 700; font-size: 32rpx; color: var(--text); }
.addr-detail { color: var(--text-2); margin-top: 12rpx; font-size: 27rpx; line-height: 1.6; }
.addr-empty-title { font-size: 30rpx; font-weight: 600; color: var(--text); }
.addr-empty-sub { margin-top: 8rpx; font-size: 24rpx; color: var(--text-3); }
.addr-arrow { position: absolute; right: 28rpx; top: 50%; transform: translateY(-50%); color: var(--text-3); font-size: 38rpx; }

.card-head { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 12rpx; }
.card-title { font-size: 30rpx; font-weight: 700; color: var(--text); }
.card-more { font-size: 24rpx; color: var(--text-3); }

.line { display: flex; align-items: center; gap: 18rpx; padding: 20rpx 0; border-bottom: 1rpx solid var(--line); }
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
.line-meta { display: flex; align-items: center; gap: 14rpx; margin-top: 10rpx; }
.qty { font-size: 24rpx; color: var(--text-3); }
.pr { font-size: 28rpx; font-weight: 700; color: var(--accent); }

.summary-rows { padding-top: 16rpx; }
.srow { display: flex; justify-content: space-between; padding: 10rpx 0; font-size: 26rpx; color: var(--text-2); }
.srow.total { margin-top: 8rpx; padding-top: 18rpx; border-top: 1rpx solid var(--line); color: var(--text); font-weight: 600; }
.money { color: var(--accent); font-size: 38rpx; font-weight: 700; }

.note { font-size: 22rpx; color: var(--text-3); line-height: 1.7; padding: 4rpx 12rpx 0; }

.bar-total { flex: 1; display: flex; align-items: baseline; gap: 10rpx; }
.bar-label { font-size: 24rpx; color: var(--text-2); }
.bar-money { font-size: 40rpx; font-weight: 700; color: var(--accent); }
.submit {
  margin: 0;
  padding: 0 48rpx;
  height: 80rpx;
  line-height: 80rpx;
  background: var(--brand-deep);
  color: #FFFFFF;
  font-size: 29rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.submit[disabled] { opacity: 0.45; color: #FFFFFF; }
</style>
