<template>
  <!-- 骨架屏 -->
  <view v-if="loading" class="detail">
    <view class="sk media-sk" />
    <view class="panel">
      <view class="sk sk-line" style="width: 30%; height: 44rpx; margin: 0 0 20rpx" />
      <view class="sk sk-line" style="margin: 0 0 14rpx" />
      <view class="sk sk-line short" style="margin: 0 0 28rpx" />
      <view class="sk" style="height: 140rpx; border-radius: 20rpx" />
    </view>
  </view>

  <view v-else-if="!detail" class="wrap">
    <view class="empty">
      <view class="empty-circle">空</view>
      <view class="empty-title">商品不存在或已下架</view>
      <view class="empty-sub">去首页看看其他好物吧</view>
      <view class="empty-action" @click="goHome">回到首页</view>
    </view>
  </view>

  <view v-else class="detail">
    <!-- 主图 -->
    <view class="hero-media" @click="preview">
      <GoodsCover :src="detail.mainImage" :type="detail.type" :title="detail.title" :seed="detail.id" :lazy="false" :full="true" />
      <view class="hero-badge">{{ detail.type === 'BOOK' ? '二手图书' : '二手服饰 · 孤品' }}</view>
      <view class="hero-fav" :class="{ on: favorited }" @click.stop="toggleFavorite">
        <text class="hero-fav-icon">{{ favorited ? '♥' : '♡' }}</text>
        <text>{{ favorited ? '已收藏' : '收藏' }}</text>
      </view>
      <!-- 海报入口：挂在主图角落，不挤占底部主操作 -->
      <view class="hero-poster" @click.stop="openPoster">
        <text class="hero-poster-icon">▣</text>
        <text>海报</text>
      </view>
      <!-- 微信原生客服：会话由小程序客服系统承载 -->
      <button class="hero-contact" open-type="contact">
        <text class="hero-poster-icon">✉</text>
        <text>客服</text>
      </button>
      <view v-if="soldOut" class="hero-soldout">已售罄</view>
    </view>

    <!-- 价格与标题 -->
    <view class="panel">
      <view class="price-row">
        <view class="price big"><text class="price-symbol">¥</text><text class="price-num">{{ displayPrice }}</text></view>
        <text v-if="detail.marketPrice" class="market-price">市场价 ¥{{ detail.marketPrice }}</text>
        <text class="share-link" @click="preview" v-if="detail.mainImage">查看大图</text>
      </view>
      <view class="goods-title">{{ detail.title }}</view>
      <view v-if="detail.subTitle" class="goods-subtitle">{{ detail.subTitle }}</view>
      <view class="assure-row">
        <view class="assure"><text class="assure-dot">✓</text><text>品相核验</text></view>
        <view class="assure"><text class="assure-dot">✓</text><text>瑕疵披露</text></view>
        <view class="assure"><text class="assure-dot">✓</text><text>售后保障</text></view>
      </view>
    </view>

    <!-- 旧物档案：原价/拾光价/省钱对比 + 成色叙事 -->
    <view class="block archive">
      <view class="block-title">旧物档案<text class="archive-tag">AI 核验</text></view>
      <view class="archive-price">
        <view class="ap-item">
          <text class="ap-k">原定价</text>
          <text class="ap-v muted">¥{{ detail.marketPrice || '—' }}</text>
        </view>
        <text class="ap-arrow">→</text>
        <view class="ap-item">
          <text class="ap-k">拾光价</text>
          <text class="ap-v brand">¥{{ displayPrice }}</text>
        </view>
        <view v-if="savedAmount > 0" class="ap-save">
          <text class="ap-save-num">省 ¥{{ savedAmount }}</text>
          <text class="ap-save-pct">约 {{ savedPercent }}%</text>
        </view>
      </view>
      <view class="archive-grade">
        <text class="archive-grade-label">{{ gradeName(archiveGrade) }}</text>
        <text class="archive-grade-story">{{ gradeStory }}</text>
      </view>
      <view class="archive-note">文案与定价由 AI 辅助生成 · 请以品相实拍与瑕疵披露为准</view>
    </view>

    <!-- 图书：品相 SKU -->
    <template v-if="detail.type === 'BOOK' && detail.book">
      <view class="block" v-if="detail.skus && detail.skus.length">
        <view class="block-title">选择品相</view>
        <view class="skus">
          <view
            v-for="s in detail.skus"
            :key="s.skuId"
            :class="['sku', selected === s.skuId ? 'selected' : '', s.stockQty <= 0 ? 'soldout' : '']"
            @click="pick(s)"
          >
            <view class="sku-grade">{{ gradeName(s.grade) }}</view>
            <view class="sku-price">¥{{ s.salePrice }}</view>
            <view class="sku-stock">{{ s.stockQty > 0 ? '库存 ' + s.stockQty : '已售罄' }}</view>
          </view>
        </view>
      </view>

      <view class="block">
        <view class="block-title">书目信息</view>
        <view class="kv"><text class="k">作者</text><text class="v">{{ detail.book.author || '—' }}</text></view>
        <view class="kv"><text class="k">出版社</text><text class="v">{{ detail.book.publisher || '—' }}</text></view>
        <view class="kv"><text class="k">出版年月</text><text class="v">{{ detail.book.publishMonth || '—' }}</text></view>
        <view class="kv"><text class="k">版次</text><text class="v">{{ detail.book.edition || '—' }}</text></view>
        <view v-if="detail.book.intro" class="intro">{{ detail.book.intro }}</view>
      </view>
    </template>

    <!-- 服装：单品信息 + 瑕疵披露 -->
    <template v-if="detail.type === 'CLOTHING' && detail.clothing">
      <view class="block">
        <view class="block-title">单品信息<text class="only-tag">仅此一件</text></view>
        <view class="kv"><text class="k">唯一编码</text><text class="v">{{ detail.clothing.itemCode }}</text></view>
        <view class="kv"><text class="k">品类</text><text class="v">{{ detail.clothing.kind || '—' }}</text></view>
        <view class="kv"><text class="k">品牌</text><text class="v">{{ detail.clothing.brand || '—' }}</text></view>
        <view class="kv"><text class="k">颜色</text><text class="v">{{ detail.clothing.color || '—' }}</text></view>
        <view class="kv"><text class="k">材质</text><text class="v">{{ detail.clothing.material || '—' }}</text></view>
        <view class="kv"><text class="k">尺码</text><text class="v">{{ detail.clothing.size || '—' }}</text></view>
        <view class="kv"><text class="k">品相</text><text class="v">{{ gradeName(detail.clothing.grade) }}</text></view>
      </view>
      <view v-if="detail.clothing.flawDesc" class="block flaw">
        <view class="block-title">瑕疵披露</view>
        <view class="flaw-text">{{ detail.clothing.flawDesc }}</view>
      </view>
    </template>

    <view v-if="detail.description" class="block">
      <view class="block-title">商品描述</view>
      <view class="desc">{{ detail.description }}</view>
    </view>

    <!-- 买家评价：均分/相符率统计 + 评价列表（公开只读） -->
    <view class="block">
      <view class="block-title">
        买家评价
        <text v-if="reviewSummary.count" class="rev-stat">{{ reviewSummary.avgRating }} 分 · {{ reviewSummary.matchRate }}% 相符</text>
      </view>
      <view v-if="!reviewSummary.count" class="rev-empty">暂无评价，完成订单后欢迎晒出第一单</view>
      <template v-else>
        <view v-for="r in reviews" :key="r.id" class="rev-item">
          <view class="rev-head">
            <text class="rev-nick">{{ r.nickname }}</text>
            <text class="rev-stars">{{ '★'.repeat(r.rating) }}</text>
          </view>
          <view v-if="r.matchLevel" class="rev-match" :class="'ml-' + r.matchLevel">{{ matchLabel(r.matchLevel) }}</view>
          <view class="rev-content">{{ r.content }}</view>
          <view v-if="r.images && r.images.length" class="rev-photos">
            <image
              v-for="(img, i) in r.images"
              :key="i"
              class="rev-photo"
              :src="thumbUrl(img, 200)"
              mode="aspectFill"
              @click="previewReview(r, i)"
            />
          </view>
          <view class="rev-time">{{ formatTime(r.createdAt) }}</view>
        </view>
        <view v-if="hasMoreReviews" class="rev-more" @click="loadMoreReviews">查看更多评价</view>
      </template>
    </view>

    <view v-if="recommendations.length" class="rec-block">
      <view class="rec-head">
        <text class="rec-title">相似好物</text>
        <text class="rec-sub">同类优先 · 猜你喜欢</text>
      </view>
      <view class="rec-grid">
        <view v-for="g in recommendations" :key="g.id" class="rec-card" @click="gotoProduct(g)">
          <view class="rec-thumb">
            <GoodsCover :src="g.mainImage" :type="g.type" :title="g.title" :seed="g.id" />
            <text class="rec-badge">{{ g.type === 'CLOTHING' ? '孤品' : '二手书' }}</text>
          </view>
          <view class="rec-body">
            <view class="rec-name">{{ g.title }}</view>
            <view class="rec-price"><text class="price-symbol">¥</text><text>{{ g.price }}</text></view>
          </view>
        </view>
      </view>
    </view>

    <view class="note">二手商品非全新品，可能存在正常使用痕迹，请结合品相与描述谨慎下单。</view>
    <view class="bar-placeholder" />

    <!-- 底部操作栏 -->
    <view class="action-bar">
      <view class="cart-entry" @click="goCart">
        <view class="bag">
          <view class="bag-handle" />
        </view>
        <text class="cart-label">购物车</text>
        <text v-if="cartCount" class="cart-badge">{{ cartCount > 99 ? '99+' : cartCount }}</text>
      </view>
      <button class="btn-cart" :disabled="soldOut || busy" @click="onAddCart">加入购物车</button>
      <button class="btn-buy" :disabled="soldOut || busy" @click="buyNow">{{ soldOut ? '已售罄' : '立即购买' }}</button>
    </view>

    <!-- 分享海报弹层：canvas 2d 绘制，600px 设计稿 -->
    <view v-if="posterVisible" class="poster-mask" @click="closePoster">
      <view class="poster-sheet" @click.stop>
        <canvas id="poster-canvas" type="2d" class="poster-canvas" />
        <view class="poster-actions">
          <view class="poster-btn main" @click="savePoster">保存到相册</view>
          <view class="poster-btn plain" @click="closePoster">关闭</view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, getCurrentInstance, nextTick, ref } from 'vue'
