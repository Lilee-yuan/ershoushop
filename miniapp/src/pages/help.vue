<template>
  <view class="wrap help-page">
    <view class="help-hero">
      <view class="hero-title">需要帮助？</view>
      <view class="hero-sub">二手好物 · 品相透明 · 售后有保障</view>
      <button class="contact-btn" open-type="contact">联系在线客服</button>
    </view>

    <view class="card">
      <view class="block-title">常见问题</view>
      <view v-for="(f, i) in faqs" :key="f.q" class="faq" @click="open = open === i ? -1 : i">
        <view class="faq-q">
          <text class="q-mark">Q</text>
          <text class="q-text">{{ f.q }}</text>
          <text class="q-arrow">{{ open === i ? '−' : '+' }}</text>
        </view>
        <view v-if="open === i" class="faq-a">{{ f.a }}</view>
      </view>
    </view>

    <view class="card">
      <view class="block-title">品相分级说明</view>
      <view v-for="g in grades" :key="g.name" class="grade-row">
        <text class="grade-name">{{ g.name }}</text>
        <text class="grade-desc">{{ g.desc }}</text>
      </view>
    </view>

    <view class="foot-links">
      <text @click="goAgreement('terms')">《用户协议》</text>
      <text @click="goAgreement('privacy')">《隐私政策》</text>
    </view>
    <view class="foot-note">拾光集 · 让旧物继续发光</view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'

const open = ref(0)

const faqs = [
  {
    q: '平台上的商品是全新的吗？',
    a: '不是全新商品。平台只回收二手图书和服装，经品相核验后再次上架销售。图书按品相拆分为多个规格；服装为一件一码的孤品，仅此一件。'
  },
  {
    q: '品相分级怎么看？',
    a: '图书与服装按「全新 / 几乎全新 / 品相良好 / 可接受」四级标注，具体说明见本页下方。每件服装会在详情「瑕疵披露」中写明使用痕迹，请结合描述谨慎下单。'
  },
  {
    q: '同一本书为什么价格不一样？',
    a: '同一本书可能回收多本，品相不同会拆分为不同规格分别定价。您可在商品详情选择具体品相，下单价格以所选品相为准。'
  },
  {
    q: '下单后多久内要支付？',
    a: '下单后请在订单详情中显示的倒计时内完成支付。超时未支付的订单会自动取消并释放库存，如仍需购买请重新下单。'
  },
  {
    q: '可以用余额支付吗？',
    a: '可以。回收结算款会进入「我的余额」，订单详情在余额充足时会显示「余额支付」，确认后立即扣款并发货。余额支付发生的退款会退回余额。'
  },
  {
    q: '如何申请退款？',
    a: '支付成功后可在订单详情点击「申请退款」并填写原因，等待商家审核。审核通过后：余额支付退回余额，微信支付原路退回微信。未发货订单退款成功后订单取消、库存恢复；已发货或已完成订单请配合商家核实。'
  },
  {
    q: '余额如何提现？',
    a: '进入「我的 → 我的余额」，点击「申请提现」，填写金额、选择微信/支付宝/银行卡并填写收款账号。商家审核通过后打款；若被驳回，对应金额会退回余额并记录原因。'
  },
  {
    q: '怎么回收旧书旧衣？',
    a: '在首页点击「旧书旧衣 · 有偿回收」或进入「我的 → 我的回收」发起回收单，选择上门取件或快递寄卖。图书输入或扫码 ISBN 后，按「封面封底、书脊、内页与切口、正版与完整性」逐项完成品相自查，并上传至少 2 张实拍（封面/书脊 + 版权页或瑕疵处）；服装选择品类、填写尺码/颜色/材质后，按「面料与表面、版型与结构、配件与水洗标、正品与卫生」逐项自查，并上传至少 2 张实拍（整体平铺 + 水洗标或瑕疵处）。系统自动算分定品相并给出预估价，提交后商家按同一份清单逐项质检、生成正式报价，你确认后结算至余额。'
  },
  {
    q: '预估回收价是怎么算的？',
    a: '预估回收价 = 品类基础价 × 品相系数 × 市场行情系数。图书和服装的品相都不靠主观口头选择：按四项自查清单从 100 分起扣（满分=几乎全新 90 分及以上 / 70～89 分=品相良好 / 50～69 分=可接受，低于 50 分或命中不回收项则不回收；图书如缺页、严重破损、疑似盗版，服装如破洞、严重破损、疑似仿品、明显异味霉变），再代入对应系数（几乎全新 0.45 / 品相良好 0.30 / 可接受 0.15）；行情系数会参考同款在架售价、库存与近 30 天动销情况浮动。点击物品下方的「查看计价明细」可看到完整计算过程。预估价仅供参考，到货后质检员按同一清单复核并由系统重算成交价；如不认可报价可拒绝，回收单终止并退回物品。'
  },
  {
    q: '发货后在哪看物流？',
    a: '商家发货时需要填写物流单号。您可在订单详情「物流信息」查看并复制单号、查看发货时间；收到商品后请点击「确认收货」。'
  },
  {
    q: '二手商品可以无理由退换吗？',
    a: '二手商品存在正常使用痕迹，商品详情会如实披露，暂不支持无理由退换。若收到的商品与描述、品相明显不符，请在订单详情申请退款或联系在线客服处理。'
  }
]

