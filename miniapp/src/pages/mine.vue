<template>
  <view class="mine-page">
    <!-- 个人资料卡 -->
    <view class="profile-wrap">
      <view class="profile-card">
        <template v-if="me">
          <view class="profile-top">
            <image v-if="me.avatar" class="avatar" :src="assetUrl(me.avatar)" mode="aspectFill" />
            <view v-else class="avatar avatar-fallback">{{ (me.nickname || '拾').slice(0, 1) }}</view>
            <view class="profile-info">
              <view class="nickname">{{ me.nickname || '拾光会员' }}</view>
              <view class="level-row">
                <text class="level">Lv.{{ me.memberLevel ?? 1 }} 会员</text>
                <text class="orders">{{ me.orderCount ?? 0 }} 笔订单</text>
              </view>
            </view>
            <view class="edit-btn" @click="editing = !editing">{{ editing ? '收起' : '编辑资料' }}</view>
          </view>
          <view class="edit-panel" v-if="editing">
            <input class="field" v-model="form.nickname" maxlength="80" placeholder="昵称" />
            <view class="avatar-edit">
              <image v-if="form.avatar" class="avatar-preview" :src="assetUrl(form.avatar)" mode="aspectFill" />
              <view v-else class="avatar-preview avatar-fallback">{{ (form.nickname || '拾').slice(0, 1) }}</view>
              <button
                class="avatar-btn"
                open-type="chooseAvatar"
                :loading="avatarUploading"
                :disabled="avatarUploading || busy"
                @chooseavatar="onChooseAvatar"
              >{{ avatarUploading ? '上传中…' : '更换头像' }}</button>
              <text v-if="form.avatar" class="avatar-clear" @click="form.avatar = ''">移除</text>
            </view>
            <button class="primary save" :disabled="busy || avatarUploading" @click="save">{{ busy ? '保存中…' : '保存资料' }}</button>
          </view>
        </template>
        <template v-else>
          <view class="profile-top">
            <view class="avatar avatar-fallback">拾</view>
            <view class="profile-info">
              <view class="nickname">欢迎来到拾光集</view>
              <view class="level-row"><text class="guest-tip">登录后同步订单、购物车与回收记录</text></view>
            </view>
          </view>
          <button class="login-btn" :loading="busy" :disabled="busy" @click="signIn">{{ local ? '本地体验登录' : '微信登录' }}</button>
        </template>
      </view>
    </view>

    <view class="wrap mine-body">
      <!-- 订单快捷入口 -->
      <view class="card orders-card">
        <view class="card-head" @click="goOrders('')">
          <text class="card-title">我的订单</text>
          <text class="card-more">全部订单 ›</text>
        </view>
        <view class="order-shortcuts">
          <view v-for="s in orderEntries" :key="s.status" class="shortcut" @click="goOrders(s.status)">
            <view class="shortcut-icon">{{ s.glyph }}</view>
            <text class="shortcut-label">{{ s.label }}</text>
          </view>
        </view>
      </view>

      <!-- 功能菜单 -->
      <view class="card menu">
        <view v-for="m in menus" :key="m.url" class="menu-row" @click="go(m.url)">
          <view class="menu-icon">{{ m.glyph }}</view>
          <text class="menu-label">{{ m.label }}</text>
          <text v-if="m.badge" class="menu-badge">{{ m.badge }}</text>
          <text class="menu-arrow">›</text>
        </view>
        <!-- 微信原生客服会话入口 -->
        <button class="menu-row contact-row" open-type="contact">
          <view class="menu-icon">服</view>
          <text class="menu-label">在线客服</text>
          <text class="menu-arrow">›</text>
        </button>
      </view>

      <view v-if="me" class="logout-wrap">
        <button class="logout" :disabled="busy" @click="signOut">退出登录</button>
      </view>
      <view class="version">拾光集 · 让旧物继续发光</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { login, logout, request, session, notify, assetUrl, uploadImage } from '../request'

type Profile = { nickname: string; avatar: string; memberLevel: number; orderCount: number }

const local = import.meta.env.DEV && import.meta.env.VITE_LOCAL_LOGIN === 'true'
const me = ref<Profile>()
const form = ref({ nickname: '', avatar: '' })
const busy = ref(false)
const avatarUploading = ref(false)
const editing = ref(false)
const cartCount = ref(0)

const orderEntries = [
  { label: '待支付', glyph: '付', status: 'CREATED' },
  { label: '待发货', glyph: '包', status: 'PAID' },
  { label: '待收货', glyph: '运', status: 'SHIPPED' },
  { label: '已完成', glyph: '成', status: 'COMPLETED' }
]