import { onLoad, onShareAppMessage, onShareTimeline, onShow } from '@dcloudio/uni-app'
import GoodsCover from '../../components/GoodsCover.vue'
import { assetUrl, cachedPublic, notify, publicRequest, request, session, thumbUrl } from '../../request'
import { formatTime, gradeName, type Goods } from '../../utils'

type Sku = { skuId: string; grade: string; salePrice: string; stockQty: number }
type Review = { id: string; nickname: string; rating: number; content: string; images?: string[]; matchLevel: string; createdAt: string }
type ReviewPage = { items: Review[]; total: number; summary: { count: number; avgRating: number; matchRate: number } }
type Detail = {
  id: string
  type: string
  title: string
  subTitle?: string | null
  description?: string | null
  salePrice: string
  marketPrice?: string | null
  mainImage?: string | null
  soldOut?: boolean
  book?: { author?: string; publisher?: string; publishMonth?: string; edition?: string; intro?: string }
  clothing?: { itemCode: string; kind?: string; brand?: string; color?: string; material?: string; size?: string; grade?: string; flawDesc?: string }
  skus?: Sku[]
}

const detail = ref<Detail>()
const selected = ref('')
const loading = ref(true)
const busy = ref(false)
const cartCount = ref(0)
const favorited = ref(false)
const favBusy = ref(false)
const recommendations = ref<Goods[]>([])
// 买家评价：公开只读，分页加载
const reviews = ref<Review[]>([])
const reviewSummary = ref({ count: 0, avgRating: 0, matchRate: 0 })
const hasMoreReviews = ref(false)
let reviewPage = 1
const REVIEW_PAGE_SIZE = 5
let productId = ''
let ready = false

