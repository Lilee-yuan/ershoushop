<template>
  <view class="wrap search-page">
    <!-- 搜索框 -->
    <view class="search-bar">
      <view class="input-box">
        <view class="search-icon">
          <view class="search-icon__circle" />
          <view class="search-icon__handle" />
        </view>
        <input
          class="input"
          v-model="query"
          placeholder="搜索书名、品牌、关键词"
          placeholder-class="input-ph"
          confirm-type="search"
          @confirm="doSearch"
        />
        <text v-if="query" class="clear" @click="clearQuery">×</text>
      </view>
      <button class="go" :disabled="busy" @click="doSearch">搜索</button>
    </view>

    <!-- 未搜索：历史 + 热门 -->
    <template v-if="!searched">
      <view class="block" v-if="history.length">
        <view class="block-head">
          <text class="block-title">历史搜索</text>
          <text class="block-action" @click="clearHistory">清空</text>
        </view>
        <view class="chips">
          <text v-for="h in history" :key="h" class="chip" @click="pick(h)">{{ h }}</text>
        </view>
      </view>
      <view class="block" v-if="hotKeywords.length">
        <view class="block-head">
          <text class="block-title">热门搜索</text>
        </view>
        <view class="chips">
          <text v-for="k in hotKeywords" :key="k" class="chip hot" @click="pick(k)">{{ k }}</text>
        </view>
      </view>
      <view class="tips">
        <view class="tip-line">· 支持搜索书名、作者、品牌或品类关键词</view>
        <view class="tip-line">· 结果页可按价格排序，并按图书品相筛选</view>
      </view>
    </template>

    <!-- 结果 -->
    <template v-else>
      <view class="cat-line" v-if="categoryName">
        <text>分类：{{ categoryName }}</text>
        <text class="cat-clear" @click="clearCategory">清除</text>
      </view>

      <view class="filters" v-if="hasKeyword">
        <view class="sorts">
          <view
            v-for="s in sortOptions"
            :key="s.value"
            :class="['sort', sort === s.value ? 'on' : '']"
            @click="changeSort(s.value)"
          >{{ s.label }}</view>
        </view>
        <scroll-view scroll-x class="grades" :show-scrollbar="false">
          <view :class="['grade', grade === '' ? 'on' : '']" @click="changeGrade('')">全部品相</view>
          <view
            v-for="g in gradeOptions"
            :key="g.value"
            :class="['grade', grade === g.value ? 'on' : '']"
            @click="changeGrade(g.value)"
          >{{ g.label }}</view>
        </scroll-view>
      </view>

      <view class="meta" v-if="!loading || items.length">
        <text>{{ loading ? '加载中…' : `共 ${total} 件商品` }}</text>
        <text v-if="lastKeyword">关键词「{{ lastKeyword }}」</text>
      </view>

      <view v-if="loading && !items.length" class="grid">
        <view v-for="n in 4" :key="n" class="sk-card">
          <view class="sk sk-thumb" />
          <view class="sk sk-line" />
          <view class="sk sk-line short" />
        </view>
      </view>

      <view v-else-if="items.length" class="grid" :class="{ dim: loading }">
        <view v-for="g in items" :key="g.id" class="goods-card" @click="gotoDetail(g)">
          <view class="goods-thumb">
            <GoodsCover :src="g.mainImage" :type="g.type" :title="g.title" :seed="g.id" />
            <text class="goods-badge">{{ g.type === 'CLOTHING' ? '孤品' : '二手书' }}</text>
            <view v-if="g.soldOut" class="goods-soldout">已售罄</view>
          </view>
          <view class="goods-body">
            <view class="goods-name">{{ g.title }}</view>
            <view class="goods-foot">
              <view class="price"><text class="price-symbol">¥</text><text class="price-num">{{ g.price }}</text></view>
              <text v-if="g.marketPrice" class="market-price">¥{{ g.marketPrice }}</text>
            </view>
          </view>
        </view>
      </view>

      <view v-else-if="loadError" class="empty">
        <view class="empty-circle">!</view>
        <view class="empty-title">加载失败</view>
        <view class="empty-sub">{{ loadError }}</view>
        <view class="empty-action" @click="retryLoad">重新加载</view>
      </view>

      <view v-else class="empty">
        <view class="empty-circle">寻</view>
        <view class="empty-title">未找到相关商品</view>
        <view class="empty-sub">换个关键词，或到分类里逛逛</view>
        <view class="empty-action" @click="goCategory">去分类看看</view>
      </view>

      <view v-if="items.length" class="list-foot">
        {{ loadingMore ? '加载中…' : hasMore ? '上拉加载更多' : '— 没有更多了 —' }}
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad, onReachBottom } from '@dcloudio/uni-app'
import GoodsCover from '../components/GoodsCover.vue'
import { cachedPublic, notify } from '../request'
import { HOT_KEYWORDS, OPS_PATH, type Goods, type OpsContent, type PageResult } from '../utils'

