<template>
  <view class="wrap recycle-list">
    <!-- 顶部引导卡 -->
    <view class="banner" @click="goCreate">
      <view class="banner-text">
        <view class="banner-title">旧书旧衣 · 有偿回收</view>
        <view class="banner-sub">上门取件 / 快递寄卖，质检后估价结算</view>
      </view>
      <view class="banner-btn">发起回收</view>
    </view>

    <view v-if="loading" class="sk-list">
      <view v-for="n in 2" :key="n" class="card">
        <view class="sk sk-line" style="width: 45%; margin: 0 0 20rpx" />
        <view class="sk sk-line short" style="margin: 0 0 16rpx" />
        <view class="sk sk-line" style="width: 30%; margin: 0" />
      </view>
    </view>

    <view v-else-if="!logged" class="empty">
      <view class="empty-circle">收</view>
      <view class="empty-title">登录后查看回收单</view>
      <view class="empty-action" @click="goMine">去登录</view>
    </view>

    <view v-else-if="!list.length" class="empty">
      <view class="empty-circle">收</view>
      <view class="empty-title">还没有回收单</view>
      <view class="empty-sub">闲置的旧书旧衣，交给拾光集重新流转</view>
      <view class="empty-action" @click="goCreate">发起回收</view>
    </view>

    <template v-else>
      <view class="list-title">我的回收单</view>
      <view v-for="o in list" :key="o.id" class="card recycle-card" @click="go(o.id)">
        <view class="rc-top">
          <text class="rc-no">{{ o.orderNo }}</text>
          <text class="rc-status">{{ statusName(o.status) }}</text>
        </view>
        <view class="rc-mid">
          <text class="rc-count">共 {{ o.itemCount ?? 0 }} 件</text>
          <text class="rc-est">预估 ¥{{ money(o.estimateTotal) }}</text>
          <text v-if="Number(o.dealTotal) > 0" class="rc-deal">成交 ¥{{ money(o.dealTotal) }}</text>
        </view>
        <view class="rc-bottom">
          <text class="rc-channel">{{ o.channel === 'HOME' ? '上门取件' : '快递寄卖' }}</text>
          <text class="rc-time">{{ formatTime(o.createdAt) }}</text>
        </view>
      </view>
    </template>
  </view>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { request, notify, session } from '../../request'
import { formatTime } from '../../utils'

type Order = {
  id: number; orderNo: string; channel: string; status: string; createdAt: string
  itemCount?: number | string; estimateTotal?: number | string; dealTotal?: number | string
}
const list = ref<Order[]>([])
const loading = ref(true)
const logged = ref(!!session())

function money(v: unknown) {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(2) : '0.00'
}

function statusName(s: string) {
  return ({
    SUBMITTED: '已提交', COLLECTED: '已取件', QUALITY_CHECKING: '质检中', PRICED: '待确认',
    USER_CONFIRMED: '已确认', USER_REJECTED: '已拒绝', SETTLED: '已结算'
  } as Record<string, string>)[s] || s
}

onShow(async () => {
  logged.value = !!session()
  if (!logged.value) { loading.value = false; list.value = []; return }
  try {
    list.value = await request<Order[]>('/api/recycle/order')
    logged.value = true
  } catch (e) {
    if (!session()) logged.value = false
    else notify(e)
  } finally { loading.value = false }
})

function go(id: number) { uni.navigateTo({ url: '/pages/recycle/detail?id=' + id }) }
function goCreate() { uni.switchTab({ url: '/pages/recycle/create' }) }
function goMine() { uni.switchTab({ url: '/pages/mine' }) }
</script>
<style scoped>
.banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 28rpx;
  padding: 30rpx 28rpx;
  border-radius: 28rpx;
  background: linear-gradient(120deg, #244A3F 0%, #3A6657 100%);
  color: #FBF7EC;
  box-shadow: var(--shadow);
}
.banner-title { font-size: 32rpx; font-weight: 700; }
.banner-sub { margin-top: 8rpx; font-size: 22rpx; opacity: 0.82; }
.banner-btn {
  flex-shrink: 0;
  padding: 12rpx 28rpx;
  border-radius: 999rpx;
  background: #FBF7EC;
  color: var(--brand-deep);
  font-size: 24rpx;
  font-weight: 600;
}
.list-title { font-size: 30rpx; font-weight: 700; color: var(--text); margin: 8rpx 4rpx 20rpx; }
.recycle-card { padding: 28rpx; }
.rc-top { display: flex; justify-content: space-between; align-items: center; padding-bottom: 18rpx; border-bottom: 1rpx solid var(--line); }
.rc-no { font-size: 28rpx; font-weight: 700; color: var(--text); }
.rc-status { font-size: 24rpx; font-weight: 600; color: var(--accent); }
.rc-mid { display: flex; align-items: center; gap: 20rpx; padding-top: 16rpx; font-size: 23rpx; color: var(--text-2); }
.rc-est { color: var(--accent); font-weight: 600; }
.rc-deal { color: var(--brand); font-weight: 600; }
.rc-bottom { display: flex; justify-content: space-between; align-items: center; padding-top: 18rpx; }
.rc-channel { font-size: 24rpx; color: var(--brand); background: var(--brand-soft); padding: 6rpx 18rpx; border-radius: 999rpx; }
.rc-time { font-size: 23rpx; color: var(--text-3); }
.sk-list .card { padding: 28rpx; }
</style>