// 旧物档案：成色取当前选中 SKU（图书）或商品本身（服装），叙事化描述增强成色信任。
const GRADE_STORIES: Record<string, string> = {
  NEW: '未拆封近全新，像刚从书店走出来',
  LIKE_NEW: '只被轻轻翻过，几乎不留痕迹',
  GOOD: '有轻微使用痕迹，内页与版面完整',
  ACCEPTABLE: '陪伴过前主人很久，瑕疵已如实标注'
}
const archiveGrade = computed(() => {
  const d = detail.value
  if (!d) return ''
  if (d.type === 'BOOK') {
    const skus = d.skus || []
    const picked = skus.find(s => s.skuId === selected.value) || skus.find(s => s.stockQty > 0) || skus[0]
    return picked?.grade || ''
  }
  return d.clothing?.grade || ''
})
const gradeStory = computed(() => GRADE_STORIES[archiveGrade.value] || '品相经平台核验，瑕疵如实披露')
const savedAmount = computed(() => {
  const m = Number(detail.value?.marketPrice || 0)
  const s = Number(displayPrice.value || 0)
  const diff = m - s
  return diff > 0 ? diff.toFixed(2) : '0'
})
const savedPercent = computed(() => {
  const m = Number(detail.value?.marketPrice || 0)
  const s = Number(displayPrice.value || 0)
  return m > 0 ? Math.round(((m - s) / m) * 100) : 0
})

onLoad(async (options) => {
  if (!options?.id) { loading.value = false; return }
  productId = String(options.id)
  try { (uni as any).showShareMenu({ menus: ['shareAppMessage', 'shareTimeline'] }) } catch { /* 低版本基础库忽略 */ }
  await Promise.all([load(productId), loadCartCount(), loadFavorite(), recordView(), loadRecommendations(), loadReviews()])
  ready = true
})
onShow(() => {
  if (!ready || !productId) return
  // 从购物车/订单/其他页面返回时同步角标、收藏状态和商品最新状态（可能已售罄或改价）。
  void loadCartCount()
  if (session() && detail.value) void loadFavorite()
  else favorited.value = false
  void refreshDetail()
})
onShareAppMessage(() => {
  const d = detail.value
  const title = d ? cleanShareTitle(d.title) : '拾光集 · 旧物新生'
  return {
    title,
    path: '/pages/goods/detail?id=' + productId,
    imageUrl: d?.mainImage ? assetUrl(d.mainImage) : undefined
  }
})
onShareTimeline(() => {
  const d = detail.value
  return {
    title: d ? cleanShareTitle(d.title) : '拾光集 · 旧物新生',
    query: 'id=' + productId,
    imageUrl: d?.mainImage ? assetUrl(d.mainImage) : undefined
  }
})
function cleanShareTitle(title: string) {
  const main = title.split(/[｜|]/).slice(-1)[0]?.trim() || title
  return main.length > 30 ? main.slice(0, 30) + '…' : main
}

async function load(id: string) {
  loading.value = true
  try {
    const d = await cachedPublic<Detail>('/api/product/' + id, {}, 60000)
    detail.value = d
    const first = d.skus?.find(s => s.stockQty > 0)
    if (first) selected.value = first.skuId
  } catch (e) {
    notify(e)
  } finally {
    loading.value = false
  }
}

async function refreshDetail() {
  try {
    const d = await cachedPublic<Detail>('/api/product/' + productId, {}, 60000, { force: true })
    if (!d) return
    detail.value = d
    if (d.type === 'BOOK') {
      const keep = d.skus?.find(s => s.skuId === selected.value && s.stockQty > 0)
      if (!keep) selected.value = d.skus?.find(s => s.stockQty > 0)?.skuId || ''
    }
  } catch { /* 静默刷新失败时保留当前详情 */ }
}

