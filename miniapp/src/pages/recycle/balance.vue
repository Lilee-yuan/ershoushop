<template>
  <view class="wrap balance-page">
    <view v-if="!logged" class="empty">
      <view class="empty-circle">登</view>
      <view class="empty-title">请先登录后查看余额与提现</view>
      <view class="empty-sub">登录后同步回收款入账、提现记录与余额流水</view>
      <view class="empty-action" @click="goLogin">去登录</view>
    </view>

    <template v-else>
    <view class="balance-card">
      <view class="label">我的余额（元）</view>
      <view class="amount"><text class="symbol">¥</text>{{ balance.balance || '0.00' }}</view>
      <view class="hint">回收款结算后自动入账，可用于下单抵扣或申请提现</view>
      <view class="withdraw-btn" @click="showForm = !showForm">{{ showForm ? '收起提现' : '申请提现' }}</view>
    </view>

    <view v-if="showForm" class="card form-card">
      <view class="form-title">申请提现</view>
      <view class="field">
        <text class="field-label">提现金额（元）</text>
        <input v-model="form.amount" class="field-input" type="digit" placeholder="最低 1.00 元" placeholder-class="ph" />
      </view>
      <view class="field">
        <text class="field-label">收款方式</text>
        <picker :range="accountTypes" range-key="label" :value="typeIndex" @change="onTypeChange">
          <view class="field-input picker-view">{{ accountTypes[typeIndex].label }}<text class="picker-arrow">›</text></view>
        </picker>
      </view>
      <view class="field">
        <text class="field-label">收款账号</text>
        <input v-model="form.accountInfo" class="field-input" maxlength="150" :placeholder="accountPlaceholder" placeholder-class="ph" />
      </view>
      <view class="form-note">提交后金额立即从余额扣除并冻结，运营审核打款后完成；若被驳回将原路退回余额。请确认收款账号准确。</view>
      <button class="submit-btn" :loading="submitting" :disabled="submitting" @click="submitWithdraw">提交提现申请</button>
    </view>

    <view v-if="loading" class="card">
      <view class="sk sk-line" style="margin: 0 0 24rpx" />
      <view class="sk sk-line short" style="margin: 0 0 24rpx" />
      <view class="sk sk-line" style="margin: 0" />
    </view>

    <template v-else>
      <template v-if="withdraws.length">
        <view class="section-head">
          <text class="section-title">提现记录</text>
          <text class="section-more">最近 {{ withdraws.length }} 笔</text>
        </view>
        <view class="card log-card">
          <view v-for="w in withdraws" :key="w.id" class="log">
            <view class="log-left">
              <view class="log-icon wd" :class="'w-' + w.status">{{ w.status === 'PAID' ? '✓' : (w.status === 'REJECTED' ? '↩' : '…') }}</view>
              <view class="log-text">
                <view class="type">提现 · {{ accountTypeName(w.accountType) }} · {{ withdrawStatus(w.status) }}</view>
                <view class="time">{{ formatTime(w.createdAt) }} · {{ w.withdrawNo }}</view>
                <view v-if="w.remark" class="time">{{ w.status === 'REJECTED' ? '驳回原因：' : '备注：' }}{{ w.remark }}</view>
              </view>
            </view>
            <view class="amt">-¥{{ money(w.amount) }}</view>
          </view>
        </view>
      </template>

      <view class="section-head">
        <text class="section-title">余额流水</text>
        <text v-if="logs.length" class="section-more">共 {{ logs.length }} 笔</text>
      </view>

      <view v-if="!logs.length" class="empty">
        <view class="empty-circle">余</view>
        <view class="empty-title">暂无流水</view>
        <view class="empty-sub">回收款入账后会显示在这里</view>
      </view>

      <view v-else class="card log-card">
        <view v-for="l in logs" :key="l.id" class="log">
          <view class="log-left">
            <view class="log-icon" :class="{ plus: Number(l.amount) > 0 }">{{ Number(l.amount) > 0 ? '+' : '−' }}</view>
            <view class="log-text">
              <view class="type">{{ typeName(l.changeType) }}</view>
              <view class="time">{{ formatTime(l.createdAt) }}</view>
              <view v-if="l.remark" class="time">{{ l.remark }}</view>
            </view>
          </view>
          <view class="amt" :class="{ plus: Number(l.amount) > 0 }">{{ Number(l.amount) > 0 ? '+' : '-' }}{{ money(Math.abs(Number(l.amount))) }}</view>
        </view>
      </view>
    </template>
    </template>
  </view>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { request, notify, session } from '../../request'
