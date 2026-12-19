<template>
  <view class="review-create">
    <!-- 骨架 -->
    <view v-if="loading" class="wrap">
      <view class="sk" style="height: 200rpx; border-radius: 24rpx; margin-bottom: 24rpx" />
      <view class="sk" style="height: 420rpx; border-radius: 24rpx" />
    </view>

    <template v-else-if="order">
      <!-- 商品信息 -->
      <view class="card goods-card">
        <view class="goods-row">
          <view class="goods-thumbs" v-if="order.items && order.items.length">
            <view v-for="(it, idx) in order.items.slice(0, 3)" :key="idx" class="g-thumb">
              <GoodsCover :src="it.image" :type="it.type" :title="it.title" :seed="order.id + '-' + idx" />
            </view>
          </view>
          <view class="goods-info">
            <view class="goods-title">
              {{ order.items && order.items.length ? order.items[0].title : '订单评价' }}
              {{ order.items && order.items.length > 1 ? ' 等' : '' }}
            </view>
            <view class="goods-meta">确认收货后，晒出你的拾光体验</view>
          </view>
        </view>
      </view>

      <!-- 已评价：只读回显 -->
      <view v-if="reviewed" class="card form-card">
        <view class="form-label">已完成评价</view>
        <view class="stars ro-stars">{{ '★'.repeat(review.rating) }}<text class="stars-dim">{{ '★'.repeat(5 - review.rating) }}</text></view>
        <view class="ro-match" :class="'ml-' + review.matchLevel">{{ matchLabel(review.matchLevel) }}</view>
        <view class="ro-content">{{ review.content }}</view>
        <view v-if="review.images && review.images.length" class="photos">
          <image
            v-for="(img, i) in review.images"
            :key="i"
            class="photo"
            :src="assetUrl(img)"
            mode="aspectFill"
            @click="previewImage(i)"
          />
        </view>
        <view class="ro-tip">每个订单仅可评价一次，感谢你的分享</view>
      </view>

      <!-- 评价表单 -->
      <template v-else>
        <view class="card form-card">
          <view class="form-label">整体评分</view>
          <view class="stars">
            <text
              v-for="n in 5"
              :key="n"
              :class="['star', n <= rating ? 'on' : '']"
              @click="rating = n"
            >★</text>
            <text class="star-hint">{{ ratingHint }}</text>
          </view>

          <view class="form-label">实物与描述相符吗？</view>
          <view class="match-row">
            <view
              v-for="m in matchOptions"
              :key="m.value"
              :class="['match', matchLevel === m.value ? 'on' : '']"
              @click="matchLevel = m.value"
            >
              <text class="match-icon">{{ m.icon }}</text>
              <text class="match-text">{{ m.label }}</text>
            </view>
          </view>
          <view class="match-note">你的反馈将帮助我们更准确地评估旧物成色与定价</view>

          <view class="form-label">晒出你的感受</view>
          <view class="textarea-wrap">
            <textarea
              class="content-input"
              v-model="content"
              maxlength="500"
              placeholder="描述商品的品相是否与描述一致、使用体验…"
              :disable-default-padding="true"
            />
            <text class="count">{{ content.length }}/500</text>
          </view>

          <view class="form-label">实拍图（{{ images.length }}/6）</view>
          <view class="photos">
            <view v-for="(img, i) in images" :key="img" class="photo-cell">
              <image class="photo" :src="assetUrl(img)" mode="aspectFill" @click="previewImage(i)" />
              <view class="photo-del" @click="removeImage(i)">×</view>
            </view>
            <view v-if="images.length < 6" class="photo add" @click="chooseImages">
              <text v-if="uploading" class="add-text">…</text>
              <template v-else><text class="add-sign">＋</text><text class="add-text">添加</text></template>
            </view>
          </view>
        </view>

        <view class="submit-wrap">
          <button class="submit-btn" :loading="busy" :disabled="busy || uploading" @click="submit">
            {{ busy ? '提交中…' : '发布评价' }}
          </button>
        </view>
      </template>
    </template>

    <view v-else class="wrap">
      <view class="empty">
        <view class="empty-circle">评</view>
        <view class="empty-title">{{ notFoundMsg }}</view>
        <view class="empty-action" @click="goBack">返回</view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import GoodsCover from '../../components/GoodsCover.vue'
