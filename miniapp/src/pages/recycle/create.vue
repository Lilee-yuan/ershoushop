<template>
  <view class="wrap recycle-create">
    <!-- 三步向导：拍照识别 → 确认成色 → 透明出价 -->
    <view class="steps">
      <view class="step" :class="{ on: step >= 1, done: step > 1 }">
        <view class="step-dot">{{ step > 1 ? '✓' : '1' }}</view>
        <text class="step-name">拍照识别</text>
      </view>
      <view class="step-line" :class="{ on: step >= 2 }" />
      <view class="step" :class="{ on: step >= 2, done: step > 2 }">
        <view class="step-dot">{{ step > 2 ? '✓' : '2' }}</view>
        <text class="step-name">确认成色</text>
      </view>
      <view class="step-line" :class="{ on: step >= 3 }" />
      <view class="step" :class="{ on: step >= 3 }">
        <view class="step-dot">3</view>
        <text class="step-name">透明出价</text>
      </view>
    </view>

    <!-- 估价汇总（第 3 步展示） -->
    <view v-if="step === 3" class="hero">
      <view class="hero-top">
        <view>
          <view class="hero-title">旧书旧衣 · 在线估价</view>
          <view class="hero-sub">逐项自查品相实时试算，到货质检按同一清单复核后结算</view>
        </view>
        <view class="hero-tag">先估价 · 后寄出</view>
      </view>
      <view class="hero-price">
        <text class="hero-label">预估回收总额</text>
        <view class="hero-amount">
          <text class="hero-symbol">¥</text>
          <text class="hero-num">{{ estimateTotal }}</text>
          <text v-if="estimating" class="hero-loading">试算中…</text>
        </view>
      </view>
      <view class="hero-foot">
        <text>共 {{ itemCount }} 件</text>
        <text v-if="bookCount">图书 {{ bookCount }} 本</text>
        <text v-if="clothCount">服装 {{ clothCount }} 件</text>
        <text v-if="pendingCount" class="warn">{{ pendingCount }} 件待补充</text>
      </view>
      <view class="hero-note">
        <text v-if="estimateError" class="err">{{ estimateError }}</text>
        <text v-else>预估仅供参考，最终以到货质检品相与报价为准；确认报价前可随时拒绝。</text>
      </view>
    </view>

    <!-- 回收渠道（第 3 步选择） -->
    <view v-if="step === 3" class="section">
      <view class="section-title">回收渠道</view>
      <view class="channel-row">
        <view :class="['channel', channel === 'HOME' ? 'active' : '']" @click="channel = 'HOME'">
          <view class="channel-name">上门取件</view>
          <view class="channel-sub">预约后上门揽收</view>
          <view class="channel-tip">适合 3 件以上 · 省心</view>
        </view>
        <view :class="['channel', channel === 'COURIER' ? 'active' : '']" @click="channel = 'COURIER'">
          <view class="channel-name">快递寄卖</view>
          <view class="channel-sub">自行寄出，质检后结算</view>
          <view class="channel-tip">适合小件 · 运费自理</view>
        </view>
      </view>
    </view>

    <!-- 图书 -->
    <view class="section">
      <view class="section-head">
        <view>
          <text class="section-title">二手图书</text>
          <view class="section-sub">{{ step === 1 ? '拍照或扫码录入 ISBN，上传至少 2 张实拍' : '按实物逐项完成品相自查，完成即实时出价' }}</view>
        </view>
        <text class="section-count">{{ books.length }} 本</text>
      </view>
      <view v-if="!books.length" class="blank">还没有添加图书，点击下方按钮开始估价</view>
      <view v-for="(b, i) in books" :key="b.key" class="item">
        <view class="item-head">
          <text class="item-index">图书 {{ i + 1 }}</text>
          <text class="del" @click="removeBook(i)">删除</text>
        </view>
        <template v-if="step === 1">
          <view class="field-row">
            <input
              class="field isbn-input" :value="b.isbn" type="text" maxlength="13"
              placeholder="10 或 13 位 ISBN（书背条码下）" placeholder-class="ph"
              @input="onIsbnInput(i, $event)"
            />
            <view class="scan-btn" @click="scanIsbn(i)">扫码</view>
          </view>
          <view v-if="b.isbn && !isbnOk(b.isbn)" class="field-tip">需填写完整的 10 或 13 位 ISBN</view>
          <view v-else-if="isbnOk(b.isbn)" class="field-tip ok">ISBN 已记录 · 完成品相自查后自动匹配书目并出价</view>

          <view class="photo-head">
            <text class="sub-label no-req">实物照片<text class="req">至少 2 张</text></text>
            <text class="photo-tip">封面/书脊 + 版权页或瑕疵处</text>
          </view>
          <view class="photos">
            <view v-for="(img, idx) in b.images" :key="img" class="photo">
              <image class="photo-img" :src="assetUrl(img)" mode="aspectFill" @click="previewBookImages(b, idx)" />
              <view class="photo-del" @click.stop="removeBookImage(i, idx)">×</view>
            </view>
            <view v-if="b.images.length < 4" class="photo add-photo" @click="chooseBookImages(i)">
              <text class="plus">{{ b.uploading ? '…' : '＋' }}</text>
              <text class="photo-add-text">{{ b.uploading ? '上传中' : '添加照片' }}</text>
            </view>
          </view>
        </template>
        <template v-else>
        <view v-if="b.quote && b.quote.valid" class="book-meta" :class="{ unknown: !b.quote.known }">
          <template v-if="b.quote.known">
            <view class="book-title">{{ b.quote.title || ('ISBN ' + b.isbn) }}</view>
            <view class="book-line">{{ bookMetaLine(b.quote) }}</view>
            <view class="book-badge">已匹配书目</view>
          </template>
          <template v-else>
            <view class="book-title">暂未收录该 ISBN</view>
            <view class="book-line">将按通用二手图书估价，质检时为你补录书名与作者。</view>
          </template>
        </view>
        <view v-if="b.quote && !b.quote.valid && condState(b.condition).complete" class="field-tip warn">{{ b.quote.error }}</view>

        <view v-if="step === 2" class="grade-block">
          <view class="grade-head">
            <text class="label">品相自查（按实物逐项选择）</text>
            <text class="grade-current" :class="{ pending: !condState(b.condition).complete }">
              {{ condState(b.condition).complete ? `${condState(b.condition).gradeLabel} · ${condState(b.condition).score} 分` : `还差 ${condState(b.condition).remaining} 项` }}
            </text>
          </view>
          <view v-for="q in bookRubric" :key="q.key" class="cond-q">
            <view class="cond-q-label">{{ q.label }}<text class="cond-q-hint">{{ q.hint }}</text></view>
            <view class="grades">
              <view
                v-for="opt in q.options" :key="opt.key" class="grade"
                :class="{ active: b.condition[q.key] === opt.key, danger: !!opt.reject }"
                @click="b.condition[q.key] = opt.key"
              >{{ opt.label }}</view>
            </view>
          </view>
          <view class="grade-desc" :class="{ invalid: condState(b.condition).complete && !condState(b.condition).valid }">
            <template v-if="!condState(b.condition).complete">全部选完后自动给出品相与预估价；自查仅作预估，到货质检会按同一清单复核。</template>
            <template v-else>{{ condState(b.condition).valid ? `${condState(b.condition).gradeLabel}：${condState(b.condition).note}` : condState(b.condition).note }}</template>
          </view>
        </view>

        <view v-if="b.quote && b.quote.valid" class="quote-box">
          <view class="quote-main">
            <text class="quote-label">预估回收价</text>
            <text class="quote-price">¥{{ money(b.quote.estimatePrice) }}</text>
          </view>
          <view class="quote-toggle" @click="toggleQuote(b.key)">
            <text>{{ openKey === b.key ? '收起计价明细' : '查看计价明细' }}</text>
            <text class="arrow">{{ openKey === b.key ? '▴' : '▾' }}</text>
          </view>
          <view v-if="openKey === b.key" class="breakdown">
            <view v-for="row in breakdown(b.quote)" :key="row.label" class="bd-row">
              <text>{{ row.label }}</text><text>{{ row.value }}</text>
            </view>
            <view v-for="(note, ni) in quoteNotes(b.quote)" :key="ni" class="bd-note">{{ note }}</view>
            <view class="bd-total">
              <text>预估回收价</text><text>¥{{ money(b.quote.estimatePrice) }}</text>
            </view>
          </view>
        </view>
        </template>
      </view>
      <view v-if="step === 1" class="add" @click="addBook">＋ 添加图书</view>
    </view>

    <!-- 服装 -->
    <view class="section">
      <view class="section-head">
        <view>
          <text class="section-title">二手服装</text>
          <view class="section-sub">{{ step === 1 ? '选择品类并补充信息，上传至少 2 张实拍' : '按清单逐项自查成色，完成即实时出价' }}</view>
        </view>
        <text class="section-count">{{ clothes.length }} 件</text>
      </view>
      <view v-if="!clothes.length" class="blank">还没有添加服装，点击下方按钮开始估价</view>
      <view v-for="(c, i) in clothes" :key="c.key" class="item">
        <view class="item-head">
          <text class="item-index">服装 {{ i + 1 }}</text>
          <text class="del" @click="removeCloth(i)">删除</text>
        </view>

        <template v-if="step === 1">
          <view class="sub-label">品类<text class="req">必选</text></view>
          <view class="chips">
            <view
              v-for="cat in clothingCategories" :key="cat" class="chip"
              :class="{ active: c.categoryName === cat }" @click="c.categoryName = cat"
            >{{ cat }}</view>
          </view>

          <view class="two-col">
            <input class="field" v-model="c.brand" maxlength="30" placeholder="品牌（选填）" placeholder-class="ph" />
            <input class="field" v-model="c.size" maxlength="12" placeholder="尺码（M / 均码）" placeholder-class="ph" />
          </view>
          <view class="two-col">
            <input class="field" v-model="c.color" maxlength="12" placeholder="颜色（选填）" placeholder-class="ph" />
            <input class="field" v-model="c.material" maxlength="20" placeholder="材质（棉 / 羊毛）" placeholder-class="ph" />
          </view>
          <textarea
            class="field area" v-model="c.desc" maxlength="200"
            placeholder="补充描述：购买年份、穿着次数、瑕疵等（选填）" placeholder-class="ph"
          />

          <view class="photo-head">
            <text class="sub-label no-req">实物照片<text class="req">至少 2 张</text></text>
            <text class="photo-tip">整体平铺 + 水洗标或瑕疵处</text>
          </view>
          <view class="photos">
            <view v-for="(img, idx) in c.images" :key="img" class="photo">
              <image class="photo-img" :src="assetUrl(img)" mode="aspectFill" @click="previewImages(c, idx)" />
              <view class="photo-del" @click.stop="removeImage(i, idx)">×</view>
            </view>
            <view v-if="c.images.length < 3" class="photo add-photo" @click="chooseImages(i)">
              <text class="plus">{{ c.uploading ? '…' : '＋' }}</text>
              <text class="photo-add-text">{{ c.uploading ? '上传中' : '添加照片' }}</text>
            </view>
          </view>
        </template>
        <template v-else>
        <view v-if="c.quote && !c.quote.valid && clothState(c.condition).complete" class="field-tip warn">{{ c.quote.error }}</view>

        <view v-if="step === 2" class="grade-block">
          <view class="grade-head">
            <text class="label">品相自查（按实物逐项选择）</text>
            <text class="grade-current" :class="{ pending: !clothState(c.condition).complete }">
              {{ clothState(c.condition).complete ? `${clothState(c.condition).gradeLabel} · ${clothState(c.condition).score} 分` : `还差 ${clothState(c.condition).remaining} 项` }}
            </text>
          </view>
          <view v-for="q in clothingRubric" :key="q.key" class="cond-q">
            <view class="cond-q-label">{{ q.label }}<text class="cond-q-hint">{{ q.hint }}</text></view>
            <view class="grades">
              <view
                v-for="opt in q.options" :key="opt.key" class="grade"
                :class="{ active: c.condition[q.key] === opt.key, danger: !!opt.reject }"
                @click="c.condition[q.key] = opt.key"
              >{{ opt.label }}</view>
            </view>
          </view>
          <view class="grade-desc" :class="{ invalid: clothState(c.condition).complete && !clothState(c.condition).valid }">
            <template v-if="!clothState(c.condition).complete">全部选完后自动给出品相与预估价；自查仅作预估，到货质检会按同一清单复核。</template>
            <template v-else>{{ clothState(c.condition).valid ? `${clothState(c.condition).gradeLabel}：${clothState(c.condition).note}` : clothState(c.condition).note }}</template>
          </view>
        </view>

        <view v-if="c.quote && c.quote.valid" class="quote-box">
          <view class="quote-main">
            <text class="quote-label">预估回收价</text>
            <text class="quote-price">¥{{ money(c.quote.estimatePrice) }}</text>
          </view>
          <view class="quote-toggle" @click="toggleQuote(c.key)">
            <text>{{ openKey === c.key ? '收起计价明细' : '查看计价明细' }}</text>
            <text class="arrow">{{ openKey === c.key ? '▴' : '▾' }}</text>
          </view>
          <view v-if="openKey === c.key" class="breakdown">
            <view v-for="row in breakdown(c.quote)" :key="row.label" class="bd-row">
              <text>{{ row.label }}</text><text>{{ row.value }}</text>
            </view>
            <view v-for="(note, ni) in quoteNotes(c.quote)" :key="ni" class="bd-note">{{ note }}</view>
            <view class="bd-total">
              <text>预估回收价</text><text>¥{{ money(c.quote.estimatePrice) }}</text>
            </view>
          </view>
        </view>
        </template>
      </view>
      <view v-if="step === 1" class="add" @click="addCloth">＋ 添加服装</view>
    </view>

    <!-- 估价说明（第 3 步展示） -->
    <view v-if="step === 3" class="section notes">
      <view class="section-title">估价说明</view>
      <view class="note-item">
        <text class="dot">1</text>
        <text class="note-text">图书按封面封底、书脊、内页与正版性逐项自查：100 分起扣，满分=几乎全新（90 分及以上）、70～89 分=品相良好、50～69 分=可接受；低于 50 分或命中缺页、严重破损、疑似盗版则不回收。</text>
      </view>
      <view class="note-item">
        <text class="dot">2</text>
        <text class="note-text">服装同样按「面料与表面、版型与结构、配件与水洗标、正品与卫生」逐项自查，使用同一套 100 分起扣与品相分档规则；破洞、严重破损、疑似仿品或明显异味霉变不回收。</text>
      </view>
      <view class="note-item">
        <text class="dot">3</text>
        <text class="note-text">预估回收价 = 品类基础价 × 品相系数 × 市场行情系数；行情系数会参考同款在架售价、库存与近 30 天动销动态浮动。</text>
      </view>
      <view class="note-item">
        <text class="dot">4</text>
        <text class="note-text">到货后质检员按同一份清单逐项核对实物并拍照留档，系统按质检清单重新定品相、算成交价；与自查不一致时会展示差异，你可在回收单详情确认接受或拒绝。</text>
      </view>
      <view class="note-item">
        <text class="dot">5</text>
        <text class="note-text">图书请上传至少 2 张实拍（封面/书脊 + 版权页或瑕疵处），服装请上传至少 2 张实拍（整体平铺 + 水洗标或瑕疵处）；照片是自查与质检核对的重要依据。</text>
      </view>
      <view class="note-link" @click="goHelp">查看回收常见问题 ›</view>
    </view>

    <view class="bar-placeholder" />
    <view class="action-bar">
      <view class="bar-sum">
        <text class="bar-label">{{ barLabel }}</text>
        <text v-if="step === 3" class="bar-amount">¥{{ estimateTotal }}</text>
        <text v-else class="bar-step">第 {{ step }} / 3 步</text>
      </view>
      <view v-if="step > 1" class="btn-ghost" :class="{ disabled: busy }" @click="prevStep">上一步</view>
      <button v-if="step < 3" class="submit" @click="nextStep">下一步</button>
      <button v-else class="submit" :disabled="busy" :loading="busy" @click="submit">
        {{ busy ? '提交中…' : '提交回收单' }}
      </button>
    </view>
  </view>