type SortValue = 'newest' | 'price_asc' | 'price_desc'

const SIZE = 20
const HISTORY_KEY = 'mall-search-history'
const sortOptions: { label: string; value: SortValue }[] = [
  { label: '综合', value: 'newest' },
  { label: '价格 ↑', value: 'price_asc' },
  { label: '价格 ↓', value: 'price_desc' }
]
const gradeOptions = [
  { label: '全新', value: 'NEW' },
  { label: '几乎全新', value: 'LIKE_NEW' },
  { label: '品相良好', value: 'GOOD' },
  { label: '可接受', value: 'ACCEPTABLE' }
]

const query = ref('')
const sort = ref<SortValue>('newest')
const grade = ref('')
const items = ref<Goods[]>([])
const total = ref(0)
const page = ref(1)
const hasMore = ref(false)
const loading = ref(false)
const loadingMore = ref(false)
const loadError = ref('')
const searched = ref(false)
const lastKeyword = ref('')
const categoryId = ref('')
const categoryName = ref('')
const history = ref<string[]>([])
const hotKeywords = ref<string[]>(HOT_KEYWORDS)
let seq = 0

const busy = computed(() => loading.value || loadingMore.value)
const hasKeyword = computed(() => lastKeyword.value !== '')

onLoad((options) => {
  if (options?.categoryId) categoryId.value = String(options.categoryId)
  if (options?.name) categoryName.value = decodeURIComponent(String(options.name))
  history.value = uni.getStorageSync(HISTORY_KEY) || []
  loadHotKeywords()
  if (categoryId.value) doSearch()
})

/** 热门搜索词读取管理端运营配置；读取失败时保留默认热搜词。 */
async function loadHotKeywords() {
  try {
    const ops = await cachedPublic<OpsContent>(OPS_PATH, {}, 60000, { persist: true })
    if (Array.isArray(ops.hotKeywords)) hotKeywords.value = ops.hotKeywords
  } catch { /* 使用默认热搜词 */ }
}

async function doSearch() {
  const kw = query.value.trim()
  if (kw) {
    // 搜索接口不支持分类过滤，输入关键词后按全站搜索。
    categoryId.value = ''
    categoryName.value = ''
    lastKeyword.value = kw
    saveHistory(kw)
  } else if (!categoryId.value) {
    return notify(new Error('请输入关键词或选择分类'))
  } else {
    lastKeyword.value = ''
  }
  searched.value = true
  page.value = 1
  await fetchList(true)
}

async function fetchList(reset: boolean, targetPage = 1): Promise<boolean> {
  const current = ++seq
  if (reset) {
    loading.value = true
    loadError.value = ''
  } else {
    loadingMore.value = true
  }
  const params: Record<string, unknown> = { page: reset ? 1 : targetPage, size: SIZE }
  let path = '/api/product/list'
  if (lastKeyword.value) {
    path = '/api/product/search'
    params.keyword = lastKeyword.value
    params.sort = sort.value
    if (grade.value) params.grade = grade.value
  } else {
    params.categoryId = categoryId.value
  }
  try {
    const res = await cachedPublic<PageResult<Goods>>(path, params, 60000)
    if (current !== seq) return false
    const list = res.items || []
    items.value = reset ? list : items.value.concat(list)
    total.value = res.total || 0
    hasMore.value = items.value.length < total.value && list.length > 0
    return true
  } catch (e) {
    if (current === seq) {
      if (reset) {
        items.value = []
        total.value = 0
        hasMore.value = false
        loadError.value = e instanceof Error ? e.message : '网络异常，请稍后重试'
      }
      notify(e)
    }
    return false
  } finally {
    if (current === seq) { loading.value = false; loadingMore.value = false }
  }
}

async function loadMore() {
  if (loading.value || loadingMore.value || !hasMore.value || !searched.value) return
  // 只有加载成功才推进页码：失败时保留当前页，用户再次上拉会重试同一页。
  const next = page.value + 1
  const ok = await fetchList(false, next)
  if (ok) page.value = next
}
onReachBottom(loadMore)

function retryLoad() {
  if (loading.value || loadingMore.value) return
  void fetchList(true)
}

function changeSort(s: SortValue) {
  if (sort.value === s) return
  sort.value = s
  if (!lastKeyword.value) return
  page.value = 1
  fetchList(true)
}