import { formatTime } from '../../utils'

type Bal = { balance: string | number }
type Log = { id: number; changeType: string; amount: number | string; remark?: string | null; createdAt: string }
type Withdraw = {
  id: string; withdrawNo: string; amount: string; accountType: string; accountInfo: string
  status: string; remark?: string | null; createdAt: string; handledAt?: string | null
}

const accountTypes = [
  { key: 'WECHAT', label: '微信' },
  { key: 'ALIPAY', label: '支付宝' },
  { key: 'BANK', label: '银行卡' }
]
const balance = ref<Bal>({ balance: '0' })
const logs = ref<Log[]>([])
const withdraws = ref<Withdraw[]>([])
const logged = ref(!!session())
const loading = ref(!!session())
const showForm = ref(false)
const submitting = ref(false)
const typeIndex = ref(0)
const form = ref({ amount: '', accountInfo: '' })

const accountPlaceholder = computed(() => {
  const k = accountTypes[typeIndex.value].key
  if (k === 'WECHAT') return '微信号或绑定手机号'
  if (k === 'ALIPAY') return '支付宝账号'
  return '开户行 + 卡号 + 持卡人姓名'
})

function typeName(t: string) {
  return ({
    RECYCLE_SETTLE: '回收款入账', REFUND: '退款/退回余额', ADJUST: '余额调整/退回',
    ORDER_PAY: '订单余额支付', WITHDRAW: '余额提现'
  } as Record<string, string>)[t] || t
}
function withdrawStatus(s: string) {
  return ({ REQUESTED: '待打款', PAID: '已打款', REJECTED: '已驳回' } as Record<string, string>)[s] || s
}
function accountTypeName(t: string) {
  return ({ WECHAT: '微信', ALIPAY: '支付宝', BANK: '银行卡' } as Record<string, string>)[t] || t
}
function money(v: string | number | null | undefined) {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(2) : '0.00'
}
function onTypeChange(e: any) {
  typeIndex.value = Number(e?.detail?.value ?? 0)
}

async function load(showLoading = true) {
  logged.value = !!session()
  if (!logged.value) {
    balance.value = { balance: '0' }
    logs.value = []
    withdraws.value = []
    showForm.value = false
    loading.value = false
    return
  }
  if (showLoading) loading.value = true
  try {
    const [b, l, w] = await Promise.all([
      request<Bal>('/api/recycle/balance'),
      request<Log[]>('/api/recycle/balance/logs'),
      request<Withdraw[]>('/api/recycle/withdraws')
    ])
    balance.value = b
    logs.value = l || []
    withdraws.value = w || []
  } catch (e) {
    if (!session()) logged.value = false
    notify(e)
  } finally { loading.value = false }
}

function goLogin() { uni.switchTab({ url: '/pages/mine' }) }

async function submitWithdraw() {
  if (submitting.value) return
  const raw = String(form.value.amount || '').trim()
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) return notify(new Error('请输入正确的提现金额（最多两位小数）'))
  const amount = Number(raw)
  if (!Number.isFinite(amount) || amount < 1) return notify(new Error('单笔提现金额不能低于 1.00 元'))
  if (amount > Number(balance.value.balance || 0)) return notify(new Error('提现金额不能超过可用余额'))
  const info = form.value.accountInfo.trim()
  if (info.length < 2) return notify(new Error('请填写完整的收款账号'))
  const type = accountTypes[typeIndex.value]
  const r = await uni.showModal({
    title: '确认申请提现',
    content: `提现 ¥${amount.toFixed(2)} 至${type.label}（${info}），提交后将从余额扣除。`
  })
  if (!r.confirm) return
  submitting.value = true
  try {
    await request('/api/recycle/withdraw', 'POST', { amount, accountType: type.key, accountInfo: info })
    form.value = { amount: '', accountInfo: '' }
    showForm.value = false
    uni.showToast({ title: '提现申请已提交', icon: 'success' })
    await load(false)
  } catch (e) { notify(e) } finally { submitting.value = false }
}