</template>
<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { onHide } from '@dcloudio/uni-app'
import { request, publicRequest, notify, uploadImage, assetUrl } from '../../request'
import { subscribe } from '../../subscribe'
import { ensurePrivacy, gradeName } from '../../utils'
import {
  BOOK_CONDITION_RUBRIC, CLOTHING_CONDITION_RUBRIC,
  evaluateCondition, evaluateClothingCondition, conditionFromJson,
  type ConditionQuestion
} from '../../book-condition'

type Quote = {
  index?: number
  valid?: boolean
  error?: string
  itemType?: string
  isbn?: string
  title?: string | null
  author?: string | null
  publisher?: string | null
  known?: boolean
  matched?: boolean
  selfGrade?: string
  gradeLabel?: string
  categoryName?: string
  categoryId?: number | null
  basePrice?: number | string
  gradeFactor?: number | string
  grade?: string
  marketFactor?: number | string
  linkApplied?: boolean
  linkFactor?: number | string
  linkReason?: string | null
  linkSnapshotDate?: string | null
  linkStock?: number
  linkSales30?: number
  effectiveMarketFactor?: number | string
  bookBoost?: number | string
  bookDiscount?: number | string
  maxSalePrice?: number | string | null
  stockQty?: number
  estimatePrice?: number | string
  conditionScore?: number
  conditionSelections?: { key: string; label: string; option: string; optionLabel: string; deduction: number }[]
  conditionDefects?: string[]
}
type BookItem = {
  key: string; isbn: string; condition: Record<string, string>
  images: string[]; uploading: boolean; quote?: Quote
}
type ClothItem = {
  key: string; categoryName: string; brand: string; size: string; color: string; material: string
  desc: string; condition: Record<string, string>; images: string[]; uploading: boolean; quote?: Quote
}
type EstimateResp = { items: Quote[]; estimateTotal: number | string; itemCount: number; validCount: number }