const grades = [
  { name: '全新', desc: '未使用或仅拆封，接近全新状态' },
  { name: '几乎全新', desc: '轻微使用痕迹，无明显瑕疵' },
  { name: '品相良好', desc: '有正常使用痕迹，不影响阅读或穿着' },
  { name: '可接受', desc: '使用痕迹较明显，具体瑕疵已在详情披露' }
]

function goAgreement(type: string) {
  uni.navigateTo({ url: '/pages/agreement?type=' + type })
}
</script>

<style scoped>
.help-page { padding-top: 24rpx; }
.help-hero {
  margin-bottom: 24rpx;
  padding: 40rpx 32rpx;
  border-radius: 32rpx;
  background: linear-gradient(135deg, #244A3F 0%, #3B6657 100%);
  color: #FBF7EC;
  box-shadow: 0 12rpx 32rpx rgba(36, 74, 63, 0.22);
}
.hero-title { font-size: 40rpx; font-weight: 700; letter-spacing: 2rpx; }
.hero-sub { margin-top: 10rpx; font-size: 24rpx; opacity: 0.82; }
.contact-btn {
  margin: 28rpx 0 0;
  height: 76rpx;
  line-height: 76rpx;
  background: #FBF7EC;
  color: var(--brand-deep);
  font-size: 28rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.block-title { font-size: 30rpx; font-weight: 700; color: var(--text); margin-bottom: 12rpx; }
.faq { padding: 22rpx 0; border-bottom: 1rpx solid var(--line); }
.faq:last-child { border-bottom: none; padding-bottom: 4rpx; }
.faq-q { display: flex; align-items: flex-start; gap: 14rpx; }
.q-mark {
  flex-shrink: 0;
  width: 36rpx;
  height: 36rpx;
  line-height: 36rpx;
  text-align: center;
  border-radius: 10rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 22rpx;
  font-weight: 700;
  margin-top: 4rpx;
}
.q-text { flex: 1; font-size: 28rpx; font-weight: 600; color: var(--text); line-height: 1.5; }
.q-arrow { flex-shrink: 0; font-size: 34rpx; color: var(--text-3); line-height: 1.2; }
.faq-a {
  margin-top: 14rpx;
  padding: 20rpx 22rpx;
  border-radius: 16rpx;
  background: var(--bg);
  font-size: 25rpx;
  line-height: 1.75;
  color: var(--text-2);
}
.grade-row { display: flex; gap: 20rpx; padding: 18rpx 0; border-bottom: 1rpx solid var(--line); font-size: 26rpx; }
.grade-row:last-child { border-bottom: none; }
.grade-name { flex-shrink: 0; width: 150rpx; font-weight: 600; color: var(--brand); }
.grade-desc { flex: 1; color: var(--text-2); line-height: 1.6; }
.foot-links { display: flex; justify-content: center; gap: 28rpx; padding: 20rpx 0 8rpx; font-size: 25rpx; color: var(--brand); }
.foot-note { text-align: center; font-size: 22rpx; color: var(--text-3); padding: 16rpx 0 20rpx; letter-spacing: 1rpx; }
</style>
