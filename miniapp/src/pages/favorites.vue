<template>
  <view class="fav-page">
    <view v-if="loading && !items.length" class="wrap">
      <view v-for="n in 3" :key="n" class="card sk-row">
        <view class="sk sk-thumb-sm" />
        <view class="sk-lines">
          <view class="sk sk-line" />
          <view class="sk sk-line short" />
          <view class="sk sk-line short" />
        </view>
      </view>
    </view>

    <view v-else-if="!items.length" class="empty">
      <view class="empty-circle">藏</view>
      <view class="empty-title">还没有收藏</view>
      <view class="empty-sub">看到心仪的好物点一下收藏，方便随时找回</view>
      <view class="empty-action" @click="goHome">去逛逛</view>
    </view>

    <view v-else class="wrap">
      <view class="head-line">
        <text class="head-count">共收藏 {{ total }} 件好物</text>
        <text class="head-tip">售罄或下架后仍会保留，可随时移除</text>
      </view>
      <view
        v-for="g in items"
        :key="g.id"
        class="card fav-card"
        :class="{ off: g.soldOut || !g.available }"
      >
        <view class="thumb" @click="gotoDetail(g)">
          <GoodsCover :src="g.mainImage" :type="g.type" :title="g.title" :seed="g.id" />
          <view v-if="!g.available" class="mask">已下架</view>
          <view v-else-if="g.soldOut" class="mask">已售罄</view>
        </view>
        <view class="info">
          <view class="title" @click="gotoDetail(g)">{{ g.title }}</view>
          <view class="meta">
            <text class="tag">{{ g.type === 'CLOTHING' ? '孤品' : '二手书' }}</text>
            <text class="time">{{ formatShortTime(g.favoritedAt) }} 收藏</text>
          </view>
          <view class="foot">
            <view class="price"><text class="price-symbol">¥</text><text class="price-num">{{ g.price }}</text></view>
            <view class="remove" @click.stop="remove(g)">{{ removing === g.id ? '处理中…' : '取消收藏' }}</view>
          </view>
        </view>
      </view>
      <view class="list-foot">{{ loadingMore ? '加载中…' : hasMore ? '上拉加载更多' : '— 到底啦 —' }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onPullDownRefresh, onReachBottom, onShow } from '@dcloudio/uni-app'
import GoodsCover from '../components/GoodsCover.vue'
import { notify, request, session } from '../request'
import { formatShortTime, type Goods, type PageResult } from '../utils'

type FavoriteItem = Goods & { available: boolean; favoritedAt: string }

const SIZE = 20
const items = ref<FavoriteItem[]>([])
const total = ref(0)
const page = ref(1)
const hasMore = ref(false)
const loading = ref(false)
const loadingMore = ref(false)
const removing = ref('')
let seq = 0

onShow(() => { reload() })
onPullDownRefresh(async () => {
  await reload()
  uni.stopPullDownRefresh()
})
onReachBottom(() => loadMore())

async function reload() {
  if (!session()) {
    uni.showToast({ title: '请先登录后查看收藏', icon: 'none' })
    setTimeout(() => uni.switchTab({ url: '/pages/mine' }), 700)
    return
  }
  page.value = 1
  await fetchList(true)
}

async function fetchList(reset: boolean) {
  const current = ++seq
  if (reset) loading.value = true
  else loadingMore.value = true
  try {
    const res = await request<PageResult<FavoriteItem>>(
      '/api/favorite?page=' + page.value + '&size=' + SIZE
    )
    if (current !== seq) return
    const list = res.items || []
    items.value = reset ? list : items.value.concat(list)
    total.value = res.total || 0
    hasMore.value = items.value.length < total.value && list.length > 0
  } catch (e) {
    if (current === seq) {
      if (reset) { items.value = []; total.value = 0; hasMore.value = false }
      notify(e)
    }
  } finally {
    if (current === seq) { loading.value = false; loadingMore.value = false }
  }
}

async function loadMore() {
  if (loading.value || loadingMore.value || !hasMore.value) return
  page.value += 1
  await fetchList(false)
}

async function remove(g: FavoriteItem) {
  if (removing.value) return
  const res = await uni.showModal({
    title: '取消收藏',
    content: '确认将「' + g.title + '」移出收藏吗？',
    confirmText: '取消收藏',
    cancelText: '再想想'
  })
  if (!res.confirm) return
  removing.value = g.id
  try {
    await request('/api/favorite/' + g.id, 'DELETE')
    items.value = items.value.filter(x => x.id !== g.id)
    total.value = Math.max(0, total.value - 1)
    hasMore.value = items.value.length < total.value
    uni.showToast({ title: '已取消收藏', icon: 'success' })
  } catch (e) {
    notify(e)
  } finally {
    removing.value = ''
  }
}

function gotoDetail(g: FavoriteItem) {
  if (!g.available) {
    uni.showToast({ title: '该商品已下架', icon: 'none' })
    return
  }
  uni.navigateTo({ url: '/pages/goods/detail?id=' + g.id })
}
function goHome() { uni.switchTab({ url: '/pages/index' }) }
</script>

<style scoped>
.fav-page { padding-bottom: 30rpx; }
.sk-row { display: flex; gap: 20rpx; align-items: center; }
.sk-thumb-sm { width: 180rpx; height: 180rpx; border-radius: 20rpx; flex-shrink: 0; }
.sk-lines { flex: 1; }
.sk-line { height: 26rpx; margin: 14rpx 0; }
.sk-line.short { width: 55%; }
.head-line { display: flex; align-items: baseline; justify-content: space-between; padding: 4rpx 6rpx 20rpx; gap: 16rpx; }
.head-count { font-size: 28rpx; font-weight: 700; color: var(--text); flex-shrink: 0; }
.head-tip { font-size: 21rpx; color: var(--text-3); text-align: right; }
.fav-card { display: flex; gap: 20rpx; padding: 20rpx; align-items: stretch; }
.fav-card.off .thumb, .fav-card.off .info { opacity: 0.72; }
.thumb { position: relative; width: 180rpx; height: 180rpx; border-radius: 20rpx; overflow: hidden; flex-shrink: 0; background: #EAE5D8; }
.mask {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(28, 26, 22, 0.45);
  color: #FFFFFF;
  font-size: 24rpx;
  letter-spacing: 2rpx;
}
.info { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.title {
  font-size: 28rpx;
  font-weight: 600;
  line-height: 1.45;
  color: var(--text);
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  word-break: break-all;
}
.meta { display: flex; align-items: center; gap: 12rpx; margin-top: 10rpx; }
.tag { font-size: 20rpx; padding: 3rpx 12rpx; border-radius: 999rpx; background: var(--brand-soft); color: var(--brand); }
.time { font-size: 21rpx; color: var(--text-3); }
.foot { margin-top: auto; display: flex; align-items: center; justify-content: space-between; gap: 16rpx; padding-top: 12rpx; }
.price { display: flex; align-items: baseline; color: var(--accent); font-weight: 700; }
.price .price-num { font-size: 34rpx; }
.remove {
  flex-shrink: 0;
  padding: 10rpx 24rpx;
  border-radius: 999rpx;
  border: 1rpx solid var(--line);
  background: var(--bg);
  color: var(--text-2);
  font-size: 23rpx;
}
.list-foot { text-align: center; color: var(--text-3); font-size: 22rpx; padding: 24rpx 0 40rpx; }
</style>
