<template>
  <view class="cat-page">
    <!-- 顶部分类区：一级分类居中，子分类紧邻其下 -->
    <view class="cat-head">
      <scroll-view scroll-x class="top-tabs" :show-scrollbar="false">
        <view class="tabs-inner">
          <view
            v-for="c in categories"
            :key="c.id"
            :class="['top-tab', activeId === c.id ? 'on' : '']"
            @click="selectCat(c)"
          >
            <text class="top-tab-name">{{ c.name }}</text>
            <view v-if="activeId === c.id" class="top-tab-bar" />
          </view>
        </view>
      </scroll-view>
      <view v-if="!categories.length && !catLoading" class="tabs-empty">暂无分类</view>

      <scroll-view v-if="activeCat?.children?.length" scroll-x class="chips" :show-scrollbar="false">
        <view class="chips-inner">
          <view :class="['chip', activeChildId === '' ? 'on' : '']" @click="selectChild('')">全部</view>
          <view
            v-for="ch in activeCat.children"
            :key="ch.id"
            :class="['chip', activeChildId === ch.id ? 'on' : '']"
            @click="selectChild(ch.id)"
          >{{ ch.name }}</view>
        </view>
      </scroll-view>
    </view>

    <!-- 商品区：占满整宽，双列卡片图片完整展示 -->
    <scroll-view
      scroll-y
      class="panel"
      :lower-threshold="140"
      @scrolltolower="loadMore"
      :show-scrollbar="false"
    >
      <view class="panel-head">
        <text class="panel-title">{{ activeCat?.name || '全部商品' }}</text>
        <text v-if="total" class="panel-count">{{ total }} 件好物</text>
      </view>

      <!-- 首屏骨架 -->
      <view v-if="loading && !items.length" class="grid">
        <view v-for="n in 4" :key="n" class="sk-card">
          <view class="sk sk-thumb small" />
          <view class="sk sk-line" />
          <view class="sk sk-line short" />
        </view>
      </view>

      <view v-else-if="items.length" class="grid">
        <view v-for="g in items" :key="g.id" class="goods-card" @click="gotoDetail(g)">
          <view class="goods-thumb small">
            <GoodsCover :src="g.mainImage" :type="g.type" :title="g.title" :seed="g.id" />
            <view v-if="g.soldOut" class="goods-soldout">已售罄</view>
          </view>
          <view class="goods-body">
            <view class="goods-name">{{ g.title }}</view>
            <view class="goods-foot">
              <view class="price"><text class="price-symbol">¥</text><text class="price-num">{{ g.price }}</text></view>
            </view>
          </view>
        </view>
      </view>

      <view v-else-if="!loading" class="empty">
        <view class="empty-circle">{{ activeCat?.name?.slice(0, 1) || '拾' }}</view>
        <view class="empty-title">该分类下暂无在售商品</view>
        <view class="empty-sub">换个分类看看，或稍后再来</view>
      </view>

      <view v-if="items.length" class="list-foot">
        {{ loadingMore ? '加载中…' : hasMore ? '上拉加载更多' : '— 没有更多了 —' }}
      </view>
    </scroll-view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import GoodsCover from '../components/GoodsCover.vue'
import { cachedPublic, peekCached, notify } from '../request'
import type { Cat, Goods, PageResult } from '../utils'

const PAGE_SIZE = 10
const CAT_PATH = '/api/product/categories'
const LIST_PATH = '/api/product/list'