async function loadCartCount() {
  if (!session()) { cartCount.value = 0; return }
  try {
    const list = await request<Array<{ quantity: number }>>('/api/cart')
    cartCount.value = (list || []).reduce((sum, it) => sum + (it.quantity || 0), 0)
  } catch { /* 角标失败不影响浏览 */ }
}

async function loadFavorite() {
  if (!session() || !productId) { favorited.value = false; return }
  try {
    const r = await request<{ favorited: boolean }>('/api/favorite/status?productId=' + productId)
    favorited.value = !!r.favorited
  } catch { favorited.value = false }
}

async function recordView() {
  if (!session() || !productId) return
  try { await request('/api/history/' + productId, 'POST') } catch { /* 足迹记录失败不影响浏览 */ }
}

async function loadRecommendations() {
  if (!productId) return
  try {
    recommendations.value = await cachedPublic<Goods[]>('/api/product/' + productId + '/recommendations', {}, 60000)
  } catch { recommendations.value = [] }
}

/* ---------- 买家评价 ---------- */
async function loadReviews() {
  if (!productId) return
  try {
    const r = await publicRequest<ReviewPage>(
      '/api/product/' + productId + '/reviews', 'GET', { page: 1, size: REVIEW_PAGE_SIZE })
    reviews.value = r.items || []
    reviewSummary.value = r.summary || { count: 0, avgRating: 0, matchRate: 0 }
    reviewPage = 1
    hasMoreReviews.value = reviews.value.length < (r.total || 0)
  } catch { reviews.value = []; reviewSummary.value = { count: 0, avgRating: 0, matchRate: 0 } }
}

async function loadMoreReviews() {
  if (!productId) return
  try {
    const r = await publicRequest<ReviewPage>(
      '/api/product/' + productId + '/reviews', 'GET', { page: reviewPage + 1, size: REVIEW_PAGE_SIZE })
    reviews.value = reviews.value.concat(r.items || [])
    reviewPage += 1
    hasMoreReviews.value = reviews.value.length < (r.total || 0)
  } catch { /* 追加失败保留已展示内容 */ }
}

function matchLabel(level: string) {
  return ({ MATCH: '与描述相符', GOOD: '超出预期', MISMATCH: '与描述不符' } as Record<string, string>)[level] || level
}

function previewReview(r: Review, idx: number) {
  const urls = (r.images || []).map(u => assetUrl(u))
  uni.previewImage({ urls, current: urls[idx] })
}

async function toggleFavorite() {
  if (favBusy.value || !detail.value) return
  if (!session()) { toastLogin(); return }
  favBusy.value = true
  try {
    const next = !favorited.value
    const r = await request<{ favorited: boolean }>(
      '/api/favorite/' + detail.value.id, next ? 'POST' : 'DELETE'
    )
    favorited.value = !!r.favorited
    uni.showToast({ title: favorited.value ? '已收藏' : '已取消收藏', icon: 'success' })
  } catch (e) {
    notify(e)
  } finally {
    favBusy.value = false
  }
}

function gotoProduct(g: Goods) {
  uni.redirectTo({ url: '/pages/goods/detail?id=' + g.id })
}

const displayPrice = computed(() => {
  const d = detail.value
  if (!d) return '0.00'
  if (d.type === 'BOOK') {
    const s = d.skus?.find(x => x.skuId === selected.value)
    if (s) return s.salePrice
    return d.skus?.filter(x => x.stockQty > 0).map(x => Number(x.salePrice)).sort((a, b) => a - b)[0]?.toFixed(2) ?? d.salePrice
  }
  return d.salePrice
})

const soldOut = computed(() => {
  const d = detail.value
  if (!d) return false
  if (typeof d.soldOut === 'boolean') return d.soldOut
  if (d.type === 'BOOK') return !!d.skus?.length && d.skus.every(s => s.stockQty <= 0)
  return false
})

function pick(s: Sku) { if (s.stockQty > 0) selected.value = s.skuId }

function preview() {
  if (!detail.value?.mainImage) return
  uni.previewImage({ urls: [assetUrl(detail.value.mainImage)] })
}

function toastLogin() {
  uni.showToast({ title: '请先登录后操作', icon: 'none' })
  setTimeout(() => uni.switchTab({ url: '/pages/mine' }), 800)
}

async function addToCart(silent = false): Promise<boolean> {
  const d = detail.value
  if (!d) return false
  if (!session()) { toastLogin(); return false }
  let skuId: string | undefined
  if (d.type === 'BOOK') {
    skuId = selected.value
    if (!skuId) { notify(new Error('请选择品相')); return false }
  }
  try {
    await request('/api/cart', 'POST', { productId: Number(d.id), skuId: skuId ? Number(skuId) : undefined, quantity: 1 })
    cartCount.value += 1
    if (!silent) uni.showToast({ title: '已加入购物车', icon: 'success' })
    return true
  } catch (e) {
    notify(e)
    return false
  }
}

async function onAddCart() {
  if (busy.value) return
  busy.value = true
  try { await addToCart() } finally { busy.value = false }
}

async function buyNow() {
  if (busy.value) return
  busy.value = true
  try {
    const ok = await addToCart(true)
    if (ok) uni.navigateTo({ url: '/pages/cart' })
  } finally { busy.value = false }
}

function goCart() { uni.navigateTo({ url: '/pages/cart' }) }
function goHome() { uni.switchTab({ url: '/pages/index' }) }