import { assetUrl, notify, request, uploadImage } from '../../request'
import { ensurePrivacy } from '../../utils'

type OrderItem = { title: string; image?: string | null; type?: string }
type Order = { id: string; status: string; items?: OrderItem[] }
type Review = { rating: number; content: string; images?: string[]; matchLevel: string }

const MAX_IMAGES = 6
const loading = ref(true)
const order = ref<Order>()
const reviewed = ref(false)
const review = ref<Review>({ rating: 5, content: '', images: [], matchLevel: 'MATCH' })
const rating = ref(5)
const content = ref('')
const matchLevel = ref('MATCH')
const images = ref<string[]>([])
const uploading = ref(false)
const busy = ref(false)
const notFoundMsg = ref('订单不存在或无法评价')
let orderId = ''

const matchOptions = [
  { value: 'MATCH', label: '基本相符', icon: '✓' },
  { value: 'GOOD', label: '超出预期', icon: '↑' },
  { value: 'MISMATCH', label: '与描述不符', icon: '!' }
]
const ratingHint = computed(() =>
  ({ 1: '失望', 2: '一般', 3: '尚可', 4: '满意', 5: '超赞' } as Record<number, string>)[rating.value] || ''
)
function matchLabel(level: string) {
  return ({ MATCH: '基本相符', GOOD: '超出预期', MISMATCH: '与描述不符' } as Record<string, string>)[level] || level
}

onLoad(async (options) => {
  if (!options?.id) { loading.value = false; return }
  orderId = String(options.id)
  try {
    order.value = await request<Order>('/api/order/' + orderId)
    if (order.value.status !== 'COMPLETED') {
      notFoundMsg.value = '订单确认收货后才能评价'
      order.value = undefined
    } else {
      // 一单一评：已评价则只读回显
      try {
        const r = await request<Review>('/api/review/order/' + orderId)
        review.value = { rating: r.rating, content: r.content, images: r.images || [], matchLevel: r.matchLevel }
        reviewed.value = true
      } catch { /* 未评价，展示表单 */ }
    }
  } catch (e) {
    notify(e)
  } finally {
    loading.value = false
  }
})

async function chooseImages() {
  if (uploading.value) return
  const remain = MAX_IMAGES - images.value.length
  if (remain <= 0) return
  await ensurePrivacy()
  let paths: string[] = []
  try {
    const res: any = await uni.chooseImage({ count: remain, sizeType: ['compressed'], sourceType: ['album', 'camera'] })
    paths = res?.tempFilePaths || (res?.tempFiles || []).map((f: any) => f.path).filter(Boolean)
  } catch { return }
  if (!paths.length) return
  uploading.value = true
  for (const p of paths) {
    if (images.value.length >= MAX_IMAGES) break
    try {
      const uploaded = await uploadImage(p)
      images.value.push(uploaded.url)
    } catch (e) {
      notify(e instanceof Error ? e : new Error('图片上传失败'))
    }
  }
  uploading.value = false
}

function removeImage(idx: number) { images.value.splice(idx, 1) }

function previewImage(idx: number) {
  const list = reviewed.value ? (review.value.images || []) : images.value
  const urls = list.map(u => assetUrl(u))
  uni.previewImage({ urls, current: urls[idx] })
}

async function submit() {
  if (busy.value || uploading.value) return
  const text = content.value.trim()
  if (!text) return notify(new Error('写点什么再发布吧'))
  busy.value = true
  try {
    review.value = await request<Review>('/api/review', 'POST', {
      orderId: Number(orderId),
      rating: rating.value,
      content: text,
      images: images.value,
      matchLevel: matchLevel.value
    })
    reviewed.value = true
    uni.showToast({ title: '评价发布成功', icon: 'success' })
  } catch (e) {
    notify(e)
  } finally {
    busy.value = false
  }
}

function goBack() { uni.navigateBack({ fail: () => uni.redirectTo({ url: '/pages/order/list' }) }) }
</script>