const categories = ref<Cat[]>(peekCached<Cat[]>(CAT_PATH) || [])
const activeId = ref('')
const activeChildId = ref('')
const items = ref<Goods[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const loadingMore = ref(false)
const hasMore = ref(false)
const catLoading = ref(!categories.value.length)
let seq = 0

const activeCat = computed(() => categories.value.find(c => c.id === activeId.value))

onLoad(async () => {
  await loadCategories()
  if (categories.value.length && !activeId.value) selectCat(categories.value[0])
})

async function loadCategories() {
  try {
    const list = await cachedPublic<Cat[]>(CAT_PATH, {}, 5 * 60 * 1000, { persist: true })
    categories.value = list || []
  } catch (e) {
    if (!categories.value.length) notify(e)
  } finally {
    catLoading.value = false
  }
}

function selectCat(c: Cat) {
  if (activeId.value === c.id) return
  activeId.value = c.id
  activeChildId.value = ''
  resetAndLoad()
}

function selectChild(id: string) {
  if (activeChildId.value === id) return
  activeChildId.value = id
  resetAndLoad()
}

function resetAndLoad() {
  items.value = []
  total.value = 0
  page.value = 1
  hasMore.value = false
  load()
}

function queryCategoryId() { return activeChildId.value || activeId.value }

async function load() {
  const categoryId = queryCategoryId()
  if (!categoryId) return
  const current = ++seq
  const targetPage = page.value
  loading.value = true
  try {
    const res = await cachedPublic<PageResult<Goods>>(
      LIST_PATH, { categoryId, page: targetPage, size: PAGE_SIZE }, 60000
    )
    if (current !== seq) return
    const list = res.items || []
    items.value = targetPage === 1 ? list : items.value.concat(list)
    total.value = res.total || 0
    hasMore.value = items.value.length < total.value && list.length > 0
  } catch (e) {
    if (current === seq) notify(e)
  } finally {
    if (current === seq) { loading.value = false; loadingMore.value = false }
  }
}

async function loadMore() {
  if (loading.value || loadingMore.value || !hasMore.value) return
  loadingMore.value = true
  page.value += 1
  await load()
}

function gotoDetail(g: Goods) { uni.navigateTo({ url: '/pages/goods/detail?id=' + g.id }) }
</script>

<style scoped>
.cat-page { display: flex; flex-direction: column; height: 100vh; overflow: hidden; }

/* 顶部一级分类：居中展示，分类多时可横向滑动 */
.cat-head {
  flex-shrink: 0;
  background: var(--card);
  padding: 16rpx 0 18rpx;
  border-radius: 0 0 32rpx 32rpx;
  box-shadow: var(--shadow);
  position: relative;
  z-index: 2;
}
.top-tabs { width: 100%; white-space: nowrap; }
.tabs-inner {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 100%;
  padding: 0 24rpx;
}
.top-tab {
  position: relative;
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 10rpx 34rpx 18rpx;
  flex-shrink: 0;
}
.top-tab-name {
  font-size: 30rpx;
  color: var(--text-2);
  transition: color 0.2s;
}
.top-tab.on .top-tab-name { color: var(--brand); font-size: 34rpx; font-weight: 700; }
.top-tab-bar {
  position: absolute;
  left: 50%;
  bottom: 0;
  transform: translateX(-50%);
  width: 44rpx;
  height: 8rpx;
  border-radius: 999rpx;
  background: var(--brand);
}
.tabs-empty { padding: 24rpx 0; text-align: center; color: var(--text-3); font-size: 24rpx; }

/* 子分类：紧邻一级分类下方，居中胶囊 */
.chips { width: 100%; white-space: nowrap; margin-top: 4rpx; }
.chips-inner {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 100%;
  padding: 0 24rpx;
}
.chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  padding: 10rpx 28rpx;
  margin: 0 8rpx;
  border-radius: 999rpx;
  background: var(--bg);
  color: var(--text-2);
  font-size: 24rpx;
  transition: background 0.2s, color 0.2s;
}
.chip.on { background: var(--brand); color: #FFFFFF; font-weight: 600; }

/* 商品区：整宽滚动，内容不被侧栏挤压 */
.panel {
  flex: 1;
  height: 0;
  width: 100%;
  padding: 24rpx 24rpx 0;
}

.panel-head { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 20rpx; padding: 0 4rpx; }
.panel-title { font-size: 34rpx; font-weight: 700; color: var(--text); }
.panel-count { font-size: 22rpx; color: var(--text-3); }

.goods-thumb.small { height: 320rpx; }
.sk-thumb.small { height: 320rpx; }
.goods-name { font-size: 26rpx; height: 76rpx; }
.goods-body { padding: 16rpx 18rpx 20rpx; }
.price-num { font-size: 34rpx; }

.list-foot { text-align: center; color: var(--text-3); font-size: 22rpx; padding: 28rpx 0 60rpx; }
.empty { padding-top: 80rpx; }
</style>