/* ---------- 分享海报：hero 入口 → 弹层 canvas 2d 绘制 → 保存相册 ---------- */
const posterVisible = ref(false)
const posterInstance = getCurrentInstance()?.proxy
let posterCanvas: any = null

function openPoster() {
  if (!detail.value) return
  posterVisible.value = true
  void preparePoster()
}

function closePoster() {
  posterVisible.value = false
  posterCanvas = null
}

// 弹层渲染后取 canvas node；首次未就绪延时 300ms 只重试一次
function queryPosterCanvas(): Promise<{ node: any; width: number; height: number }> {
  return new Promise((resolve, reject) => {
    const q = posterInstance
      ? uni.createSelectorQuery().in(posterInstance as any)
      : uni.createSelectorQuery()
    ;(q.select('#poster-canvas').fields as any)({ node: true, size: true }).exec((res: any) => {
      const r = res?.[0]
      if (r?.node) resolve(r)
      else reject(new Error('canvas node 未就绪'))
    })
  })
}

async function preparePoster() {
  try {
    await nextTick()
    let hit: { node: any; width: number; height: number }
    try {
      hit = await queryPosterCanvas()
    } catch {
      // 首次未就绪：延时 300ms 只重试一次
      await new Promise(r => setTimeout(r, 300))
      hit = await queryPosterCanvas()
    }
    posterCanvas = hit.node
    await drawPoster(hit.node, hit.width, hit.height)
  } catch {
    // 海报失败不阻塞主流程：收起弹层并提示
    closePoster()
    uni.showToast({ title: '海报生成失败，请重试', icon: 'none' })
  }
}

// 海报绘制：600x900 设计稿，canvas 实际像素乘 dpr，ctx 等比缩放绘制
async function drawPoster(node: any, cssW: number, cssH: number) {
  const d = detail.value
  if (!d) return
  const dpr = uni.getSystemInfoSync().pixelRatio || 2
  node.width = Math.round(cssW * dpr)
  node.height = Math.round(cssH * dpr)
  const ctx = node.getContext('2d')
  const scale = node.width / 600
  ctx.scale(scale, scale)

  // 米白底 + 顶部墨绿标题栏
  ctx.fillStyle = '#F5F3EC'
  ctx.fillRect(0, 0, 600, 900)
  ctx.fillStyle = '#2F5B4E'
  ctx.fillRect(0, 0, 600, 88)
  ctx.fillStyle = '#FFFFFF'
  ctx.font = 'bold 30px sans-serif'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.fillText('拾光集 · 旧物新生', 300, 45)

  // 商品标题：最多两行，超出截断省略
  ctx.textAlign = 'left'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = '#2B2A26'
  ctx.font = 'bold 26px sans-serif'
  const lines = clipLines(ctx, d.title, 552, 2)
  ctx.fillText(lines[0] || '', 24, 592)
  if (lines[1]) ctx.fillText(lines[1], 24, 630)

  // 成色胶囊（复用 gradeName + archiveGrade）
  const grade = gradeName(archiveGrade.value)
  if (grade) {
    ctx.font = '22px sans-serif'
    const bw = ctx.measureText(grade).width + 32
    pathRoundRect(ctx, 24, 660, bw, 34, 17)
    ctx.fillStyle = 'rgba(47, 91, 78, 0.1)'
    ctx.fill()
    ctx.fillStyle = '#2F5B4E'
    ctx.textBaseline = 'middle'
    ctx.fillText(grade, 40, 678)
  }

  // 拾光价大号墨绿 + 原定价灰色划线小字
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = '#2F5B4E'
  ctx.font = 'bold 28px sans-serif'
  let px = 24
  ctx.fillText('¥', px, 768)
  px += ctx.measureText('¥').width + 4
  ctx.font = 'bold 46px sans-serif'
  ctx.fillText(displayPrice.value, px, 768)
  px += ctx.measureText(displayPrice.value).width + 18
  if (d.marketPrice && Number(d.marketPrice) > 0) {
    const old = '¥' + d.marketPrice
    ctx.font = '22px sans-serif'
    ctx.fillStyle = '#9A9384'
    ctx.fillText(old, px, 762)
    const ow = ctx.measureText(old).width
    ctx.strokeStyle = '#9A9384'
    ctx.lineWidth = 1.5
    ctx.beginPath()
    ctx.moveTo(px, 754)
    ctx.lineTo(px + ow, 754)
    ctx.stroke()
  }

  // 底部小字
  ctx.fillStyle = '#9A9384'
  ctx.font = '18px sans-serif'
  ctx.textAlign = 'center'
  ctx.fillText('二手好物 · 品相核验 · 拾光集', 300, 858)

  // 主图：下载后居中 contain 绘制；失败画占位底色跳过（先画文字后补图，弹层秒开）
  const photo = d.mainImage ? await loadPosterImage(node, assetUrl(d.mainImage)) : null
  if (photo) {
    const ratio = Math.min(552 / photo.width, 416 / photo.height)
    const dw = photo.width * ratio
    const dh = photo.height * ratio
    ctx.drawImage(photo.img, 24 + (552 - dw) / 2, 112 + (416 - dh) / 2, dw, dh)
  } else {
    ctx.fillStyle = '#EAE5D8'
    ctx.fillRect(24, 112, 552, 416)
    ctx.fillStyle = '#9A9384'
    ctx.font = '24px sans-serif'
    ctx.textBaseline = 'middle'
    ctx.fillText('· 二手好物 ·', 300, 320)
  }
}

