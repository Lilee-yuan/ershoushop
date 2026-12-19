<template>
  <view class="home">
    <!-- 搜索入口 -->
    <view class="top">
      <navigator url="/pages/search" hover-class="none">
        <view class="search-entry">
          <view class="search-icon">
            <view class="search-icon__circle" />
            <view class="search-icon__handle" />
          </view>
          <text class="search-placeholder">搜一搜：旧书 / 外套 / 品牌</text>
          <text class="search-go">搜索</text>
        </view>
      </navigator>
    </view>

    <!-- 骨架屏：首屏无缓存时展示 -->
    <view v-if="loading" class="wrap">
      <view class="sk banner-sk" />
      <view class="sk daily-sk" />
      <view class="cat-skeleton">
        <view v-for="n in 2" :key="n" class="sk cat-sk" />
      </view>
      <view class="section-head"><view class="sk" style="width: 180rpx; height: 36rpx" /></view>
      <view class="grid">
        <view v-for="n in 4" :key="n" class="sk-card">
          <view class="sk sk-thumb" />
          <view class="sk sk-line" />
          <view class="sk sk-line short" />
        </view>
      </view>
    </view>

    <template v-else>
      <view v-if="notices.length" class="notice-bar">
        <text class="notice-tag">公告</text>
        <swiper
          v-if="notices.length > 1"
          class="notice-swiper"
          vertical
          circular
          autoplay
          :interval="3800"
          :duration="400"
        >
          <swiper-item v-for="n in notices" :key="n.id || n.content">
            <view class="notice-text">{{ n.content }}</view>
          </swiper-item>
        </swiper>
        <view v-else class="notice-text">{{ notices[0].content }}</view>
      </view>

      <swiper
        v-if="banners.length"
        class="banner"
        circular
        autoplay
        :interval="4200"
        :duration="420"
        indicator-dots
        indicator-color="rgba(255,255,255,0.4)"
        indicator-active-color="#FFFFFF"
      >
        <swiper-item v-for="b in banners" :key="b.id || b.title" @click="onBanner(b)">
          <view class="banner-card" :class="b.tone">
            <view class="banner-tag">{{ b.tag }}</view>
            <view class="banner-title">{{ b.title }}</view>
            <view class="banner-sub">{{ b.subtitle }}</view>
            <view class="banner-cta">{{ b.cta }} ›</view>
          </view>
        </swiper-item>
      </swiper>

      <view class="wrap home-body">
        <!-- 今日拾光：一期一物，杂志感大图卡 -->
        <view v-if="dailyGoods" class="daily-card" @click="dailyGoods && gotoDetail(dailyGoods)">
          <view class="daily-cover">
            <GoodsCover
              :src="dailyGoods.mainImage"
              :type="dailyGoods.type"
              :title="dailyGoods.title"
              :seed="dailyGoods.id"
              full
            />
            <text class="daily-tag">今日拾光</text>
          </view>
          <view class="daily-body">
            <view class="daily-title">{{ dailyGoods.title }}</view>
            <view class="daily-foot">
              <view class="daily-price">
                <text class="daily-price-label">拾光价</text>
                <text class="daily-price-num">¥{{ dailyGoods.price }}</text>
              </view>
              <text class="daily-more">进店细看 ›</text>
            </view>
          </view>
        </view>

        <!-- 分类入口 -->
        <view class="cat-strip" v-if="categories.length">
          <view
            v-for="(c, i) in categories"
            :key="c.id"
            class="cat-card"
            :class="'cat-tone-' + (i % 2)"
            @click="gotoCategory(c)"
          >
            <view class="cat-glyph">{{ c.name.slice(0, 1) }}</view>
            <view class="cat-info">
              <view class="cat-name">{{ c.name }}</view>
              <view class="cat-sub">{{ childNames(c) }}</view>
            </view>
          </view>
        </view>

        <!-- 拾光回声：近 7 天回收数据信任条，无数据时展示兜底文案 -->
        <view class="echo-bar">
          <template v-if="echoItems.length">
            <view v-for="it in echoItems" :key="it.label" class="echo-item">
              <text class="echo-num">{{ it.num }}</text>
              <text class="echo-label">{{ it.label }}</text>
            </view>
          </template>
          <text v-else class="echo-fallback">质检后估价 · 确认即结算</text>
        </view>

        <!-- 回收入口 -->
        <navigator url="/pages/recycle/create" open-type="switchTab" hover-class="none">
          <view class="recycle">
            <view class="recycle-main">
              <view class="recycle-title">旧书旧衣 · 有偿回收</view>
              <view class="recycle-sub">上门取件 / 快递寄卖 · 质检后估价结算</view>
            </view>
            <view class="recycle-go">去估价</view>
          </view>
        </navigator>

        <!-- 热销 -->
        <view class="section-head">
          <text class="section-title">热销好物</text>
          <text class="section-more" @click="goSearch">查看全部 ›</text>
        </view>
        <view v-if="hot.length" class="grid">
          <view v-for="g in hot" :key="g.id" class="goods-card" @click="gotoDetail(g)">
            <view class="goods-thumb">
              <GoodsCover :src="g.mainImage" :type="g.type" :title="g.title" :seed="g.id" />
              <text class="goods-badge">{{ g.type === 'CLOTHING' ? '孤品' : '好书' }}</text>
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
        <view v-else class="empty small">
          <view class="empty-circle">书</view>
          <view class="empty-title">暂无热销商品</view>
        </view>

        <!-- 新上架 -->
        <view class="section-head">
          <text class="section-title">新上架</text>
          <text class="section-more" @click="goSearch">查看全部 ›</text>
        </view>
        <view v-if="newest.length" class="grid">
          <view v-for="g in newest" :key="g.id" class="goods-card" @click="gotoDetail(g)">
            <view class="goods-thumb">
              <GoodsCover :src="g.mainImage" :type="g.type" :title="g.title" :seed="g.id" />
              <text class="goods-badge">{{ g.type === 'CLOTHING' ? '孤品' : '好书' }}</text>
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
        <view v-else class="empty small">
          <view class="empty-circle">衣</view>
          <view class="empty-title">暂无新上架商品</view>
        </view>

        <view class="foot-note">拾光集 · 让闲置好物被再次看见</view>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app'