function changeGrade(g: string) {
  if (grade.value === g) return
  grade.value = g
  if (!lastKeyword.value) return
  page.value = 1
  fetchList(true)
}

function saveHistory(kw: string) {
  history.value = [kw, ...history.value.filter(h => h !== kw)].slice(0, 10)
  uni.setStorageSync(HISTORY_KEY, history.value)
}
function clearHistory() {
  history.value = []
  uni.removeStorageSync(HISTORY_KEY)
}
function clearQuery() { query.value = '' }
function pick(h: string) { query.value = h; doSearch() }
function clearCategory() {
  categoryId.value = ''
  categoryName.value = ''
  items.value = []
  total.value = 0
  searched.value = false
}
function goCategory() { uni.switchTab({ url: '/pages/category' }) }
function gotoDetail(g: Goods) { uni.navigateTo({ url: '/pages/goods/detail?id=' + g.id }) }
</script>

<style scoped>
.search-page { padding-top: 20rpx; }
.search-bar { display: flex; align-items: center; gap: 16rpx; }
.input-box {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 12rpx;
  height: 76rpx;
  padding: 0 22rpx;
  background: var(--card);
  border-radius: 999rpx;
  box-shadow: var(--shadow);
}
.search-icon { position: relative; width: 28rpx; height: 28rpx; flex-shrink: 0; }
.search-icon__circle { width: 20rpx; height: 20rpx; border: 3rpx solid var(--text-3); border-radius: 50%; }
.search-icon__handle { position: absolute; right: 0; bottom: 0; width: 11rpx; height: 3rpx; background: var(--text-3); transform: rotate(45deg); border-radius: 2rpx; }
.input { flex: 1; font-size: 28rpx; height: 100%; color: var(--text); }
.input-ph { color: var(--text-3); font-size: 26rpx; }
.clear { width: 40rpx; height: 40rpx; line-height: 36rpx; text-align: center; border-radius: 50%; background: var(--line); color: var(--text-2); font-size: 28rpx; }
.go {
  margin: 0;
  padding: 0 32rpx;
  height: 76rpx;
  line-height: 76rpx;
  background: var(--brand);
  color: #FFFFFF;
  font-size: 28rpx;
  border-radius: 999rpx;
}
.go[disabled] { opacity: 0.6; color: #FFFFFF; }

.block { margin-top: 40rpx; }
.block-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 18rpx; }
.block-title { font-size: 30rpx; font-weight: 700; color: var(--text); }
.block-action { font-size: 24rpx; color: var(--text-3); }
.chips { display: flex; flex-wrap: wrap; gap: 16rpx; }
.chip {
  padding: 12rpx 28rpx;
  border-radius: 999rpx;
  background: var(--card);
  color: var(--text-2);
  font-size: 26rpx;
  box-shadow: var(--shadow);
}
.chip.hot { background: var(--brand-soft); color: var(--brand); box-shadow: none; }
.tips { margin-top: 56rpx; padding: 24rpx 28rpx; border-radius: 20rpx; background: rgba(255, 255, 255, 0.6); }
.tip-line { font-size: 24rpx; color: var(--text-3); line-height: 1.9; }

.cat-line {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 24rpx;
  padding: 16rpx 24rpx;
  border-radius: 16rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 26rpx;
}
.cat-clear { color: var(--accent); }

.filters { margin-top: 24rpx; }
.sorts { display: flex; gap: 14rpx; }
.sort {
  flex: 1;
  text-align: center;
  padding: 14rpx 0;
  border-radius: 999rpx;
  background: var(--card);
  color: var(--text-2);
  font-size: 26rpx;
  box-shadow: var(--shadow);
}
.sort.on { background: var(--brand-deep); color: #FFFFFF; font-weight: 600; }
.grades { white-space: nowrap; margin-top: 16rpx; }
.grade {
  display: inline-block;
  margin-right: 14rpx;
  padding: 8rpx 22rpx;
  border-radius: 999rpx;
  border: 1rpx solid var(--line);
  background: transparent;
  color: var(--text-2);
  font-size: 24rpx;
}
.grade.on { border-color: var(--brand); background: var(--brand-soft); color: var(--brand); }

.meta { display: flex; justify-content: space-between; margin: 22rpx 4rpx 18rpx; font-size: 24rpx; color: var(--text-3); }
.grid.dim { opacity: 0.55; transition: opacity 0.15s; }
.list-foot { text-align: center; color: var(--text-3); font-size: 22rpx; padding: 32rpx 0 20rpx; }
</style>