// 保存到相册：导出临时图 → 存相册；拒绝授权时引导去设置
async function savePoster() {
  const node = posterCanvas
  if (!node) {
    uni.showToast({ title: '海报生成失败，请重试', icon: 'none' })
    return
  }
  try {
    const filePath = await new Promise<string>((resolve, reject) => {
      ;(uni as any).canvasToTempFilePath({
        canvas: node,
        success: (r: any) => resolve(r.tempFilePath),
        fail: (e: any) => reject(e)
      })
    })
    await new Promise<void>((resolve, reject) => {
      uni.saveImageToPhotosAlbum({
        filePath,
        success: () => resolve(),
        fail: (e: any) => reject(e)
      })
    })
    uni.showToast({ title: '已保存到相册', icon: 'success' })
  } catch (e: any) {
    if (/auth|deny|denied/i.test(String(e?.errMsg || ''))) {
      uni.showModal({
        title: '无法保存到相册',
        content: '保存海报需要相册权限，请在设置中开启后重试',
        confirmText: '去设置',
        success: (r) => { if (r.confirm) uni.openSetting() }
      })
    } else {
      uni.showToast({ title: '保存失败，请重试', icon: 'none' })
    }
  }
}

// 下载并解码主图：任一步失败返回 null，海报画占位
function loadPosterImage(node: any, src: string): Promise<{ img: any; width: number; height: number } | null> {
  return new Promise(resolve => {
    uni.getImageInfo({
      src,
      success: async (info) => {
        const img: any = await new Promise(r => {
          const im = node.createImage()
          im.onload = () => r(im)
          im.onerror = () => r(null)
          im.src = info.path
        })
        resolve(img ? { img, width: info.width, height: info.height } : null)
      },
      fail: () => resolve(null)
    })
  })
}

// 按最大宽度折行，超出 maxLines 以省略号截断
function clipLines(ctx: any, text: string, maxWidth: number, maxLines: number): string[] {
  const lines: string[] = []
  let line = ''
  let overflow = false
  for (const ch of String(text || '')) {
    if (line && ctx.measureText(line + ch).width > maxWidth) {
      lines.push(line)
      line = ch
      if (lines.length >= maxLines) { overflow = true; break }
    } else {
      line += ch
    }
  }
  if (line && lines.length < maxLines) lines.push(line)
  else if (line) overflow = true
  if (overflow && lines.length) {
    lines[lines.length - 1] = lines[lines.length - 1].slice(0, -1) + '…'
  }
  return lines
}

// 圆角矩形路径（canvas 2d 无内置圆角矩形）
function pathRoundRect(ctx: any, x: number, y: number, w: number, h: number, r: number) {
  ctx.beginPath()
  ctx.moveTo(x + r, y)
  ctx.arcTo(x + w, y, x + w, y + h, r)
  ctx.arcTo(x + w, y + h, x, y + h, r)
  ctx.arcTo(x, y + h, x, y, r)
  ctx.arcTo(x, y, x + w, y, r)
  ctx.closePath()
}
</script>

<style scoped>
.detail { padding-bottom: 30rpx; }
.media-sk { width: 100%; height: 640rpx; border-radius: 0; }

.hero-media { position: relative; width: 750rpx; height: 640rpx; background: #EAE5D8; }
.hero-badge {
  position: absolute;
  left: 24rpx;
  top: 24rpx;
  padding: 8rpx 22rpx;
  border-radius: 999rpx;
  background: rgba(36, 74, 63, 0.86);
  color: #FFFFFF;
  font-size: 22rpx;
  letter-spacing: 1rpx;
}
.hero-fav {
  position: absolute;
  right: 24rpx;
  top: 24rpx;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 6rpx;
  padding: 10rpx 22rpx;
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.92);
  color: var(--brand-deep);
  font-size: 23rpx;
  box-shadow: 0 4rpx 14rpx rgba(28, 26, 22, 0.12);
}
.hero-fav.on { background: var(--brand); color: #FFFFFF; }
.hero-fav-icon { font-size: 26rpx; line-height: 1; }
/* 海报入口：样式与收藏胶囊一致，挂在收藏下方 */
.hero-poster {
  position: absolute;
  right: 24rpx;
  top: 104rpx;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 6rpx;
  padding: 10rpx 22rpx;
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.92);
  color: var(--brand-deep);
  font-size: 23rpx;
  box-shadow: 0 4rpx 14rpx rgba(28, 26, 22, 0.12);
}
.hero-poster:active { opacity: 0.85; }
.hero-poster-icon { font-size: 26rpx; line-height: 1; }
/* 客服入口：与海报胶囊同款，挂在海报下方 */
.hero-contact {
  position: absolute;
  right: 24rpx;
  top: 184rpx;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 6rpx;
  margin: 0;
  padding: 10rpx 22rpx;
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.92);
  color: var(--brand-deep);
  font-size: 23rpx;
  line-height: 1.4;
  box-shadow: 0 4rpx 14rpx rgba(28, 26, 22, 0.12);
}
.hero-contact::after { border: none; }
.hero-soldout {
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
  font-size: 40rpx;
  letter-spacing: 8rpx;
}