const clothingCategories = ['上衣', '外套', '裤装', '裙装', '鞋靴', '包袋配饰']
const bookRubric = BOOK_CONDITION_RUBRIC
const clothingRubric = CLOTHING_CONDITION_RUBRIC
const condState = evaluateCondition
const clothState = evaluateClothingCondition

const channel = ref('HOME')
const books = ref<BookItem[]>([])
const clothes = ref<ClothItem[]>([])
const busy = ref(false)
const estimating = ref(false)
const estimateError = ref('')
const openKey = ref('')
const step = ref(1)
let uid = 0
const nextKey = () => 'it' + (++uid)

const itemCount = computed(() => books.value.length + clothes.value.length)
const bookCount = computed(() => books.value.filter(b => b.quote?.valid).length)
const clothCount = computed(() => clothes.value.filter(c => c.quote?.valid).length)
const validCount = computed(() => bookCount.value + clothCount.value)
const pendingCount = computed(() => books.value.filter(b => !b.quote?.valid).length + clothes.value.filter(c => !c.quote?.valid).length)
const estimateTotal = computed(() => {
  const sum = [...books.value, ...clothes.value]
    .filter(x => x.quote?.valid)
    .reduce((acc, x) => acc + Number(x.quote?.estimatePrice || 0), 0)
  return money(sum)
})
const selfDoneCount = computed(() =>
  books.value.filter(b => condState(b.condition).complete).length +
  clothes.value.filter(c => clothState(c.condition).complete).length
)
const barLabel = computed(() => {
  if (step.value === 1) return itemCount.value ? `已添加 ${itemCount.value} 件物品` : '拍照或扫码添加旧物'
  if (step.value === 2) return `品相自查 ${selfDoneCount.value}/${itemCount.value} 件`
  return !itemCount.value ? '尚未添加物品' : (validCount.value === itemCount.value ? `预估 ${itemCount.value} 件` : `已估 ${validCount.value}/${itemCount.value} 件`)
})