const menus = computed(() => [
  { label: '购物车', glyph: '袋', url: '/pages/cart', badge: cartCount.value ? cartCount.value + ' 件' : '' },
  { label: '收货地址', glyph: '址', url: '/pages/address', badge: '' },
  { label: '我的收藏', glyph: '藏', url: '/pages/favorites', badge: '' },
  { label: '浏览足迹', glyph: '迹', url: '/pages/history', badge: '' },
  { label: '我的回收', glyph: '收', url: '/pages/recycle/list', badge: '' },
  { label: '我的余额', glyph: '余', url: '/pages/recycle/balance', badge: '' },
  { label: '帮助与客服', glyph: '问', url: '/pages/help', badge: '' },
  { label: '用户协议与隐私政策', glyph: '约', url: '/pages/agreement?type=terms', badge: '' }
])

onShow(() => { load() })

async function load() {
  if (!session()) {
    me.value = undefined
    editing.value = false
    cartCount.value = 0
    return
  }
  try {
    const [profile] = await Promise.all([
      request<Profile>('/api/member/me'),
      loadCartCount()
    ])
    me.value = profile
    form.value = { nickname: profile.nickname, avatar: profile.avatar || '' }
  } catch (e) {
    me.value = undefined
    notify(e)
  }
}

async function loadCartCount() {
  try {
    const list = await request<Array<{ quantity: number }>>('/api/cart')
    cartCount.value = (list || []).reduce((sum, it) => sum + (it.quantity || 0), 0)
  } catch { cartCount.value = 0 }
}

async function signIn() {
  busy.value = true
  try { await login(); await load() } catch (e) { notify(e) } finally { busy.value = false }
}

async function onChooseAvatar(e: any) {
  const filePath = String(e?.detail?.avatarUrl || '')
  if (!filePath) return
  if (avatarUploading.value) return
  avatarUploading.value = true
  try {
    const uploaded = await uploadImage(filePath)
    form.value.avatar = uploaded.url
    uni.showToast({ title: '头像已上传，保存后生效', icon: 'none' })
  } catch (err) {
    notify(err)
  } finally {
    avatarUploading.value = false
  }
}

async function save() {
  if (busy.value || avatarUploading.value) return
  const nickname = form.value.nickname.trim()
  if (!nickname) return notify(new Error('请填写昵称'))
  busy.value = true
  try {
    const profile = await request<Profile>('/api/member/profile', 'PUT', {
      nickname, avatar: form.value.avatar || ''
    })
    me.value = profile
    form.value = { nickname: profile.nickname, avatar: profile.avatar || '' }
    editing.value = false
    uni.showToast({ title: '已保存', icon: 'success' })
  } catch (e) { notify(e) } finally { busy.value = false }
}

async function signOut() {
  const res = await uni.showModal({ title: '退出登录', content: '确认退出当前账号吗？' })
  if (!res.confirm) return
  me.value = undefined
  editing.value = false
  cartCount.value = 0
  await logout()
}

function goOrders(status: string) {
  if (!session()) {
    notify(new Error('请先登录查看订单'))
    return
  }
  uni.navigateTo({ url: '/pages/order/list' + (status ? '?status=' + status : '') })
}
const MEMBER_ONLY_PATHS = [
  '/pages/cart', '/pages/address', '/pages/favorites',
  '/pages/history', '/pages/recycle/list', '/pages/recycle/balance'
]
function go(url: string) {
  const needLogin = MEMBER_ONLY_PATHS.some(p => url === p || url.startsWith(p + '?'))
  if (needLogin && !session()) {
    notify(new Error('请先登录后查看'))
    return
  }
  uni.navigateTo({ url })
}
</script>