<style scoped>
.review-create { min-height: 100vh; padding-bottom: 40rpx; }
.goods-card { margin-bottom: 24rpx; }
.goods-row { display: flex; align-items: center; gap: 20rpx; }
.goods-thumbs { display: flex; gap: 10rpx; flex-shrink: 0; }
.g-thumb { width: 112rpx; height: 112rpx; border-radius: 16rpx; overflow: hidden; background: #EAE5D8; }
.goods-info { flex: 1; min-width: 0; }
.goods-title {
  font-size: 28rpx; font-weight: 600; color: var(--text); line-height: 1.4;
  display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden;
}
.goods-meta { margin-top: 10rpx; font-size: 23rpx; color: var(--text-3); }

.form-card { padding: 28rpx; }
.form-label { font-size: 28rpx; font-weight: 700; color: var(--text); margin: 26rpx 0 16rpx; }
.form-label:first-child { margin-top: 0; }

.stars { display: flex; align-items: center; gap: 10rpx; }
.star { font-size: 52rpx; color: var(--line); line-height: 1; }
.star.on { color: var(--accent); }
.star-hint { margin-left: 14rpx; font-size: 26rpx; color: var(--accent); }
.ro-stars { font-size: 44rpx; color: var(--accent); }
.stars-dim { color: var(--line); }

.match-row { display: flex; gap: 14rpx; }
.match {
  flex: 1; display: flex; flex-direction: column; align-items: center; gap: 8rpx;
  padding: 20rpx 0; border-radius: 18rpx; background: var(--bg); border: 2rpx solid transparent;
}
.match.on { border-color: var(--brand); background: var(--brand-soft); }
.match-icon { font-size: 30rpx; color: var(--brand); font-weight: 700; }
.match-text { font-size: 24rpx; color: var(--text-2); }
.match.on .match-text { color: var(--brand-deep); font-weight: 600; }
.match-note { margin-top: 14rpx; font-size: 21rpx; color: var(--text-3); }

.textarea-wrap { position: relative; background: var(--bg); border-radius: 18rpx; padding: 22rpx; }
.content-input { width: 100%; height: 220rpx; font-size: 27rpx; color: var(--text); line-height: 1.6; }
.count { display: block; text-align: right; font-size: 21rpx; color: var(--text-3); margin-top: 8rpx; }

.photos { display: flex; flex-wrap: wrap; gap: 14rpx; }
.photo-cell { position: relative; }
.photo { width: 152rpx; height: 152rpx; border-radius: 16rpx; background: #EAE5D8; }
.photo-del {
  position: absolute; right: -12rpx; top: -12rpx;
  width: 40rpx; height: 40rpx; line-height: 36rpx; text-align: center;
  border-radius: 50%; background: rgba(28, 26, 22, 0.7); color: #FFFFFF; font-size: 28rpx;
}
.photo.add {
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4rpx;
  background: var(--bg); border: 2rpx dashed var(--line); box-sizing: border-box;
}
.add-sign { font-size: 40rpx; color: var(--text-3); line-height: 1; }
.add-text { font-size: 21rpx; color: var(--text-3); }

.ro-match { display: inline-block; margin: 4rpx 0 16rpx; padding: 6rpx 20rpx; border-radius: 999rpx; font-size: 24rpx; }
.ro-match.ml-MATCH, .ro-match.ml-GOOD { background: var(--brand-soft); color: var(--brand); }
.ro-match.ml-MISMATCH { background: var(--accent-soft); color: var(--accent); }
.ro-content { font-size: 27rpx; color: var(--text); line-height: 1.7; }
.ro-tip { margin-top: 24rpx; padding-top: 18rpx; border-top: 1rpx dashed var(--line); font-size: 22rpx; color: var(--text-3); }

.submit-wrap { padding: 32rpx 28rpx 0; }
.submit-btn {
  height: 88rpx; line-height: 88rpx; margin: 0;
  background: var(--brand-deep); color: #FFFFFF; font-size: 30rpx; font-weight: 600;
  border-radius: 999rpx;
}
.submit-btn[disabled] { opacity: 0.6; }
</style>
