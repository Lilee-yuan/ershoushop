<template>
  <view class="wrap agree-page">
    <view class="tabs">
      <view :class="['tab', type === 'terms' ? 'on' : '']" @click="switchTo('terms')">用户协议</view>
      <view :class="['tab', type === 'privacy' ? 'on' : '']" @click="switchTo('privacy')">隐私政策</view>
    </view>

    <view class="card doc">
      <view class="doc-title">{{ type === 'terms' ? '拾光集用户服务协议' : '拾光集隐私政策' }}</view>
      <view class="doc-updated">更新日期：2026 年 12 月</view>
      <view v-for="(s, i) in sections" :key="i" class="sec">
        <view class="sec-title">{{ i + 1 }}. {{ s.h }}</view>
        <view class="sec-body">{{ s.b }}</view>
      </view>
      <view class="doc-foot">如对本协议有任何疑问，可通过「我的 → 帮助与客服」联系在线客服。</view>
    </view>

    <button class="agree-btn" @click="agree">我已阅读并同意</button>
    <view class="foot-note">拾光集 · 让旧物继续发光</view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'

type Section = { h: string; b: string }
type DocType = 'terms' | 'privacy'

const PRIVACY_KEY = 'mall-privacy-agreed'
const type = ref<DocType>('privacy')

const terms: Section[] = [
  { h: '服务说明', b: '拾光集是面向个人用户的二手图书与服装回收、质检、销售平台（微信小程序）。平台回收个人闲置的二手图书与服装，经品相核验后再次销售；平台上在售商品均为二手商品，不是全新商品。' },
  { h: '账号与登录', b: '您通过微信授权登录使用本服务。请妥善保管您的微信账号及登录状态，因您主动出借账号造成的损失由您自行承担；如发现账号异常，请及时联系在线客服。' },
  { h: '商品与品相', b: '图书按品相分为全新、几乎全新、品相良好、可接受，并按品相分别定价；服装为一件一码的孤品，可能存在正常使用痕迹，具体以商品详情及瑕疵披露为准。受拍摄光线、显示设备影响，实物颜色可能与图片略有差异。' },
  { h: '下单与支付', b: '提交订单后请在页面显示的支付有效期内完成支付，超时未支付的订单将自动取消并释放库存。本服务支持微信支付及账户余额支付，余额不足时无法使用余额支付。' },
  { h: '回收与结算', b: '您提交回收单后，平台按约定方式上门取件或接收快递，并依据物品实际品相、真伪及完整性进行质检估价。您确认结算后，款项进入您的账户余额，可在余额页申请提现。' },
  { h: '退款与售后', b: '订单支付后可在订单详情申请退款，由商家审核处理：余额支付退款退回余额，微信支付退款原路退回微信。未发货订单退款成功后订单取消、库存恢复；已发货订单请如实说明退款原因并配合核实。二手商品不适用无理由退换，如商品与描述明显不符，请及时联系在线客服处理。' },
  { h: '余额与提现', b: '回收结算款、退款等进入账户余额，可用于支付订单或申请提现。申请提现时请填写真实、有效的收款账号，商家审核通过后打款；因信息有误被驳回的，对应金额将退回余额。' },
  { h: '用户行为规范', b: '不得利用本服务从事违法违规、虚假交易、恶意退款、套现、扰乱平台秩序等行为；不得提交盗版、违禁或来源不合法的物品进行回收。如发现违规行为，平台有权限制或终止相关服务。' },
  { h: '协议变更与终止', b: '平台可能根据业务调整更新本协议，更新后会在小程序内公示；如您继续使用本服务，视为接受更新后的内容。您可通过在线客服申请注销账号。' },
  { h: '免责与争议', b: '因不可抗力、网络故障或第三方支付、物流原因导致的服务中断或延迟，平台将尽力协助处理；因二手商品固有使用痕迹产生的合理差异，不视为质量问题。因本协议产生的争议，双方应先友好协商，协商不成的，可依法向平台所在地有管辖权的人民法院提起诉讼。' }
]