import GoodsCover from '../components/GoodsCover.vue'
import { cachedPublic, peekCached, notify } from '../request'
import {
  DEFAULT_BANNERS, DEFAULT_NOTICES, OPS_PATH,
  type Cat, type Goods, type OpsBanner, type OpsContent, type OpsNotice
} from '../utils'

type Home = { categories: Cat[]; hot: Goods[]; newest: Goods[] }
/** 拾光回声：近 7 天回收统计（公开接口，均价无数据时为 null） */
type OpsEcho = { recycleCount: number; bookAvg: number | null; clothingAvg: number | null }

const HOME_PATH = '/api/product/home'
const ECHO_PATH = '/api/ops/echo'
const cachedHome = peekCached<Home>(HOME_PATH)
const cachedOps = peekCached<OpsContent>(OPS_PATH)
const categories = ref<Cat[]>(cachedHome?.categories || [])
const hot = ref<Goods[]>(cachedHome?.hot || [])
const newest = ref<Goods[]>(cachedHome?.newest || [])
const banners = ref<OpsBanner[]>(cachedOps?.banners || DEFAULT_BANNERS)
const notices = ref<OpsNotice[]>(cachedOps?.notices || DEFAULT_NOTICES)
const echo = ref<OpsEcho | null>(peekCached<OpsEcho>(ECHO_PATH) || null)
const loading = ref(!cachedHome && !cachedOps)
let loaded = !!cachedHome