function money(v: unknown) {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(2) : '0.00'
}
function num(v: unknown, digits = 2) {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(digits) : (0).toFixed(digits)
}
function bookMetaLine(q: Quote) {
  const parts = [q.author, q.publisher].filter(Boolean)
  return parts.length ? parts.join(' · ') : '馆藏图书'
}
function breakdown(q?: Quote): { label: string; value: string }[] {
  if (!q?.valid) return []
  const rows: { label: string; value: string }[] = []
  if (q.conditionScore != null) {
    rows.push({ label: '品相自查评分', value: `${q.conditionScore} 分 · ${q.gradeLabel || gradeName(q.selfGrade)}` })
  }
  rows.push(
    { label: '品类基础价', value: '¥' + money(q.basePrice) },
    { label: `品相系数（${gradeName(q.selfGrade)}）`, value: '× ' + num(q.gradeFactor) },
    { label: '市场行情系数', value: '× ' + num(q.effectiveMarketFactor) }
  )
  return rows
}
function quoteNotes(q?: Quote) {
  if (!q?.valid) return []
  const notes: string[] = []
  const linkText = q.linkReason ? `：${q.linkReason}` : ''
  notes.push(`行情系数 ${num(q.effectiveMarketFactor)} = 品类行情 ${num(q.marketFactor)} × 动销联动 ${num(q.linkFactor)}${linkText}`)
  if (Number(q.bookBoost || 0) > 0) {
    notes.push(`在架同款最高售价 ¥${money(q.maxSalePrice)}（≥ ¥15），回收价上浮 10%`)
  }
  if (Number(q.bookDiscount || 0) > 0) {
    notes.push(`同款在架库存 ${q.stockQty ?? 0} 件（≥ 3 件），回收价下调 10%`)
  }
  return notes
}
function toggleQuote(key: string) {
  openKey.value = openKey.value === key ? '' : key
}

function addBook() {
  if (books.value.length >= 20) return notify(new Error('一次最多添加 20 本图书'))
  books.value.push({ key: nextKey(), isbn: '', condition: {}, images: [], uploading: false, quote: undefined })
}
function addCloth() {
  if (clothes.value.length >= 10) return notify(new Error('一次最多添加 10 件服装'))
  clothes.value.push({
    key: nextKey(), categoryName: '', brand: '', size: '', color: '', material: '',
    desc: '', condition: {}, images: [], uploading: false
  })
}
function removeBook(i: number) {
  if (books.value[i]?.uploading) return notify(new Error('图片上传中，请稍候再删除'))
  books.value.splice(i, 1)
}
function removeCloth(i: number) {
  if (clothes.value[i]?.uploading) return notify(new Error('图片上传中，请稍候再删除'))
  clothes.value.splice(i, 1)
}

function onIsbnInput(i: number, e: any) {
  const raw = String(e?.detail?.value ?? '').replace(/[^0-9Xx]/g, '').slice(0, 13).toUpperCase()
  books.value[i].isbn = raw
}
function scanIsbn(i: number) {
  uni.scanCode({
    scanType: ['barCode'],
    success: (res: any) => {
      const raw = String(res?.result ?? '').replace(/[^0-9Xx]/g, '').slice(0, 13).toUpperCase()
      if (!raw) return notify(new Error('未识别到 ISBN，请手动输入'))
      books.value[i].isbn = raw
    },
    fail: () => notify(new Error('扫码未完成，可手动输入 ISBN'))
  })
}

async function chooseBookImages(i: number) {
  const b = books.value[i]
  if (!b || b.uploading) return
  const remain = 4 - b.images.length
  if (remain <= 0) return
  await ensurePrivacy()
  let paths: string[] = []
  try {
    const res: any = await uni.chooseImage({ count: remain, sizeType: ['compressed'], sourceType: ['album', 'camera'] })
    paths = res?.tempFilePaths || (res?.tempFiles || []).map((f: any) => f.path).filter(Boolean)
  } catch {
    return
  }
  if (!paths.length) return
  b.uploading = true
  for (const p of paths) {
    if (b.images.length >= 4) break
    try {
      const uploaded = await uploadImage(p)
      b.images.push(uploaded.url)
    } catch (e) {
      notify(e instanceof Error ? e : new Error('图片上传失败'))
    }
  }
  b.uploading = false
}
function removeBookImage(i: number, idx: number) {
  books.value[i]?.images.splice(idx, 1)
}
function previewBookImages(b: BookItem, idx: number) {
  uni.previewImage({ urls: b.images.map(u => assetUrl(u)), current: assetUrl(b.images[idx]) })
}

async function chooseImages(i: number) {
  const c = clothes.value[i]
  if (!c || c.uploading) return
  const remain = 3 - c.images.length
  if (remain <= 0) return
  await ensurePrivacy()
  let paths: string[] = []
  try {
    const res: any = await uni.chooseImage({ count: remain, sizeType: ['compressed'], sourceType: ['album', 'camera'] })
    paths = res?.tempFilePaths || (res?.tempFiles || []).map((f: any) => f.path).filter(Boolean)
  } catch {
    return
  }
  if (!paths.length) return
  c.uploading = true
  for (const p of paths) {
    if (c.images.length >= 3) break
    try {
      const uploaded = await uploadImage(p)
      c.images.push(uploaded.url)
    } catch (e) {
      notify(e instanceof Error ? e : new Error('图片上传失败'))
    }
  }
  c.uploading = false
}
function removeImage(i: number, idx: number) {
  clothes.value[i]?.images.splice(idx, 1)
}
function previewImages(c: ClothItem, idx: number) {
  uni.previewImage({ urls: c.images.map(u => assetUrl(u)), current: assetUrl(c.images[idx]) })
}

// ---------- 本地草稿：切后台 / 返回不丢表单 ----------
const DRAFT_KEY = 'mall-recycle-draft-v1'
let draftCleared = false
let draftRestored = false
let draftTimer: ReturnType<typeof setTimeout> | undefined