.panel {
  position: relative;
  margin-top: -32rpx;
  padding: 32rpx 28rpx 28rpx;
  background: var(--bg);
  border-radius: 32rpx 32rpx 0 0;
}
.price-row { display: flex; align-items: baseline; gap: 16rpx; flex-wrap: wrap; }
.price.big .price-num { font-size: 52rpx; }
.price.big .price-symbol { font-size: 28rpx; }
.price.big { line-height: 1; }
.share-link { margin-left: auto; font-size: 24rpx; color: var(--brand); }
.goods-title { font-size: 36rpx; font-weight: 700; line-height: 1.45; margin-top: 16rpx; color: var(--text); word-break: break-all; }
.goods-subtitle { margin-top: 10rpx; font-size: 26rpx; color: var(--text-2); }

.assure-row {
  display: flex;
  justify-content: space-between;
  margin-top: 24rpx;
  padding: 18rpx 22rpx;
  border-radius: 20rpx;
  background: var(--card);
  box-shadow: var(--shadow);
}
.assure { display: flex; align-items: center; gap: 8rpx; font-size: 24rpx; color: var(--text-2); }
.assure-dot {
  width: 30rpx;
  height: 30rpx;
  line-height: 30rpx;
  text-align: center;
  border-radius: 50%;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 20rpx;
}

.block {
  margin: 24rpx 28rpx 0;
  padding: 28rpx;
  background: var(--card);
  border-radius: var(--radius);
  box-shadow: var(--shadow);
}
.block-title { font-size: 30rpx; font-weight: 700; margin-bottom: 18rpx; color: var(--text); }
.only-tag {
  margin-left: 16rpx;
  font-size: 22rpx;
  font-weight: 400;
  padding: 4rpx 16rpx;
  border-radius: 999rpx;
  background: var(--accent-soft);
  color: var(--accent);
}
.kv { display: flex; justify-content: space-between; gap: 24rpx; padding: 14rpx 0; border-bottom: 1rpx solid var(--line); font-size: 27rpx; }
.kv:last-child { border-bottom: none; }
.kv .k { color: var(--text-2); flex-shrink: 0; }
.kv .v { color: var(--text); text-align: right; word-break: break-all; }
.intro { margin-top: 16rpx; color: var(--text-2); font-size: 26rpx; line-height: 1.75; }

.skus { display: flex; flex-wrap: wrap; gap: 16rpx; }
.sku {
  width: calc(33.33% - 11rpx);
  box-sizing: border-box;
  padding: 20rpx 10rpx;
  text-align: center;
  border-radius: 20rpx;
  background: var(--bg);
  border: 2rpx solid transparent;
}
.sku.selected { border-color: var(--brand); background: var(--brand-soft); }
.sku.soldout { opacity: 0.4; }
.sku-grade { font-size: 27rpx; font-weight: 700; color: var(--text); }
.sku-price { font-size: 28rpx; font-weight: 700; color: var(--accent); margin: 6rpx 0; }
.sku-stock { font-size: 21rpx; color: var(--text-3); }