/** 今日拾光：无专门推荐接口，取热销第一件，缺省退回新上架第一件 */
const dailyGoods = computed(() => hot.value[0] || newest.value[0] || null)

/** 拾光回声展示项：剔除无效/空数据，全部为空时由模板展示兜底文案 */
const echoItems = computed(() => {
  const d = echo.value
  if (!d) return []
  const items: { num: string; label: string }[] = []
  const count = Number(d.recycleCount)
  if (Number.isFinite(count) && count > 0) items.push({ num: String(count), label: '件旧物重获新生' })
  if (d.bookAvg != null && Number.isFinite(Number(d.bookAvg))) {
    items.push({ num: '¥' + Number(d.bookAvg).toFixed(2), label: '图书均价' })
  }
  if (d.clothingAvg != null && Number.isFinite(Number(d.clothingAvg))) {
    items.push({ num: '¥' + Number(d.clothingAvg).toFixed(2), label: '服装均价' })
  }
  return items
})

async function load(force = false) {
  if (!loaded) loading.value = true
  try {
    const [home, ops, echoData] = await Promise.all([
      cachedPublic<Home>(HOME_PATH, {}, 60000, { force, persist: true }),
      // 运营位读取失败时保留缓存/默认值，不影响首页商品展示
      cachedPublic<OpsContent>(OPS_PATH, {}, 60000, { force, persist: true }).catch(() => null),
      // 拾光回声读取失败时保留原值走兜底文案，不阻塞首页加载
      cachedPublic<OpsEcho>(ECHO_PATH, {}, 60000, { force, persist: true }).catch(() => null)
    ])
    categories.value = home.categories || []
    hot.value = home.hot || []
    newest.value = home.newest || []
    if (ops) {
      banners.value = Array.isArray(ops.banners) ? ops.banners : DEFAULT_BANNERS
      notices.value = Array.isArray(ops.notices) ? ops.notices : DEFAULT_NOTICES
    }
    if (echoData) echo.value = echoData
    loaded = true
  } catch (e) {
    if (!loaded) notify(e)
  } finally {
    loading.value = false
  }
}

onShow(() => { load(); ensurePrivacyConsent() })
onPullDownRefresh(async () => {
  await load(true)
  uni.stopPullDownRefresh()
})

const PRIVACY_KEY = 'mall-privacy-agreed'
let privacyChecked = false
/** 首次启动提示阅读协议与隐私政策；同意后本地记录，下次启动不再重复弹出。 */
function ensurePrivacyConsent() {
  if (privacyChecked) return
  privacyChecked = true
  try { if (uni.getStorageSync(PRIVACY_KEY)) return } catch { return }
  uni.showModal({
    title: '欢迎使用拾光集',
    content: '请阅读并同意《用户协议》和《隐私政策》，我们仅收集为您提供服务所必需的信息。',
    confirmText: '同意并继续',
    cancelText: '查看协议',
    success(res) {
      if (res.confirm) {
        try { uni.setStorageSync(PRIVACY_KEY, Date.now()) } catch { /* 存储不可用时本次会话内不再提示 */ }
      } else if (res.cancel) {
        uni.navigateTo({ url: '/pages/agreement?type=privacy' })
      }
    }
  })
}

function childNames(c: Cat) {
  const names = (c.children || []).map(x => x.name)
  return names.length ? names.slice(0, 3).join(' · ') : '精选好物'
}
function onBanner(b: OpsBanner) {
  if (!b.linkUrl) return
  const fail = () => uni.showToast({ title: '页面暂不可用', icon: 'none' })
  if (b.tab) uni.switchTab({ url: b.linkUrl, fail })
  else uni.navigateTo({ url: b.linkUrl, fail })
}
function gotoDetail(g: Goods) { uni.navigateTo({ url: '/pages/goods/detail?id=' + g.id }) }
function gotoCategory(c: Cat) {
  uni.navigateTo({ url: '/pages/search?categoryId=' + c.id + '&name=' + encodeURIComponent(c.name) })
}
function goSearch() { uni.navigateTo({ url: '/pages/search' }) }
</script>

