<template>
  <view class="wrap addr-page">
    <!-- 表单 -->
    <template v-if="form">
      <view class="form-card">
        <view class="form-title">{{ form.id ? '编辑地址' : '新增地址' }}</view>
        <view class="field">
          <text class="field-label">收货人</text>
          <input class="field-input" v-model="form.recipient" maxlength="60" placeholder="收货人姓名" placeholder-class="ph" />
        </view>
        <view class="field">
          <text class="field-label">手机号</text>
          <input class="field-input" v-model="form.phone" type="number" maxlength="11" placeholder="11 位手机号码" placeholder-class="ph" />
        </view>
        <picker mode="region" :value="form.region ? form.region.split(' ') : []" @change="regionChanged">
          <view class="field">
            <text class="field-label">所在地区</text>
            <view class="field-picker">{{ form.region || '选择省、市、区' }}<text class="arrow">›</text></view>
          </view>
        </picker>
        <view class="field">
          <text class="field-label">详细地址</text>
          <input class="field-input" v-model="form.detail" maxlength="255" placeholder="街道、小区和门牌号" placeholder-class="ph" />
        </view>
        <view class="field switch-row">
          <text class="field-label">设为默认地址</text>
          <switch color="#2F5B4E" :checked="form.isDefault" :disabled="fixedDefault" @change="defaultChanged" />
        </view>
      </view>
      <view class="form-actions">
        <button class="btn ghost" :disabled="busy" @click="form = undefined">取消</button>
        <button class="btn primary" :loading="busy" :disabled="busy" @click="save">保存地址</button>
      </view>
    </template>

    <!-- 列表 -->
    <template v-else>
      <view v-if="selectMode" class="select-tip">点击地址卡片即可用于本次下单</view>

      <view v-if="!rows.length && !busy" class="empty">
        <view class="empty-circle">址</view>
        <view class="empty-title">还没有收货地址</view>
        <view class="empty-sub">添加地址后即可下单</view>
      </view>

      <view
        v-for="row in rows"
        :key="row.id"
        class="card addr-card"
        :class="{ selectable: selectMode }"
        @click="selectMode && pick(row)"
      >
        <view class="addr-main">
          <view class="addr-top">
            <text class="name">{{ row.recipient }}</text>
            <text class="phone">{{ row.phone }}</text>
            <text v-if="row.isDefault" class="tag">默认</text>
          </view>
          <view class="detail">{{ row.region }} {{ row.detail }}</view>
        </view>
        <view class="actions" @click.stop>
          <text v-if="!row.isDefault" class="act" @click="choose(row)">设为默认</text>
          <text class="act" @click="edit(row)">编辑</text>
          <text class="act delete" @click="remove(row)">删除</text>
        </view>
      </view>

      <button class="import-btn" :disabled="busy" @click="importWechat">一键导入微信收货地址</button>
      <button class="add-btn" :disabled="busy" @click="edit()">＋ 新增收货地址</button>
    </template>
  </view>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { onLoad, onShow } from '@dcloudio/uni-app'
import { request, notify, session } from '../request'

type Address = { id?: string; recipient: string; phone: string; region: string; detail: string; isDefault: boolean }

const SELECTED_ADDR_KEY = 'mall-selected-address'
const url = '/api/member/address'
const rows = ref<Address[]>([])
const form = ref<Address>()
const fixedDefault = ref(false)
const busy = ref(false)
const selectMode = ref(false)
const owner = session()?.id

onLoad((options) => { selectMode.value = options?.select === '1' })

async function run(action?: () => Promise<unknown>, successTitle?: string) {
  if (busy.value) return
  busy.value = true
  try {
    if (!owner || session()?.id !== owner) throw new Error('请重新登录')
    if (action) {
      await action()
      form.value = undefined
      if (successTitle) uni.showToast({ title: successTitle, icon: 'success' })
    }
    rows.value = await request<Address[]>(url)
  } catch (e) {
    if (session()?.id !== owner) { rows.value = []; form.value = undefined; uni.navigateBack() }
    notify(e)
  } finally { busy.value = false }
}
onShow(() => run())

function pick(row: Address) {
  uni.setStorageSync(SELECTED_ADDR_KEY, String(row.id))
  uni.navigateBack()
}

function edit(a?: Address) {
  if (busy.value) return
  fixedDefault.value = !!a?.isDefault || !rows.value.length
  form.value = a ? { ...a } : { recipient: '', phone: '', region: '', detail: '', isDefault: fixedDefault.value }
}
function regionChanged(e: { detail: { value: string[] } }) {
  if (form.value) form.value.region = e.detail.value.join(' ')
}
function defaultChanged(e: Event) {
  if (form.value) form.value.isDefault = (e as CustomEvent<{ value: boolean }>).detail.value
}
function save() {
  const v = form.value!
  if (!v.recipient.trim() || !v.detail.trim() || !v.region) return notify(new Error('请填写完整地址'))
  if (!/^1[3-9][0-9]{9}$/.test(v.phone)) return notify(new Error('请输入正确的手机号'))
  const { id, ...payload } = v
  run(() => request(id ? url + '/' + id : url, id ? 'PUT' : 'POST', payload))
}
function choose(a: Address) { run(() => request(url + '/' + a.id + '/default', 'PUT')) }