function cleanCondition(raw: unknown, rubric: ConditionQuestion[]) {
  const parsed = conditionFromJson(raw, rubric)
  const out: Record<string, string> = {}
  for (const q of rubric) {
    const v = parsed[q.key]
    if (v && q.options.some(o => o.key === v)) out[q.key] = v
  }
  return out
}

function cleanImages(raw: unknown, max: number) {
  if (!Array.isArray(raw)) return []
  return raw
    .filter((v): v is string => typeof v === 'string' && /^\/api\/file\/[0-9a-f]{32}$/.test(v))
    .slice(0, max)
}

function draftPayload() {
  return {
    channel: channel.value,
    step: step.value,
    books: books.value.map(b => ({ isbn: b.isbn, condition: { ...b.condition }, images: b.images.slice() })),
    clothes: clothes.value.map(c => ({
      categoryName: c.categoryName, brand: c.brand, size: c.size, color: c.color,
      material: c.material, desc: c.desc, condition: { ...c.condition }, images: c.images.slice()
    }))
  }
}

function restoreDraft() {
  try {
    const raw: any = uni.getStorageSync(DRAFT_KEY)
    if (!raw || typeof raw !== 'object') return
    if (raw.channel === 'HOME' || raw.channel === 'COURIER') channel.value = raw.channel
    if (typeof raw.step === 'number' && raw.step >= 1 && raw.step <= 3) step.value = raw.step
    if (Array.isArray(raw.books)) {
      books.value = raw.books.slice(0, 20).filter((b: any) => b && typeof b === 'object').map((b: any) => ({
        key: nextKey(),
        isbn: String(b.isbn ?? '').replace(/[^0-9Xx]/g, '').slice(0, 13).toUpperCase(),
        condition: cleanCondition(b.condition, bookRubric),
        images: cleanImages(b.images, 4),
        uploading: false,
        quote: undefined
      }))
    }
    if (Array.isArray(raw.clothes)) {
      clothes.value = raw.clothes.slice(0, 10).filter((c: any) => c && typeof c === 'object').map((c: any) => {
        const name = String(c.categoryName ?? '')
        const text = (v: unknown, max: number) => String(v ?? '').slice(0, max)
        return {
          key: nextKey(),
          categoryName: clothingCategories.includes(name) ? name : '',
          brand: text(c.brand, 30),
          size: text(c.size, 12),
          color: text(c.color, 12),
          material: text(c.material, 20),
          desc: text(c.desc, 200),
          condition: cleanCondition(c.condition, clothingRubric),
          images: cleanImages(c.images, 3),
          uploading: false,
          quote: undefined
        }
      })
    }
    draftRestored = books.value.length > 0 || clothes.value.length > 0
  } catch { /* 草稿损坏或存储不可用时忽略 */ }
}

function saveDraftNow() {
  if (draftCleared) return
  try {
    const data = draftPayload()
    if (!data.books.length && !data.clothes.length) uni.removeStorageSync(DRAFT_KEY)
    else uni.setStorageSync(DRAFT_KEY, data)
  } catch { /* 草稿写入失败不阻断填写 */ }
}

function scheduleDraftSave() {
  if (draftCleared) return
  if (draftTimer) clearTimeout(draftTimer)
  draftTimer = setTimeout(() => {
    draftTimer = undefined
    saveDraftNow()
  }, 300)
}

function flushDraft() {
  if (draftCleared) return
  if (draftTimer) { clearTimeout(draftTimer); draftTimer = undefined }
  saveDraftNow()
}

function clearDraft() {
  draftCleared = true
  if (draftTimer) { clearTimeout(draftTimer); draftTimer = undefined }
  try { uni.removeStorageSync(DRAFT_KEY) } catch { /* 存储不可用时忽略 */ }
}

restoreDraft()
onMounted(() => {
  if (draftRestored) uni.showToast({ title: '已恢复上次未提交的回收单草稿', icon: 'none' })
})

// ---------- 实时试算 ----------
const reqItems = computed(() => [
  ...books.value.map(b => ({ itemType: 'BOOK', isbn: b.isbn.trim(), condition: { ...b.condition } })),
  ...clothes.value.map(c => ({ itemType: 'CLOTHING', categoryName: c.categoryName, condition: { ...c.condition } }))
])
let timer: ReturnType<typeof setTimeout> | undefined
let seq = 0

function resetQuotes() {
  books.value.forEach(b => { b.quote = undefined })
  clothes.value.forEach(c => { c.quote = undefined })
  estimateError.value = ''
}

async function runEstimate() {
  const my = seq
  const items = reqItems.value
  if (!items.length) return
  try {
    const res = await publicRequest<EstimateResp>('/api/recycle/estimate', 'POST', { items })
    if (my !== seq) return
    const rows = res.items || []
    books.value.forEach((b, i) => { b.quote = rows[i] })
    clothes.value.forEach((c, i) => { c.quote = rows[books.value.length + i] })
    estimateError.value = ''
  } catch (e) {
    if (my !== seq) return
    estimateError.value = e instanceof Error ? e.message : '估价服务暂时不可用，请稍后重试'
  } finally {
    if (my === seq) estimating.value = false
  }
}

function scheduleEstimate() {
  seq++
  if (timer) clearTimeout(timer)
  if (!reqItems.value.length) {
    estimating.value = false
    resetQuotes()
    return
  }
  estimating.value = true
  timer = setTimeout(runEstimate, 350)
}

watch(
  () => JSON.stringify(draftPayload()),
  () => scheduleDraftSave()
)

watch(
  () => [
    books.value.map(b => `${b.isbn}|${bookRubric.map(q => b.condition[q.key] || '').join('/')}`).join(','),
    clothes.value.map(c => `${c.categoryName}|${clothingRubric.map(q => c.condition[q.key] || '').join('/')}`).join(',')
  ].join('||'),
  () => scheduleEstimate(),
  { immediate: true }
)

onHide(flushDraft)
onUnmounted(() => {
  if (timer) clearTimeout(timer)
  flushDraft()
})

