<script setup lang="ts">
import { onLaunch } from '@dcloudio/uni-app'
onLaunch(() => {})
</script>
<style>
/* 全局设计令牌：温润纸感 + 墨绿主色 */
page {
  --bg: #F5F3EC;
  --card: #FFFFFF;
  --brand: #2F5B4E;
  --brand-deep: #244A3F;
  --brand-soft: #E7EEE8;
  --accent: #C0713F;
  --accent-soft: #F6EAE0;
  --text: #2C2923;
  --text-2: #7E7868;
  --text-3: #ABA497;
  --line: #ECE8DC;
  --radius: 24rpx;
  --shadow: 0 8rpx 28rpx rgba(47, 91, 78, 0.07);
  background: var(--bg);
  color: var(--text);
  font: 28rpx/1.55 "PingFang SC", "Hiragino Sans GB", system-ui, -apple-system, sans-serif;
}
view, text, image, input, textarea, button, scroll-view, swiper { box-sizing: border-box; }
button { font-size: 30rpx; border-radius: 999rpx; }
button::after { border: none; }
button.primary, .primary {
  background: var(--brand);
  color: #FFFFFF;
  border-radius: 999rpx;
}
button.primary[disabled] { opacity: 0.5; color: #FFFFFF; }

/* 布局与卡片 */
.wrap { padding: 24rpx 28rpx 56rpx; }
.card {
  background: var(--card);
  border-radius: var(--radius);
  padding: 28rpx;
  margin-bottom: 24rpx;
  box-shadow: var(--shadow);
}
.section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin: 36rpx 4rpx 20rpx;
}
.section-title {
  font-size: 34rpx;
  font-weight: 700;
  color: var(--text);
  letter-spacing: 1rpx;
}
.section-more { font-size: 24rpx; color: var(--text-2); }
.muted { color: var(--text-3); }

/* 商品双列卡片（首页 / 分类 / 搜索共用） */
.grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20rpx; }
.goods-card {
  background: var(--card);
  border-radius: 24rpx;
  overflow: hidden;
  box-shadow: var(--shadow);
  display: flex;
  flex-direction: column;
}
.goods-card:active { opacity: 0.88; }
.goods-thumb { position: relative; width: 100%; height: 330rpx; background: #EAE5D8; }
.goods-thumb .cover { position: absolute; left: 0; top: 0; right: 0; bottom: 0; }
.goods-soldout {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background: rgba(28, 26, 22, 0.45);
  color: #FFFFFF;
  font-size: 26rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  letter-spacing: 4rpx;
}
.goods-badge {
  position: absolute;
  left: 14rpx;
  top: 14rpx;
  background: rgba(36, 74, 63, 0.86);
  color: #FFFFFF;
  font-size: 20rpx;
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  letter-spacing: 1rpx;
}
.goods-body { padding: 16rpx 18rpx 20rpx; display: flex; flex-direction: column; flex: 1; }
.goods-name {
  font-size: 26rpx;
  line-height: 1.45;
  color: var(--text);
  height: 76rpx;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  word-break: break-all;
}
.goods-sub {
  margin-top: 6rpx;
  font-size: 22rpx;
  color: var(--text-3);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.goods-foot { display: flex; align-items: baseline; gap: 10rpx; margin-top: 14rpx; }
.price { color: var(--accent); font-weight: 700; }
.price-symbol { font-size: 22rpx; margin-right: 2rpx; }
.price-num { font-size: 34rpx; }
.market-price {
  font-size: 22rpx;
  color: var(--text-3);
  text-decoration: line-through;
}

/* 空状态 */
.empty { padding: 90rpx 40rpx; text-align: center; color: var(--text-3); }
.empty-circle {
  width: 140rpx;
  height: 140rpx;
  margin: 0 auto 24rpx;
  border-radius: 50%;
  background: var(--brand-soft);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 56rpx;
  color: var(--brand);
  font-family: "Songti SC", serif;
}
.empty-title { font-size: 30rpx; color: var(--text-2); }
.empty-sub { font-size: 24rpx; color: var(--text-3); margin-top: 10rpx; }
.empty-action { margin-top: 32rpx; display: inline-block; padding: 16rpx 56rpx; background: var(--brand); color: #FFFFFF; border-radius: 999rpx; font-size: 28rpx; }

/* 骨架屏 */
.sk {
  background: linear-gradient(90deg, #ECE8DC 25%, #F7F4EC 37%, #ECE8DC 63%);
  background-size: 400% 100%;
  animation: sk-shimmer 1.3s ease infinite;
  border-radius: 16rpx;
}
@keyframes sk-shimmer {
  0% { background-position: 100% 50%; }
  100% { background-position: 0 50%; }
}
.sk-card { background: var(--card); border-radius: 24rpx; overflow: hidden; box-shadow: var(--shadow); }
.sk-thumb { width: 100%; height: 330rpx; border-radius: 0; }
.sk-line { height: 24rpx; margin: 16rpx 18rpx; }
.sk-line.short { width: 45%; }

/* 底部固定操作栏 */
.action-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  gap: 18rpx;
  padding: 16rpx 28rpx;
  padding-bottom: calc(16rpx + env(safe-area-inset-bottom));
  background: rgba(255, 255, 255, 0.96);
  box-shadow: 0 -6rpx 24rpx rgba(47, 91, 78, 0.08);
}
.bar-placeholder { height: 140rpx; }
.pill {
  display: inline-flex;
  align-items: center;
  padding: 6rpx 18rpx;
  border-radius: 999rpx;
  font-size: 22rpx;
  background: var(--brand-soft);
  color: var(--brand);
}
.pill.accent { background: var(--accent-soft); color: var(--accent); }
</style>