onShow(() => { void load() })
</script>
<style scoped>
.balance-card {
  padding: 44rpx 36rpx;
  margin-bottom: 12rpx;
  border-radius: 28rpx;
  background: linear-gradient(135deg, #244A3F 0%, #3B6657 100%);
  color: #FBF7EC;
  box-shadow: 0 12rpx 32rpx rgba(36, 74, 63, 0.2);
  position: relative;
  overflow: hidden;
}
.balance-card::after {
  content: '';
  position: absolute;
  right: -60rpx;
  top: -70rpx;
  width: 260rpx;
  height: 260rpx;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.08);
}
.label { font-size: 24rpx; opacity: 0.82; }
.amount { font-size: 68rpx; font-weight: 700; margin-top: 12rpx; letter-spacing: 1rpx; }
.symbol { font-size: 34rpx; margin-right: 6rpx; }
.hint { margin-top: 10rpx; font-size: 22rpx; opacity: 0.7; }
.withdraw-btn {
  position: absolute;
  right: 28rpx;
  top: 32rpx;
  z-index: 1;
  padding: 12rpx 26rpx;
  border-radius: 999rpx;
  background: rgba(251, 247, 236, 0.16);
  border: 1rpx solid rgba(251, 247, 236, 0.42);
  font-size: 25rpx;
  color: #FBF7EC;
}
.form-card { padding: 30rpx 28rpx; margin-bottom: 12rpx; }
.form-title { font-size: 31rpx; font-weight: 700; color: var(--text); margin-bottom: 18rpx; }
.field { margin-bottom: 22rpx; }
.field-label { display: block; font-size: 25rpx; color: var(--text-2); margin-bottom: 10rpx; }
.field-input {
  box-sizing: border-box;
  width: 100%;
  height: 78rpx;
  line-height: 78rpx;
  padding: 0 22rpx;
  border-radius: 16rpx;
  background: #F6F4EE;
  border: 1rpx solid var(--line);
  font-size: 28rpx;
  color: var(--text);
}
.picker-view { display: flex; align-items: center; justify-content: space-between; }
.picker-arrow { color: var(--text-3); font-size: 36rpx; }
.ph { color: var(--text-3); }
.form-note { font-size: 22rpx; line-height: 1.65; color: var(--text-3); margin-bottom: 22rpx; }
.submit-btn {
  height: 84rpx;
  line-height: 84rpx;
  margin: 0;
  border-radius: 999rpx;
  background: var(--brand-deep);
  color: #FFFFFF;
  font-size: 29rpx;
  font-weight: 600;
}
.submit-btn[disabled] { opacity: 0.5; color: #FFFFFF; }
.section-head { margin-top: 30rpx; }
.log-card { padding: 4rpx 28rpx; }
.log { display: flex; justify-content: space-between; align-items: flex-start; gap: 16rpx; padding: 26rpx 0; border-bottom: 1rpx solid var(--line); }
.log:last-child { border-bottom: none; }
.log-left { display: flex; align-items: flex-start; gap: 18rpx; flex: 1; min-width: 0; }
.log-text { flex: 1; min-width: 0; }
.log-icon {
  width: 64rpx;
  height: 64rpx;
  flex: none;
  border-radius: 20rpx;
  background: var(--accent-soft);
  color: var(--accent);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 34rpx;
  font-weight: 600;
}
.log-icon.plus { background: var(--brand-soft); color: var(--brand); }
.log-icon.wd { font-size: 28rpx; }
.log-icon.w-PAID { background: var(--brand-soft); color: var(--brand); }
.log-icon.w-REJECTED { background: #F6E7E3; color: #A33322; }
.type { font-size: 28rpx; font-weight: 600; color: var(--text); overflow-wrap: anywhere; }
.time { color: var(--text-3); font-size: 22rpx; margin-top: 6rpx; overflow-wrap: anywhere; }
.amt { font-size: 32rpx; font-weight: 700; color: var(--accent); white-space: nowrap; }
.amt.plus { color: var(--brand); }
</style>
