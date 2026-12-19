<template>
  <view class="cover" :class="'tone-' + tone">
    <view class="cover__ph">
      <text class="cover__glyph" :class="{ small: compact }">{{ glyph }}</text>
      <text v-if="!compact" class="cover__label">{{ label }}</text>
      <text v-if="titleText && !compact" class="cover__title">{{ titleText }}</text>
    </view>
    <image
      v-if="visibleUrl"
      class="cover__img"
      :src="visibleUrl"
      mode="aspectFill"
      :lazy-load="lazy"
      @error="onError"
    />
    <slot />
  </view>
</template>
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { assetUrl, thumbUrl } from '../request'
import { cleanTitle, toneOf } from '../utils'

const props = withDefaults(defineProps<{
  src?: string | null
  type?: string
  title?: string | null
  seed?: string | number
  lazy?: boolean
  /** 详情大图用原图；列表卡片默认走后端缩略图（?w=width）减小体积 */
  full?: boolean
  compact?: boolean
  width?: number
}>(), { lazy: true, full: false, width: 400 })

/** 缩略图请求失败时自动回退原图一次，避免因缩略图异常导致整块空白 */
const useOriginal = ref(false)
const failed = ref(false)
const onError = () => {
  if (!props.full && !useOriginal.value) { useOriginal.value = true; return }
  failed.value = true
}
watch(() => props.src, () => { useOriginal.value = false; failed.value = false })

const visibleUrl = computed(() => {
  if (failed.value || !props.src) return ''
  return props.full || useOriginal.value ? assetUrl(props.src) : thumbUrl(props.src, props.width)
})
const tone = computed(() => toneOf(String(props.seed ?? props.title ?? props.src ?? '1')))
const glyph = computed(() => (props.type === 'CLOTHING' ? '衣' : '书'))
const label = computed(() => (props.type === 'CLOTHING' ? 'VINTAGE WEAR' : 'SECONDHAND BOOK'))
const titleText = computed(() => cleanTitle(props.title).slice(0, 6))
</script>
<style scoped>
.cover {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: #EAE5D8;
}
.cover__img {
  position: absolute;
  left: 0;
  top: 0;
  width: 100%;
  height: 100%;
  display: block;
}
.cover__ph {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 16rpx;
  box-sizing: border-box;
}
.cover__ph::after {
  content: '';
  position: absolute;
  right: -40rpx;
  bottom: -50rpx;
  width: 190rpx;
  height: 190rpx;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.22);
}
.cover__glyph {
  font-size: 92rpx;
  line-height: 1;
  font-weight: 700;
  font-family: "Songti SC", "SimSun", serif;
  color: rgba(255, 255, 255, 0.92);
  text-shadow: 0 4rpx 16rpx rgba(0, 0, 0, 0.08);
}
.cover__glyph.small { font-size: 52rpx; }
.cover__label {
  margin-top: 14rpx;
  font-size: 16rpx;
  letter-spacing: 3rpx;
  color: rgba(255, 255, 255, 0.78);
}
.cover__title {
  position: relative;
  z-index: 1;
  margin-top: 12rpx;
  max-width: 100%;
  font-size: 22rpx;
  color: rgba(255, 255, 255, 0.9);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tone-0 { background: linear-gradient(145deg, #7C9A8B 0%, #4F7466 100%); }
.tone-1 { background: linear-gradient(145deg, #C9A17E 0%, #A8714A 100%); }
.tone-2 { background: linear-gradient(145deg, #8E9AAF 0%, #5E6F8A 100%); }
.tone-3 { background: linear-gradient(145deg, #B3A27C 0%, #8C7A55 100%); }
</style>