// ---------- 三步向导：逐步校验 ----------
function step1Error(): string | null {
  if (!itemCount.value) return '请至少添加一件回收物品'
  for (let i = 0; i < books.value.length; i++) {
    const b = books.value[i]
    if (!isbnOk(b.isbn.trim().toUpperCase())) return `图书 ${i + 1}：请填写 10 或 13 位有效 ISBN`
    if (b.uploading) return `图书 ${i + 1}：照片上传中，请稍候`
    if (b.images.length < 2) return `图书 ${i + 1}：请上传至少 2 张实拍照片（封面/书脊 + 版权页或瑕疵处）`
  }
  for (let i = 0; i < clothes.value.length; i++) {
    const c = clothes.value[i]
    if (!c.categoryName) return `服装 ${i + 1}：请选择品类`
    if (c.uploading) return `服装 ${i + 1}：照片上传中，请稍候`
    if (c.images.length < 2) return `服装 ${i + 1}：请上传至少 2 张实拍照片（整体平铺 + 水洗标或瑕疵处）`
  }
  return null
}
function step2Error(): string | null {
  for (let i = 0; i < books.value.length; i++) {
    const s = condState(books.value[i].condition)
    if (!s.complete) return `图书 ${i + 1}：请完成四项品相自查`
    if (!s.valid) return `图书 ${i + 1}：${s.note}`
  }
  for (let i = 0; i < clothes.value.length; i++) {
    const s = clothState(clothes.value[i].condition)
    if (!s.complete) return `服装 ${i + 1}：请完成四项品相自查`
    if (!s.valid) return `服装 ${i + 1}：${s.note}`
  }
  return null
}
function nextStep() {
  const err = step.value === 1 ? step1Error() : step.value === 2 ? step2Error() : null
  if (err) return notify(new Error(err))
  step.value = Math.min(3, step.value + 1)
}
function prevStep() {
  step.value = Math.max(1, step.value - 1)
}

// ---------- 提交 ----------
function isbnOk(s: string) {
  return /^\d{13}$/.test(s) || /^\d{10}$/.test(s) || /^\d{9}[\dX]$/.test(s)
}

async function submit() {
  if (busy.value) return
  subscribe(['recycleQuoted'])
  const items: any[] = []
  for (let i = 0; i < books.value.length; i++) {
    const b = books.value[i]
    const isbn = b.isbn.trim().toUpperCase()
    if (!isbn) return notify(new Error(`图书 ${i + 1}：请填写 ISBN`))
    if (!isbnOk(isbn)) return notify(new Error(`图书 ${i + 1}：ISBN 应为 10 位或 13 位`))
    const state = evaluateCondition(b.condition)
    if (!state.complete) return notify(new Error(`图书 ${i + 1}：请完成封面、书脊、内页、正版性四项品相自查`))
    if (!state.valid) return notify(new Error(`图书 ${i + 1}：${state.note}`))
    if (b.uploading) return notify(new Error(`图书 ${i + 1}：照片上传中，请稍候`))
    if (b.images.length < 2) return notify(new Error(`图书 ${i + 1}：请上传至少 2 张实拍照片（封面/书脊 + 版权页或瑕疵处）`))
    items.push({ itemType: 'BOOK', isbn, condition: { ...b.condition }, images: b.images.slice() })
  }
  for (let i = 0; i < clothes.value.length; i++) {
    const c = clothes.value[i]
    if (!c.categoryName) return notify(new Error(`服装 ${i + 1}：请选择品类`))
    const state = evaluateClothingCondition(c.condition)
    if (!state.complete) return notify(new Error(`服装 ${i + 1}：请完成面料、版型、配件水洗标、正品卫生四项品相自查`))
    if (!state.valid) return notify(new Error(`服装 ${i + 1}：${state.note}`))
    if (c.uploading) return notify(new Error(`服装 ${i + 1}：照片上传中，请稍候`))
    if (c.images.length < 2) return notify(new Error(`服装 ${i + 1}：请上传至少 2 张实拍照片（整体平铺 + 水洗标或瑕疵处）`))
    const parts: string[] = []
    if (c.size.trim()) parts.push('尺码：' + c.size.trim())
    if (c.color.trim()) parts.push('颜色：' + c.color.trim())
    if (c.material.trim()) parts.push('材质：' + c.material.trim())
    if (c.desc.trim()) parts.push('补充：' + c.desc.trim())
    items.push({
      itemType: 'CLOTHING', categoryName: c.categoryName, brand: c.brand.trim(),
      desc: parts.join('；'), condition: { ...c.condition }, images: c.images
    })
  }
  if (!items.length) return notify(new Error('请至少添加一件回收物品'))

  if (pendingCount.value > 0 || estimating.value) {
    seq++
    if (timer) clearTimeout(timer)
    await runEstimate()
  }
  if (pendingCount.value > 0) {
    const bad = [...books.value, ...clothes.value].find(x => !x.quote?.valid)
    return notify(new Error(bad?.quote?.error || '请先补充完整物品信息并完成估价'))
  }

  // 从确认弹窗开始即占用 busy：阻止弹窗期间重复点击，以及成功提示/跳转窗口内再次提交。
  busy.value = true
  let leaving = false
  try {
    const total = estimateTotal.value
    const r: any = await uni.showModal({
      title: '确认提交回收单',
      content: `共 ${items.length} 件，预估回收总额 ¥${total}。提交后按所选渠道交接物品，最终以质检报价为准。`,
      confirmText: '确认提交'
    })
    if (!r?.confirm) return

    const res = await request<{ orderId: number }>('/api/recycle/order', 'POST', { channel: channel.value, items })
    clearDraft()
    books.value = []
    clothes.value = []
    step.value = 1
    uni.showToast({ title: '提交成功', icon: 'success' })
    leaving = true
    setTimeout(() => {
      const fail = () => { busy.value = false }
      if (res?.orderId) uni.navigateTo({ url: '/pages/recycle/detail?id=' + res.orderId, fail })
      else fail()
    }, 900)
  } catch (e) {
    notify(e)
  } finally {
    if (!leaving) busy.value = false
  }
}

function goHelp() { uni.navigateTo({ url: '/pages/help' }) }
</script>
<style scoped>
.recycle-create { padding-top: 20rpx; }