const privacy: Section[] = [
  { h: '我们收集的信息', b: '微信登录标识（openid），用于识别您的账号；您主动填写的昵称、头像、手机号，用于资料展示、登录识别与客服联系；收货地址（收货人、手机号、所在地区、详细地址），用于订单配送；订单与支付信息（商品、金额、支付渠道、支付流水号），用于交易、支付与售后处理；回收信息（回收渠道、物品信息、自评品相、质检结果），用于回收估价与结算；余额与提现信息（余额变动流水、提现收款方式及收款账号），用于余额结算与打款。我们不会收集与上述服务无关的个人信息。' },
  { h: '信息的使用', b: '上述信息仅用于提供登录、下单、支付、发货、退款、回收质检、结算提现、客服处理及安全风控等服务；未经您的同意，我们不会将您的个人信息用于其他目的。' },
  { h: '信息的共享', b: '为完成支付，我们会在必要范围内向微信支付提供订单与支付信息；为完成配送，我们会向物流服务方提供收货人姓名、电话及地址；为完成提现打款，我们会使用您填写的收款方式与账号。除法律法规规定或取得您明确同意外，我们不会向其他第三方出售或提供您的个人信息。' },
  { h: '信息的存储与保护', b: '您的信息存储于中华人民共和国境内，保存期限为实现服务目的所必需的最短时间，法律另有规定的除外。我们采取访问控制、加密传输等措施保护信息安全；如发生个人信息安全事件，我们将依法及时告知并上报。' },
  { h: '您的权利', b: '您可在小程序内查看、更正个人资料、收货地址与提现记录；可通过「我的 → 帮助与客服」联系在线客服申请注销账号或删除相关信息，法律法规要求留存的交易记录将在法定期限内保存。' },
  { h: '权限说明', b: '仅在您主动点击授权时，我们才会使用微信收货地址等能力；拒绝授权不影响您手动填写地址及使用其他功能。' },
  { h: '未成年人保护', b: '未满 14 周岁的未成年人请在监护人同意和指导下使用本服务；如监护人发现未成年人未经同意使用本服务，可联系客服处理。' },
  { h: '政策更新与联系方式', b: '本政策更新时将在小程序内公示。如您对本政策有疑问、意见或投诉，可通过「我的 → 帮助与客服」联系在线客服，我们将在 15 个工作日内处理并回复。' }
]

const sections = computed<Section[]>(() => (type.value === 'terms' ? terms : privacy))

onLoad((options) => {
  if (options?.type === 'terms') switchTo('terms')
  else switchTo('privacy')
})

function switchTo(t: DocType) {
  type.value = t
  uni.setNavigationBarTitle({ title: t === 'terms' ? '用户协议' : '隐私政策' })
}

function agree() {
  try { uni.setStorageSync(PRIVACY_KEY, Date.now()) } catch { /* 忽略 */ }
  uni.showToast({ title: '感谢您的阅读', icon: 'success' })
  setTimeout(() => {
    const pages = getCurrentPages()
    if (pages.length > 1) uni.navigateBack()
  }, 500)
}
</script>

<style scoped>
.agree-page { padding-top: 24rpx; }
.tabs {
  display: flex;
  gap: 12rpx;
  padding: 8rpx;
  margin-bottom: 24rpx;
  border-radius: 999rpx;
  background: var(--card);
  box-shadow: var(--shadow);
}
.tab {
  flex: 1;
  text-align: center;
  padding: 16rpx 0;
  border-radius: 999rpx;
  font-size: 27rpx;
  color: var(--text-2);
}
.tab.on { background: var(--brand-deep); color: #FFFFFF; font-weight: 600; }
.doc { padding: 32rpx 30rpx; }
.doc-title { font-size: 36rpx; font-weight: 700; color: var(--text); letter-spacing: 1rpx; }
.doc-updated { margin-top: 8rpx; font-size: 22rpx; color: var(--text-3); padding-bottom: 20rpx; border-bottom: 1rpx solid var(--line); }
.sec { margin-top: 26rpx; }
.sec-title { font-size: 28rpx; font-weight: 700; color: var(--brand-deep); margin-bottom: 10rpx; }
.sec-body { font-size: 25rpx; line-height: 1.8; color: var(--text-2); text-align: justify; word-break: break-word; }
.doc-foot { margin-top: 30rpx; padding-top: 22rpx; border-top: 1rpx solid var(--line); font-size: 23rpx; color: var(--text-3); line-height: 1.7; }
.agree-btn {
  margin-top: 28rpx;
  height: 84rpx;
  line-height: 84rpx;
  background: var(--brand-deep);
  color: #FFFFFF;
  font-size: 29rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.foot-note { text-align: center; font-size: 22rpx; color: var(--text-3); padding: 24rpx 0 20rpx; letter-spacing: 1rpx; }
</style>