<style scoped>
.home { padding-bottom: 24rpx; }
.top { padding: 16rpx 28rpx 4rpx; }
.search-entry {
  display: flex;
  align-items: center;
  gap: 14rpx;
  height: 76rpx;
  padding: 0 12rpx 0 26rpx;
  background: var(--card);
  border-radius: 999rpx;
  box-shadow: var(--shadow);
}
.search-icon { position: relative; width: 30rpx; height: 30rpx; flex-shrink: 0; }
.search-icon__circle {
  width: 22rpx;
  height: 22rpx;
  border: 3rpx solid var(--text-3);
  border-radius: 50%;
}
.search-icon__handle {
  position: absolute;
  right: 0;
  bottom: 0;
  width: 12rpx;
  height: 3rpx;
  background: var(--text-3);
  transform: rotate(45deg);
  border-radius: 2rpx;
}
.search-placeholder { flex: 1; font-size: 26rpx; color: var(--text-3); }
.search-go {
  padding: 8rpx 26rpx;
  background: var(--brand);
  color: #FFFFFF;
  font-size: 24rpx;
  border-radius: 999rpx;
}

.banner { height: 300rpx; margin: 20rpx 28rpx 0; border-radius: 28rpx; overflow: hidden; }
.notice-bar {
  display: flex;
  align-items: center;
  gap: 12rpx;
  height: 68rpx;
  margin: 20rpx 28rpx 0;
  padding: 0 20rpx;
  background: var(--brand-soft, #EAF1EC);
  border-radius: 20rpx;
  overflow: hidden;
}
.notice-tag {
  flex-shrink: 0;
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  background: var(--brand, #2F5B4E);
  color: #FFFFFF;
  font-size: 20rpx;
  font-weight: 600;
  letter-spacing: 1rpx;
}
.notice-swiper { flex: 1; height: 68rpx; }
.notice-text {
  flex: 1;
  height: 68rpx;
  line-height: 68rpx;
  font-size: 24rpx;
  color: var(--text-2, #5B635C);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.banner-card {
  height: 100%;
  padding: 34rpx 36rpx;
  color: #FBF7EC;
  display: flex;
  flex-direction: column;
  justify-content: center;
  position: relative;
  overflow: hidden;
}
.banner-card::after {
  content: '';
  position: absolute;
  right: -70rpx;
  top: -60rpx;
  width: 280rpx;
  height: 280rpx;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.1);
}
.b-green { background: linear-gradient(135deg, #2F5B4E 0%, #4E7A6B 100%); }
.b-clay { background: linear-gradient(135deg, #9C5A33 0%, #C98A5E 100%); }
.b-ink { background: linear-gradient(135deg, #3D4A5C 0%, #66758B 100%); }
.banner-tag { font-size: 22rpx; opacity: 0.82; letter-spacing: 2rpx; }
.banner-title { font-size: 42rpx; font-weight: 700; margin: 10rpx 0 8rpx; letter-spacing: 2rpx; }
.banner-sub { font-size: 24rpx; opacity: 0.85; }
.banner-cta {
  position: absolute;
  right: 32rpx;
  bottom: 30rpx;
  font-size: 24rpx;
  padding: 8rpx 24rpx;
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.2);
  z-index: 1;
}

.home-body { padding-top: 24rpx; }
.cat-strip { display: flex; gap: 20rpx; }
.cat-card {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding: 22rpx;
  border-radius: 24rpx;
  background: var(--card);
  box-shadow: var(--shadow);
}
.cat-glyph {
  width: 76rpx;
  height: 76rpx;
  border-radius: 22rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 34rpx;
  font-weight: 700;
  font-family: "Songti SC", serif;
  color: #FFFFFF;
  flex-shrink: 0;
}
.cat-tone-0 .cat-glyph { background: linear-gradient(145deg, #4F7466, #2F5B4E); }
.cat-tone-1 .cat-glyph { background: linear-gradient(145deg, #C98A5E, #A8623A); }
.cat-name { font-size: 30rpx; font-weight: 700; color: var(--text); }
.cat-sub { margin-top: 4rpx; font-size: 22rpx; color: var(--text-3); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; max-width: 180rpx; }

.recycle {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 24rpx;
  padding: 28rpx 30rpx;
  border-radius: 24rpx;
  background: linear-gradient(120deg, #244A3F 0%, #3A6657 100%);
  color: #FBF7EC;
  box-shadow: var(--shadow);
}
.recycle-title { font-size: 32rpx; font-weight: 700; letter-spacing: 1rpx; }
.recycle-sub { margin-top: 8rpx; font-size: 22rpx; opacity: 0.82; }
.recycle-go {
  flex-shrink: 0;
  padding: 12rpx 28rpx;
  border-radius: 999rpx;
  background: #FBF7EC;
  color: var(--brand-deep);
  font-size: 24rpx;
  font-weight: 600;
}

.foot-note { text-align: center; color: var(--text-3); font-size: 22rpx; padding: 36rpx 0 16rpx; letter-spacing: 1rpx; }
.empty.small { padding: 40rpx 0; }

/* 今日拾光：杂志感大图卡（米白底、墨绿描边） */
.daily-card {
  background: var(--card);
  border: 2rpx solid var(--brand);
  border-radius: 28rpx;
  overflow: hidden;
  box-shadow: var(--shadow);
}
.daily-card:active { opacity: 0.92; }
.daily-cover { position: relative; height: 420rpx; }
.daily-tag {
  position: absolute;
  left: 20rpx;
  top: 20rpx;
  padding: 6rpx 20rpx;
  background: var(--bg, #F5F3EC);
  border: 2rpx solid var(--brand);
  color: var(--brand);
  font-size: 22rpx;
  letter-spacing: 2rpx;
  border-radius: 999rpx;
}
.daily-body { padding: 22rpx 26rpx 26rpx; }
.daily-title {
  font-size: 32rpx;
  font-weight: 700;
  color: var(--text);
  letter-spacing: 1rpx;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.daily-foot { display: flex; align-items: baseline; justify-content: space-between; margin-top: 16rpx; }
.daily-price { display: flex; align-items: baseline; gap: 12rpx; }
.daily-price-label { font-size: 22rpx; color: var(--text-3); letter-spacing: 2rpx; }
.daily-price-num { font-size: 38rpx; font-weight: 700; color: var(--brand); }
.daily-more { font-size: 22rpx; color: var(--text-2); }

/* 拾光回声：回收数据信任条（米白卡、墨绿数字） */
.echo-bar {
  display: flex;
  align-items: center;
  justify-content: space-around;
  margin-top: 24rpx;
  padding: 22rpx 12rpx;
  background: var(--card);
  border-radius: 24rpx;
  box-shadow: var(--shadow);
}
.echo-item { flex: 1; display: flex; flex-direction: column; align-items: center; gap: 6rpx; }
.echo-item + .echo-item { border-left: 2rpx solid var(--line); }
.echo-num { font-size: 34rpx; font-weight: 700; color: var(--brand); letter-spacing: 1rpx; }
.echo-label { font-size: 22rpx; color: var(--text-3); letter-spacing: 1rpx; }
.echo-fallback { font-size: 24rpx; color: var(--text-2); letter-spacing: 2rpx; }

/* 骨架 */
.banner-sk { height: 300rpx; border-radius: 28rpx; margin: 20rpx 28rpx 0; }
.daily-sk { height: 590rpx; border-radius: 28rpx; margin-top: 24rpx; }
.cat-skeleton { display: flex; gap: 20rpx; margin-top: 24rpx; }
.cat-sk { flex: 1; height: 120rpx; border-radius: 24rpx; }
</style>