<style scoped>
.mine-page { padding-bottom: 40rpx; }
.profile-wrap { padding: 24rpx 28rpx 0; }
.profile-card {
  position: relative;
  overflow: hidden;
  padding: 40rpx 32rpx 36rpx;
  border-radius: 32rpx;
  background: linear-gradient(135deg, #244A3F 0%, #3B6657 100%);
  color: #FBF7EC;
  box-shadow: 0 12rpx 32rpx rgba(36, 74, 63, 0.22);
}
.profile-card::after {
  content: '';
  position: absolute;
  right: -80rpx;
  top: -90rpx;
  width: 320rpx;
  height: 320rpx;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.08);
}
.profile-top { display: flex; align-items: center; gap: 22rpx; position: relative; z-index: 1; }
.avatar { width: 112rpx; height: 112rpx; border-radius: 50%; flex-shrink: 0; background: #F3EEE2; }
.avatar-fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 48rpx;
  font-weight: 700;
  color: var(--brand-deep);
  font-family: "Songti SC", serif;
}
.profile-info { flex: 1; min-width: 0; }
.nickname { font-size: 36rpx; font-weight: 700; letter-spacing: 1rpx; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.level-row { display: flex; align-items: center; gap: 16rpx; margin-top: 10rpx; font-size: 23rpx; }
.level { padding: 4rpx 16rpx; border-radius: 999rpx; background: rgba(255, 255, 255, 0.18); font-size: 22rpx; }
.orders { opacity: 0.85; }
.guest-tip { opacity: 0.82; font-size: 24rpx; }
.edit-btn {
  position: relative;
  z-index: 1;
  flex-shrink: 0;
  padding: 8rpx 22rpx;
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.16);
  font-size: 22rpx;
}
.edit-panel { margin-top: 28rpx; position: relative; z-index: 1; }
.field {
  height: 76rpx;
  padding: 0 24rpx;
  margin-bottom: 16rpx;
  border-radius: 18rpx;
  background: rgba(255, 255, 255, 0.94);
  color: var(--text);
  font-size: 28rpx;
}
.save { height: 72rpx; line-height: 72rpx; background: #FBF7EC; color: var(--brand-deep); font-size: 28rpx; }
.avatar-edit { display: flex; align-items: center; gap: 18rpx; margin-bottom: 18rpx; position: relative; z-index: 1; }
.avatar-preview { width: 88rpx; height: 88rpx; border-radius: 50%; flex-shrink: 0; background: #F3EEE2; }
.avatar-btn {
  margin: 0;
  padding: 0 28rpx;
  height: 64rpx;
  line-height: 64rpx;
  border-radius: 999rpx;
  border: none;
  background: rgba(255, 255, 255, 0.94);
  color: var(--brand-deep);
  font-size: 24rpx;
  font-weight: 600;
}
.avatar-btn::after { border: none; }
.avatar-btn[disabled] { opacity: 0.6; color: var(--brand-deep); }
.avatar-clear { font-size: 23rpx; color: rgba(251, 247, 236, 0.82); padding: 8rpx 4rpx; }
.login-btn {
  position: relative;
  z-index: 1;
  margin-top: 28rpx;
  height: 78rpx;
  line-height: 78rpx;
  background: #FBF7EC;
  color: var(--brand-deep);
  font-size: 29rpx;
  font-weight: 600;
}

.mine-body { padding-top: 24rpx; }
.card-head { display: flex; align-items: baseline; justify-content: space-between; }
.card-title { font-size: 30rpx; font-weight: 700; color: var(--text); }
.card-more { font-size: 24rpx; color: var(--text-2); }
.order-shortcuts { display: flex; margin-top: 28rpx; }
.shortcut { flex: 1; display: flex; flex-direction: column; align-items: center; gap: 12rpx; }
.shortcut-icon {
  width: 76rpx;
  height: 76rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 22rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 30rpx;
  font-weight: 700;
  font-family: "Songti SC", serif;
}
.shortcut-label { font-size: 24rpx; color: var(--text-2); }

.menu { padding: 6rpx 28rpx; }
.contact-row {
  width: 100%;
  margin: 0;
  padding: 26rpx 0;
  background: transparent;
  border: none;
  border-radius: 0;
  border-bottom: 1rpx solid var(--line);
  text-align: left;
  font-size: inherit;
  line-height: inherit;
}
.contact-row::after { border: none; }
.menu-row { display: flex; align-items: center; gap: 18rpx; padding: 26rpx 0; border-bottom: 1rpx solid var(--line); }
.menu-row:last-child { border-bottom: none; }
.menu-icon {
  width: 56rpx;
  height: 56rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 16rpx;
  background: var(--bg);
  color: var(--brand);
  font-size: 24rpx;
  font-weight: 600;
  font-family: "Songti SC", serif;
}
.menu-label { flex: 1; font-size: 28rpx; color: var(--text); }
.menu-badge { font-size: 23rpx; color: var(--accent); }
.menu-arrow { color: var(--text-3); font-size: 32rpx; }

.logout-wrap { padding: 8rpx 28rpx 0; }
.logout { background: var(--card); color: var(--accent); height: 80rpx; line-height: 80rpx; font-size: 28rpx; box-shadow: var(--shadow); }
.version { text-align: center; font-size: 22rpx; color: var(--text-3); margin-top: 36rpx; letter-spacing: 1rpx; }
</style>