/* 估价汇总 */
.hero {
  margin-bottom: 24rpx;
  padding: 30rpx 28rpx 24rpx;
  border-radius: 28rpx;
  background: linear-gradient(135deg, #244A3F 0%, #3B6657 100%);
  color: #FBF7EC;
  box-shadow: 0 12rpx 32rpx rgba(36, 74, 63, 0.22);
}
.hero-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 16rpx; }
.hero-title { font-size: 34rpx; font-weight: 700; letter-spacing: 1rpx; }
.hero-sub { margin-top: 8rpx; font-size: 22rpx; opacity: 0.8; }
.hero-tag {
  flex-shrink: 0;
  padding: 6rpx 16rpx;
  border-radius: 999rpx;
  background: rgba(251, 247, 236, 0.16);
  font-size: 20rpx;
  letter-spacing: 1rpx;
}
.hero-price { margin-top: 28rpx; display: flex; align-items: baseline; gap: 16rpx; }
.hero-label { font-size: 23rpx; opacity: 0.8; }
.hero-amount { display: flex; align-items: baseline; }
.hero-symbol { font-size: 28rpx; font-weight: 600; margin-right: 4rpx; }
.hero-num { font-size: 64rpx; line-height: 1.1; font-weight: 700; letter-spacing: 1rpx; }
.hero-loading { margin-left: 14rpx; font-size: 21rpx; opacity: 0.72; }
.hero-foot {
  display: flex;
  flex-wrap: wrap;
  gap: 8rpx 22rpx;
  margin-top: 16rpx;
  padding-top: 16rpx;
  border-top: 1rpx solid rgba(251, 247, 236, 0.16);
  font-size: 22rpx;
  opacity: 0.88;
}
.hero-foot .warn { color: #F3C9A6; opacity: 1; }
.hero-note { margin-top: 12rpx; font-size: 20rpx; line-height: 1.6; opacity: 0.66; }
.hero-note .err { color: #F6C6A8; opacity: 1; }

/* 通用卡片 */
.section { margin-bottom: 24rpx; padding: 28rpx; background: var(--card); border-radius: var(--radius); box-shadow: var(--shadow); }
.section-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16rpx; margin-bottom: 18rpx; }
.section-title { display: block; font-size: 30rpx; font-weight: 700; color: var(--text); margin-bottom: 18rpx; }
.section-head .section-title { margin-bottom: 0; }
.section-sub { margin-top: 6rpx; font-size: 21rpx; line-height: 1.5; color: var(--text-3); }
.section-count { flex-shrink: 0; font-size: 23rpx; color: var(--text-3); padding-top: 4rpx; }
.blank {
  padding: 28rpx 0;
  text-align: center;
  font-size: 23rpx;
  color: var(--text-3);
  border-radius: 16rpx;
  background: var(--bg);
  margin-bottom: 18rpx;
}

/* 回收渠道 */
.channel-row { display: flex; gap: 18rpx; }
.channel {
  flex: 1;
  padding: 22rpx 20rpx;
  border-radius: 20rpx;
  border: 2rpx solid var(--line);
  background: var(--bg);
}
.channel.active { border-color: var(--brand); background: var(--brand-soft); }
.channel-name { font-size: 28rpx; font-weight: 700; color: var(--text); }
.channel.active .channel-name { color: var(--brand); }
.channel-sub { margin-top: 6rpx; font-size: 21rpx; color: var(--text-2); line-height: 1.45; }
.channel-tip { margin-top: 10rpx; font-size: 20rpx; color: var(--text-3); }

/* 物品卡片 */
.item { margin-bottom: 20rpx; padding: 22rpx; border: 1rpx solid var(--line); border-radius: 20rpx; background: #FCFBF7; }
.item-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 4rpx; }
.item-index { font-size: 24rpx; font-weight: 600; color: var(--text-2); }
.del { font-size: 23rpx; color: var(--accent); padding: 4rpx 8rpx; }
.field {
  display: block;
  width: 100%;
  min-height: 72rpx;
  height: 72rpx;
  line-height: 72rpx;
  margin: 12rpx 0;
  padding: 0 20rpx;
  border-radius: 14rpx;
  background: var(--card);
  border: 1rpx solid var(--line);
  font-size: 26rpx;
  color: var(--text);
}
.area { height: 132rpx; line-height: 1.5; padding: 16rpx 20rpx; }
.ph { color: var(--text-3); font-size: 24rpx; }
.field-row { display: flex; align-items: center; gap: 12rpx; }
.isbn-input { flex: 1; margin: 12rpx 0; }
.scan-btn {
  flex-shrink: 0;
  height: 72rpx;
  line-height: 72rpx;
  padding: 0 22rpx;
  border-radius: 14rpx;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 23rpx;
  font-weight: 600;
}
.field-tip { margin: 2rpx 0 8rpx; font-size: 21rpx; color: var(--text-3); line-height: 1.5; }
.field-tip.warn { color: var(--accent); }

/* 图书识别结果 */
.book-meta {
  position: relative;
  margin: 6rpx 0 10rpx;
  padding: 18rpx 20rpx;
  border-radius: 16rpx;
  background: var(--brand-soft);
}
.book-meta.unknown { background: var(--accent-soft); }
.book-title { font-size: 26rpx; font-weight: 700; color: var(--text); padding-right: 120rpx; }
.book-line { margin-top: 6rpx; font-size: 22rpx; line-height: 1.5; color: var(--text-2); }
.book-badge {
  position: absolute;
  right: 16rpx;
  top: 16rpx;
  padding: 4rpx 12rpx;
  border-radius: 999rpx;
  background: rgba(47, 91, 78, 0.12);
  color: var(--brand);
  font-size: 19rpx;
}

/* 品相 */
.grade-block { margin-top: 14rpx; }
.grade-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10rpx; }
.label { font-size: 23rpx; color: var(--text-2); }
.grade-current { font-size: 22rpx; color: var(--brand); font-weight: 600; }
.grades { display: flex; flex-wrap: wrap; gap: 10rpx; }
.grade {
  font-size: 22rpx;
  padding: 9rpx 20rpx;
  border: 1rpx solid var(--line);
  border-radius: 999rpx;
  color: var(--text-2);
  background: var(--card);
}
.grade.active { border-color: var(--brand); background: var(--brand-soft); color: var(--brand); font-weight: 600; }
.grade.danger { color: var(--accent); }
.grade.danger.active { border-color: var(--accent); background: var(--accent-soft); color: var(--accent); }
.grade-current.pending { color: var(--accent); }
.grade-desc {
  margin-top: 12rpx;
  padding: 12rpx 16rpx;
  border-radius: 12rpx;
  background: rgba(236, 232, 220, 0.45);
  font-size: 21rpx;
  line-height: 1.55;
  color: var(--text-2);
}
.grade-desc.invalid { background: var(--accent-soft); color: #8A4E27; }

/* 图书品相自查 */
.cond-q { margin-bottom: 16rpx; }
.cond-q-label { margin: 0 0 8rpx; font-size: 23rpx; font-weight: 600; color: var(--text); }
.cond-q-hint { margin-left: 10rpx; font-weight: 400; font-size: 20rpx; color: var(--text-3); }
.cond-q .grades { gap: 8rpx; }
.cond-q .grade { padding: 8rpx 16rpx; font-size: 21rpx; }

/* 服装属性 */
.sub-label { display: block; margin: 14rpx 0 10rpx; font-size: 23rpx; color: var(--text-2); }
.sub-label.no-req { margin: 0; }
.req {
  margin-left: 8rpx;
  padding: 2rpx 8rpx;
  border-radius: 6rpx;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 18rpx;
}
.chips { display: flex; flex-wrap: wrap; gap: 10rpx; }
.chip {
  padding: 10rpx 22rpx;
  border-radius: 14rpx;
  border: 1rpx solid var(--line);
  background: var(--card);
  font-size: 24rpx;
  color: var(--text-2);
}
.chip.active { border-color: var(--brand); background: var(--brand-soft); color: var(--brand); font-weight: 600; }
.two-col { display: flex; gap: 12rpx; }
.two-col .field { flex: 1; min-width: 0; }

/* 图片 */
.photo-head { display: flex; align-items: baseline; justify-content: space-between; margin-top: 8rpx; }
.photo-tip { font-size: 20rpx; color: var(--text-3); }
.photos { display: flex; flex-wrap: wrap; gap: 14rpx; margin-top: 12rpx; }
.photo {
  position: relative;
  width: 150rpx;
  height: 150rpx;
  border-radius: 16rpx;
  overflow: hidden;
  background: var(--card);
}
.photo-img { width: 100%; height: 100%; display: block; }
.photo-del {
  position: absolute;
  right: 0;
  top: 0;
  width: 40rpx;
  height: 40rpx;
  line-height: 36rpx;
  text-align: center;
  background: rgba(28, 26, 22, 0.62);
  color: #FFFFFF;
  font-size: 30rpx;
  border-bottom-left-radius: 16rpx;
}
.add-photo {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  border: 2rpx dashed #CFC8B6;
  background: var(--bg);
  color: var(--brand);
}
.plus { font-size: 36rpx; line-height: 1; }
.photo-add-text { margin-top: 8rpx; font-size: 20rpx; }

/* 估价结果 */
.quote-box {
  margin-top: 18rpx;
  padding-top: 16rpx;
  border-top: 1rpx solid var(--line);
}
.quote-main { display: flex; align-items: baseline; justify-content: space-between; }
.quote-label { font-size: 23rpx; color: var(--text-2); }
.quote-price { font-size: 36rpx; font-weight: 700; color: var(--accent); }
.quote-toggle {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6rpx;
  margin-top: 8rpx;
  font-size: 21rpx;
  color: var(--brand);
}
.arrow { font-size: 18rpx; }
.breakdown {
  margin-top: 12rpx;
  padding: 16rpx 18rpx;
  border-radius: 14rpx;
  background: var(--bg);
}
.bd-row {
  display: flex;
  justify-content: space-between;
  padding: 5rpx 0;
  font-size: 22rpx;
  color: var(--text-2);
}
.bd-note {
  margin-top: 8rpx;
  font-size: 20rpx;
  line-height: 1.55;
  color: var(--text-3);
}
.bd-total {
  display: flex;
  justify-content: space-between;
  margin-top: 12rpx;
  padding-top: 12rpx;
  border-top: 1rpx dashed var(--line);
  font-size: 24rpx;
  font-weight: 600;
  color: var(--text);
}

.add {
  text-align: center;
  padding: 20rpx 0;
  border-radius: 16rpx;
  border: 2rpx dashed #CFC8B6;
  color: var(--brand);
  font-size: 26rpx;
  font-weight: 600;
}

/* 估价说明 */
.notes .section-title { margin-bottom: 16rpx; }
.note-item { display: flex; gap: 14rpx; margin-bottom: 14rpx; }
.dot {
  flex-shrink: 0;
  width: 32rpx;
  height: 32rpx;
  line-height: 32rpx;
  text-align: center;
  border-radius: 50%;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 20rpx;
  font-weight: 600;
  margin-top: 4rpx;
}
.note-text { flex: 1; font-size: 22rpx; line-height: 1.65; color: var(--text-2); }
.note-link { margin-top: 6rpx; text-align: right; font-size: 23rpx; color: var(--brand); font-weight: 600; }

/* 底部栏 */
.bar-sum { flex-shrink: 0; display: flex; flex-direction: column; padding-left: 4rpx; }
.bar-label { font-size: 20rpx; color: var(--text-3); }
.bar-amount { font-size: 34rpx; font-weight: 700; color: var(--accent); line-height: 1.2; }
.submit {
  flex: 1;
  height: 82rpx;
  line-height: 82rpx;
  margin: 0;
  background: var(--brand-deep);
  color: #FFFFFF;
  font-size: 29rpx;
  font-weight: 600;
  border-radius: 999rpx;
}
.submit[disabled] { opacity: 0.6; color: #FFFFFF; }

/* 三步向导 */
.steps {
  display: flex;
  align-items: flex-start;
  margin-bottom: 24rpx;
  padding: 24rpx 30rpx;
  background: var(--card);
  border-radius: var(--radius);
  box-shadow: var(--shadow);
}
.step { display: flex; flex-direction: column; align-items: center; gap: 8rpx; }
.step-dot {
  width: 52rpx;
  height: 52rpx;
  line-height: 48rpx;
  text-align: center;
  border-radius: 999rpx;
  font-size: 24rpx;
  font-weight: 700;
  background: var(--bg);
  color: var(--text-3);
  border: 2rpx solid var(--line);
}
.step.on .step-dot { background: var(--brand); border-color: var(--brand); color: #FFFFFF; }
.step.done .step-dot { background: var(--brand-soft); border-color: var(--brand-soft); color: var(--brand); }
.step-name { font-size: 21rpx; color: var(--text-3); }
.step.on .step-name { color: var(--brand); font-weight: 600; }
.step-line { flex: 1; height: 2rpx; margin: 25rpx 14rpx 0; background: var(--line); }
.step-line.on { background: var(--brand); }

.field-tip.ok { color: var(--brand); }
.bar-step { font-size: 26rpx; font-weight: 700; color: var(--brand); line-height: 1.2; }
.btn-ghost {
  flex-shrink: 0;
  height: 82rpx;
  line-height: 78rpx;
  padding: 0 32rpx;
  margin-right: 16rpx;
  border: 2rpx solid var(--line);
  border-radius: 999rpx;
  font-size: 26rpx;
  color: var(--text-2);
  background: var(--card);
}
.btn-ghost.disabled { opacity: 0.6; }
</style>