.flaw { background: var(--accent-soft); box-shadow: none; }
.flaw .block-title { color: var(--accent); }
.flaw-text { font-size: 27rpx; color: #7A4A2A; line-height: 1.7; }

.desc { color: var(--text-2); font-size: 26rpx; line-height: 1.8; white-space: pre-wrap; }

/* 买家评价 */
.rev-stat {
  margin-left: 16rpx;
  font-size: 22rpx;
  font-weight: 400;
  padding: 4rpx 16rpx;
  border-radius: 999rpx;
  background: var(--brand-soft);
  color: var(--brand);
  vertical-align: 4rpx;
}
.rev-empty { font-size: 25rpx; color: var(--text-3); line-height: 1.7; }
.rev-item { padding: 20rpx 0; border-bottom: 1rpx solid var(--line); }
.rev-item:last-of-type { border-bottom: none; }
.rev-head { display: flex; align-items: center; justify-content: space-between; }
.rev-nick { font-size: 26rpx; font-weight: 600; color: var(--text); }
.rev-stars { font-size: 26rpx; color: var(--accent); letter-spacing: 2rpx; }
.rev-match { display: inline-block; margin-top: 10rpx; padding: 3rpx 16rpx; border-radius: 999rpx; font-size: 21rpx; }
.rev-match.ml-MATCH, .rev-match.ml-GOOD { background: var(--brand-soft); color: var(--brand); }
.rev-match.ml-MISMATCH { background: var(--accent-soft); color: var(--accent); }
.rev-content { margin-top: 12rpx; font-size: 26rpx; color: var(--text); line-height: 1.7; word-break: break-all; }
.rev-photos { display: flex; flex-wrap: wrap; gap: 12rpx; margin-top: 14rpx; }
.rev-photo { width: 152rpx; height: 152rpx; border-radius: 14rpx; background: #EAE5D8; }
.rev-time { margin-top: 12rpx; font-size: 21rpx; color: var(--text-3); }
.rev-more { padding: 20rpx 0 4rpx; text-align: center; font-size: 25rpx; color: var(--brand); }
.note { margin: 28rpx 32rpx 0; font-size: 22rpx; color: var(--text-3); line-height: 1.7; text-align: center; }

.rec-block { margin: 36rpx 28rpx 0; }
.rec-head { display: flex; align-items: baseline; justify-content: space-between; padding: 0 4rpx 18rpx; }
.rec-title { font-size: 30rpx; font-weight: 700; color: var(--text); }
.rec-sub { font-size: 22rpx; color: var(--text-3); }
.rec-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20rpx; }
.rec-card { background: var(--card); border-radius: 22rpx; overflow: hidden; box-shadow: var(--shadow); }
.rec-card:active { opacity: 0.88; }
.rec-thumb { position: relative; width: 100%; height: 280rpx; background: #EAE5D8; }
.rec-badge {
  position: absolute;
  left: 12rpx;
  top: 12rpx;
  padding: 3rpx 14rpx;
  border-radius: 999rpx;
  background: rgba(36, 74, 63, 0.86);
  color: #FFFFFF;
  font-size: 19rpx;
}
.rec-body { padding: 14rpx 16rpx 18rpx; }
.rec-name {
  font-size: 25rpx;
  line-height: 1.42;
  color: var(--text);
  height: 72rpx;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  word-break: break-all;
}
.rec-price { display: flex; align-items: baseline; margin-top: 8rpx; color: var(--accent); font-weight: 700; font-size: 30rpx; }
.rec-price .price-symbol { font-size: 21rpx; }

.cart-entry {
  position: relative;
  width: 108rpx;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  color: var(--text-2);
  flex-shrink: 0;
}
.bag {
  position: relative;
  width: 38rpx;
  height: 32rpx;
  border-radius: 8rpx;
  background: var(--brand-deep);
  margin-top: 12rpx;
}
.bag-handle {
  position: absolute;
  left: 50%;
  top: -14rpx;
  width: 20rpx;
  height: 18rpx;
  margin-left: -10rpx;
  border: 3rpx solid var(--brand-deep);
  border-bottom: none;
  border-radius: 12rpx 12rpx 0 0;
  box-sizing: border-box;
}
.cart-label { font-size: 20rpx; margin-top: 4rpx; }
.cart-badge {
  position: absolute;
  top: -4rpx;
  right: 8rpx;
  min-width: 30rpx;
  height: 30rpx;
  line-height: 30rpx;
  padding: 0 8rpx;
  border-radius: 999rpx;
  background: var(--accent);
  color: #FFFFFF;
  font-size: 18rpx;
  text-align: center;
  box-sizing: border-box;
}
.btn-cart, .btn-buy {
  flex: 1;
  height: 82rpx;
  line-height: 82rpx;
  padding: 0;
  margin: 0;
  font-size: 28rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.btn-cart { background: var(--brand-soft); color: var(--brand); }
.btn-buy { background: var(--brand-deep); color: #FFFFFF; }
.btn-cart[disabled], .btn-buy[disabled] { opacity: 0.5; }
/* 旧物档案 */
.archive-tag {
  margin-left: 12rpx;
  padding: 2rpx 12rpx;
  border-radius: 999rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 18rpx;
  font-weight: 400;
  vertical-align: 4rpx;
}
.archive-price { display: flex; align-items: center; gap: 16rpx; margin: 6rpx 0 16rpx; }
.ap-item { display: flex; flex-direction: column; gap: 4rpx; }
.ap-k { font-size: 20rpx; color: var(--text-3); }
.ap-v { font-size: 28rpx; font-weight: 700; color: var(--text); }
.ap-v.muted { color: var(--text-3); font-weight: 400; font-size: 26rpx; text-decoration: line-through; }
.ap-v.brand { color: var(--brand); }
.ap-arrow { font-size: 24rpx; color: var(--text-3); }
.ap-save {
  margin-left: auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2rpx;
  padding: 8rpx 18rpx;
  border-radius: 14rpx;
  background: var(--brand-soft);
}
.ap-save-num { font-size: 24rpx; font-weight: 700; color: var(--brand); }
.ap-save-pct { font-size: 18rpx; color: var(--brand); opacity: 0.8; }
.archive-grade { display: flex; align-items: baseline; gap: 12rpx; margin-bottom: 10rpx; }
.archive-grade-label {
  flex-shrink: 0;
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 22rpx;
  font-weight: 600;
}
.archive-grade-story { font-size: 22rpx; color: var(--text-2); line-height: 1.5; }
.archive-note {
  font-size: 20rpx;
  color: var(--text-3);
  margin-top: 8rpx;
  padding-top: 10rpx;
  border-top: 1rpx dashed var(--line);
}

/* 分享海报弹层 */
.poster-mask {
  position: fixed;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: 99;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(28, 26, 22, 0.6);
}
.poster-sheet { display: flex; flex-direction: column; align-items: center; }
.poster-canvas {
  width: 600rpx;
  height: 900rpx;
  background: #F5F3EC;
  border-radius: 12rpx;
  box-shadow: 0 16rpx 48rpx rgba(28, 26, 22, 0.3);
}
.poster-actions { display: flex; gap: 24rpx; margin-top: 36rpx; }
.poster-btn {
  min-width: 220rpx;
  height: 76rpx;
  line-height: 76rpx;
  padding: 0 36rpx;
  border-radius: 999rpx;
  text-align: center;
  font-size: 27rpx;
  font-weight: 600;
}
.poster-btn.main { background: var(--brand-deep); color: #FFFFFF; }
.poster-btn.plain { background: rgba(255, 255, 255, 0.94); color: var(--text); }
.poster-btn:active { opacity: 0.85; }
</style>