/** 通过微信原生地址簿导入：仅填入本页地址表单，不额外保存到其他位置。 */
function importWechat() {
  if (busy.value) return
  ;(uni.chooseAddress as any)({
    success(res: any) {
      const recipient = String(res?.userName || '').trim()
      const phone = String(res?.telNumber || '').replace(/[^0-9]/g, '')
      const region = [res?.provinceName, res?.cityName, res?.countyName].filter(Boolean).join(' ').trim()
      const detail = String(res?.detailInfo || '').trim()
      if (!recipient || !detail || !region) return notify(new Error('微信地址信息不完整，请手动填写'))
      if (!/^1[3-9][0-9]{9}$/.test(phone)) return notify(new Error('微信地址中的手机号无效，请手动填写'))
      const payload: Address = { recipient, phone, region, detail, isDefault: rows.value.length === 0 }
      run(() => request(url, 'POST', payload), '已导入微信地址')
    },
    fail(err: any) {
      const msg = String(err?.errMsg || '')
      if (msg.includes('cancel')) return
      if (msg.includes('auth')) return notify(new Error('请在设置中允许使用通讯地址后重试'))
      notify(new Error('当前环境不支持导入微信地址，请手动填写'))
    }
  })
}
async function remove(a: Address) {
  const res = await uni.showModal({ title: '删除地址', content: '确认删除这条收货地址吗？' })
  if (res.confirm) run(() => request(url + '/' + a.id, 'DELETE'))
}
</script>
<style scoped>
.select-tip {
  margin-bottom: 20rpx;
  padding: 16rpx 24rpx;
  border-radius: 16rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 24rpx;
}

.form-card { background: var(--card); border-radius: var(--radius); padding: 12rpx 28rpx; box-shadow: var(--shadow); }
.form-title { font-size: 32rpx; font-weight: 700; padding: 24rpx 0 12rpx; }
.field {
  display: flex;
  align-items: center;
  gap: 20rpx;
  padding: 26rpx 0;
  border-bottom: 1rpx solid var(--line);
}
.field:last-child { border-bottom: none; }
.field-label { width: 168rpx; flex-shrink: 0; font-size: 27rpx; color: var(--text-2); }
.field-input { flex: 1; font-size: 28rpx; color: var(--text); }
.ph { color: var(--text-3); font-size: 26rpx; }
.field-picker { flex: 1; font-size: 28rpx; color: var(--text); display: flex; justify-content: space-between; align-items: center; }
.arrow { color: var(--text-3); font-size: 34rpx; }
.switch-row { justify-content: space-between; }
.form-actions { display: flex; gap: 20rpx; margin-top: 32rpx; }
.btn { flex: 1; height: 80rpx; line-height: 80rpx; margin: 0; font-size: 28rpx; font-weight: 600; border-radius: 999rpx; }
.btn.ghost { background: var(--card); color: var(--text-2); box-shadow: var(--shadow); }
.btn.primary { background: var(--brand-deep); color: #FFFFFF; }
.btn[disabled] { opacity: 0.5; }

.addr-card { padding: 26rpx 28rpx; }
.addr-card.selectable:active { background: #FBF9F3; }
.addr-top { display: flex; align-items: center; gap: 16rpx; flex-wrap: wrap; }
.name { font-size: 30rpx; font-weight: 700; color: var(--text); }
.phone { font-size: 26rpx; color: var(--text-2); }
.tag { padding: 4rpx 14rpx; border-radius: 999rpx; background: var(--brand-soft); color: var(--brand); font-size: 20rpx; }
.detail { margin-top: 12rpx; font-size: 26rpx; color: var(--text-2); line-height: 1.65; word-break: break-all; }
.actions { display: flex; gap: 34rpx; margin-top: 22rpx; padding-top: 20rpx; border-top: 1rpx solid var(--line); font-size: 24rpx; color: var(--text-2); }
.act.delete { color: var(--accent); }

.import-btn {
  margin-top: 12rpx;
  height: 82rpx;
  line-height: 82rpx;
  background: var(--card);
  color: var(--brand);
  font-size: 27rpx;
  font-weight: 600;
  border-radius: 999rpx;
  box-shadow: var(--shadow);
  border: 1rpx solid var(--brand-soft);
}
.import-btn[disabled] { opacity: 0.6; color: var(--brand); }
.add-btn {
  margin-top: 16rpx;
  height: 84rpx;
  line-height: 84rpx;
  background: var(--brand-deep);
  color: #FFFFFF;
  font-size: 29rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.add-btn[disabled] { opacity: 0.6; color: #FFFFFF; }
</style>
