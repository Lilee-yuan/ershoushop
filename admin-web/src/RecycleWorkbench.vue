<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus'
import 'element-plus/es/components/button/style/css'

const props = defineProps<{ token: string }>()

type RecycleItem = {
  id: number; itemType: string; isbn?: string | null; title?: string | null; author?: string | null
  categoryName?: string | null; brand?: string | null; clothingDesc?: string | null
  images?: string | null; selfGrade?: string | null; actualGrade?: string | null
  estimatePrice?: number | string | null; dealPrice?: number | string | null
  inspectionResult?: string | null; flawDesc?: string | null
  selfCondition?: string | null; selfConditionScore?: number | string | null
  qcCondition?: string | null; qcConditionScore?: number | string | null
  productId?: number | null; pricedAt?: string | null
}
type RecycleOrder = {
  id: number; orderNo: string; memberId?: number | string | null; channel: string; status: string
  createdAt?: string | null; itemCount?: number | string
  estimateTotal?: number | string; dealTotal?: number | string; items?: RecycleItem[]
}
type Draft = {
  actualGrade: string; dealPrice: string; inspectionResult: 'PASS' | 'FAIL'; flawDesc: string
  condition: Record<string, string>
}
type ConditionOption = { key: string; label: string; deduct: number; reject?: boolean }
type ConditionQuestion = { key: string; label: string; options: ConditionOption[] }
/** 与用户端自查、后端 BookConditionRubric 完全一致的图书品相清单。 */
const bookRubric: ConditionQuestion[] = [
  {
    key: 'cover', label: '封面封底',
    options: [
      { key: 'AS_NEW', label: '完好如新', deduct: 0 },
      { key: 'LIGHT_WEAR', label: '轻微磨损 / 小折痕', deduct: 5 },
      { key: 'VISIBLE_WEAR', label: '明显磨损 / 折痕 / 小破损', deduct: 15 },
      { key: 'DAMAGED', label: '撕裂 / 脱落 / 严重污损', deduct: 40, reject: true }
    ]
  },
  {
    key: 'spine', label: '书脊',
    options: [
      { key: 'INTACT', label: '完好，字迹清晰', deduct: 0 },
      { key: 'FADED', label: '轻微褪色 / 压痕', deduct: 5 },
      { key: 'CRACKED', label: '开裂 / 破损', deduct: 15 }
    ]
  },
  {
    key: 'inner', label: '内页与切口',
    options: [
      { key: 'CLEAN', label: '干净完整，无划线缺页', deduct: 0 },
      { key: 'LIGHT_MARKS', label: '轻微泛黄或少量划线笔记', deduct: 8 },
      { key: 'HEAVY_MARKS', label: '明显污渍水渍或大量划线', deduct: 22 },
      { key: 'MISSING', label: '缺页 / 撕页 / 脱胶 / 虫蛀', deduct: 45, reject: true }
    ]
  },
  {
    key: 'authenticity', label: '正版与完整性',
    options: [
      { key: 'GENUINE', label: '正版，正文完整', deduct: 0 },
      { key: 'LIBRARY', label: '正版，有馆藏章或签名', deduct: 5 },
      { key: 'SUSPECT', label: '疑似盗版 / 影印 / 拼凑', deduct: 0, reject: true }
    ]
  }
]
/** 与用户端自查、后端 ClothingConditionRubric 完全一致的服装品相清单。 */
const clothingRubric: ConditionQuestion[] = [
  {
    key: 'fabric', label: '面料与表面',
    options: [
      { key: 'PRISTINE', label: '干净平整，无起球污渍', deduct: 0 },
      { key: 'SLIGHT_PILLING', label: '轻微起球 / 浮毛 / 浅色痕迹', deduct: 8 },
      { key: 'VISIBLE_WEAR', label: '明显起球、褪色或污渍', deduct: 20 },
      { key: 'TORN', label: '破洞、撕裂或大面积污渍', deduct: 45, reject: true }
    ]
  },
  {
    key: 'shape', label: '版型与结构',
    options: [
      { key: 'INTACT', label: '版型完好，拉链纽扣正常', deduct: 0 },
      { key: 'MINOR', label: '轻微变形 / 褶皱 / 线头', deduct: 5 },
      { key: 'VISIBLE', label: '明显变形、开线或五金损坏', deduct: 18 },
      { key: 'SEVERELY_DAMAGED', label: '严重破损、缺件或无法穿着', deduct: 45, reject: true }
    ]
  },
  {
    key: 'label', label: '配件与水洗标',
    options: [
      { key: 'COMPLETE', label: '水洗标清晰，配件齐全', deduct: 0 },
      { key: 'PARTIAL', label: '缺吊牌 / 备用扣等小配件', deduct: 6 },
      { key: 'NO_LABEL', label: '水洗标或主标缺失，无法核对信息', deduct: 12 }
    ]
  },
  {
    key: 'authenticity', label: '正品与卫生',
    options: [
      { key: 'GENUINE', label: '正品，无异味霉变', deduct: 0 },
      { key: 'STORAGE_ODOR', label: '正品，有轻微存放气味', deduct: 5 },
      { key: 'SUSPECT', label: '疑似仿品 / 无法确认为正品', deduct: 0, reject: true },
      { key: 'UNHYGIENIC', label: '明显异味、霉变或虫蛀', deduct: 45, reject: true }
    ]
  }
]
const defaultCondition = (): Record<string, string> => ({
  cover: 'AS_NEW', spine: 'INTACT', inner: 'CLEAN', authenticity: 'GENUINE'
})
const defaultClothingCondition = (): Record<string, string> => ({
  fabric: 'PRISTINE', shape: 'INTACT', label: 'COMPLETE', authenticity: 'GENUINE'
})
function rubricFor(itemType: string): ConditionQuestion[] {
  return itemType === 'BOOK' ? bookRubric : clothingRubric
}
function conditionDefaults(itemType: string): Record<string, string> {
  return itemType === 'BOOK' ? defaultCondition() : defaultClothingCondition()
}

const tabs = [
  { key: 'PENDING_QC', label: '待质检' },
  { key: 'PRICED', label: '待用户确认' },
  { key: 'USER_CONFIRMED', label: '待结算' },
  { key: 'SETTLED', label: '已结算' },
  { key: 'USER_REJECTED', label: '已拒绝' },
  { key: '', label: '全部' }
]
const gradeMap: Record<string, string> = { NEW: '全新', LIKE_NEW: '几乎全新', GOOD: '品相良好', ACCEPTABLE: '可接受' }
const statusTextMap: Record<string, string> = {
  SUBMITTED: '已提交', COLLECTED: '已取件', QUALITY_CHECKING: '质检中', PRICED: '待用户确认',
  USER_CONFIRMED: '待结算', SETTLED: '已结算', USER_REJECTED: '已拒绝'
}

const busy = ref(false)
const savingId = ref<number | null>(null)
const error = ref('')
const notice = ref('')
function clearMsg() { error.value = ''; notice.value = '' }
const activeTab = ref('PENDING_QC')
const orders = ref<RecycleOrder[]>([])
const selected = ref<RecycleOrder>()
const drafts = ref<Record<number, Draft>>({})
const confirmSettle = ref<RecycleOrder>()
const refInfo = ref<{ itemId: number; text: string }>()

async function api<T>(path: string, method = 'GET', body?: object): Promise<T> {
  const res = await fetch('/api/' + path, {
    method, signal: AbortSignal.timeout(30000),
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + props.token },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  if (!res.headers.get('content-type')?.includes('json')) throw new Error('后端未连接')
  const result = await res.json()
  if (!res.ok || result.code !== 0) throw new Error(result.message || '请求失败')
  return result.data as T
}
async function run(fn: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await fn() }
  catch (e) { error.value = e instanceof Error ? e.message : '服务暂时不可用' }
  finally { busy.value = false }
}

const statusText = (s: string) => statusTextMap[s] || s
const channelText = (c: string) => (c === 'HOME' ? '上门取件' : '快递寄卖')
const gradeLabel = (g?: string | null) => (g ? (gradeMap[g] || g) : '-')
const money = (v: unknown) => {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(2) : '0.00'
}
const timeText = (v?: string | null) => (v ? String(v).slice(0, 19).replace('T', ' ') : '-')
function imageList(it: RecycleItem): string[] {
  if (!it.images) return []
  try {
    const parsed = JSON.parse(it.images)
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string' && !!x) : []
  } catch { return [] }
}
function parseCondition(raw: unknown, rubric: ConditionQuestion[] = bookRubric): Record<string, string> {
  let data: any = raw
  if (typeof raw === 'string') {
    if (!raw.trim()) return {}
    try { data = JSON.parse(raw) } catch { return {} }
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) return {}
  const out: Record<string, string> = {}
  for (const q of rubric) {
    if (typeof data[q.key] === 'string') out[q.key] = data[q.key]
  }
  return out
}
function conditionSummary(raw: unknown, itemType: string): string {
  const rubric = rubricFor(itemType)
  const c = parseCondition(raw, rubric)
  const parts: string[] = []
  for (const q of rubric) {
    const opt = q.options.find(o => o.key === c[q.key])
    if (opt) parts.push(`${q.label}：${opt.label}`)
  }
  return parts.join('；') || '—'
}
function conditionCalc(cond: Record<string, string>, itemType: string): { score: number; grade: string; label: string; valid: boolean; note: string } {
  const rubric = rubricFor(itemType)
  let score = 100
  let reject = ''
  for (const q of rubric) {
    const opt = q.options.find(o => o.key === cond?.[q.key])
    if (!opt) return { score: 0, grade: '', label: '待核对', valid: false, note: `请完成全部 ${rubric.length} 项实物核对。` }
    if (opt.reject) { if (!reject) reject = `${q.label}：${opt.label}`; continue }
    score -= opt.deduct
  }
  if (reject) return { score: 0, grade: '', label: '不回收', valid: false, note: `命中不回收项（${reject}），质检结论将为不通过、成交价留空。` }
  if (score < 50) return { score, grade: '', label: '低于回收标准', valid: false, note: `评分 ${score} 分低于回收线，质检结论将为不通过、成交价留空。` }
  const grade = score >= 90 ? 'LIKE_NEW' : score >= 70 ? 'GOOD' : 'ACCEPTABLE'
  return {
    score, grade, label: gradeLabel(grade), valid: true,
    note: `评分 ${score} 分 → ${gradeLabel(grade)}；保存后按该品相自动计算成交价。`
  }
}

async function fetchList() {
  const q = activeTab.value ? '?status=' + encodeURIComponent(activeTab.value) : ''
  orders.value = await api<RecycleOrder[]>('admin/recycle/orders' + q)
}
async function loadDetail(id: number) {
  const d = await api<RecycleOrder>('admin/recycle/' + id)
  selected.value = d
  const map: Record<number, Draft> = {}
  for (const it of d.items || []) {
    const inspected = it.inspectionResult === 'PASS' || it.inspectionResult === 'FAIL'
    const rubric = rubricFor(it.itemType)
    const selfCond = parseCondition(it.selfCondition, rubric)
    const qcCond = parseCondition(it.qcCondition, rubric)
    const condition = { ...conditionDefaults(it.itemType), ...(Object.keys(qcCond).length ? qcCond : selfCond) }
    map[it.id] = {
      actualGrade: it.actualGrade || it.selfGrade || 'GOOD',
      dealPrice: it.dealPrice == null
        ? (inspected && it.inspectionResult === 'FAIL' ? '' : String(it.estimatePrice ?? ''))
        : String(it.dealPrice),
      inspectionResult: it.inspectionResult === 'FAIL' ? 'FAIL' : 'PASS',
      flawDesc: it.flawDesc || '',
      condition
    }
  }
  drafts.value = map
  refInfo.value = undefined
}
function refreshAll() {
  run(async () => {
    await fetchList()
    if (selected.value) await loadDetail(selected.value.id)
  })
}
function changeTab(key: string) {
  if (activeTab.value === key) return
  activeTab.value = key
  selected.value = undefined
  drafts.value = {}
  refInfo.value = undefined
  refreshAll()
}
const detailRef = ref<HTMLElement | null>(null)
function scrollToDetail() {
  nextTick(() => detailRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
}
function open(o: RecycleOrder) {
  run(async () => { await loadDetail(o.id); scrollToDetail() })
}

const editable = computed(() => {
  const st = selected.value?.status
  return st === 'SUBMITTED' || st === 'COLLECTED' || st === 'QUALITY_CHECKING'
})
const items = computed<RecycleItem[]>(() => selected.value?.items || [])
const pendingCount = computed(() => items.value.filter(it => !it.inspectionResult).length)

function draftOf(it: RecycleItem): Draft {
  if (!drafts.value[it.id]) {
    drafts.value[it.id] = {
      actualGrade: 'GOOD', dealPrice: '', inspectionResult: 'PASS', flawDesc: '',
      condition: conditionDefaults(it.itemType)
    }
  }
  return drafts.value[it.id]
}

async function saveItem(it: RecycleItem) {
  const d = draftOf(it)
  const order = selected.value
  if (!order || busy.value) return
  const rubric = rubricFor(it.itemType)
  if (rubric.some(q => !d.condition?.[q.key])) {
    error.value = `请完成全部 ${rubric.length} 项实物核对：${rubric.map(q => q.label).join('、')}`
    notice.value = ''
    return
  }
  busy.value = true; savingId.value = it.id; error.value = ''; notice.value = ''
  try {
    const payload: Record<string, unknown> = {
      inspectionResult: d.inspectionResult,
      flawDesc: d.flawDesc.trim() || null,
      condition: { ...d.condition }
    }
    type InspectResult = {
      actualGrade?: string | null; dealPrice?: number | string | null
      inspectionResult?: string; flawDesc?: string | null
      qcCondition?: string | null; qcConditionScore?: number | null
    }
    const saved = await api<InspectResult>(
      'admin/recycle/' + order.id + '/item/' + it.id + '/inspect', 'POST', payload)
    const result = saved?.inspectionResult === 'FAIL' ? 'FAIL' : 'PASS'
    const calc = conditionCalc(d.condition, it.itemType)
    it.inspectionResult = result
    it.flawDesc = saved?.flawDesc ?? null
    d.inspectionResult = result
    d.flawDesc = saved?.flawDesc ?? ''
    it.actualGrade = saved?.actualGrade ?? (calc.grade || null)
    it.dealPrice = saved?.dealPrice == null ? null : saved.dealPrice
    it.qcCondition = saved?.qcCondition ?? JSON.stringify(d.condition)
    it.qcConditionScore = saved?.qcConditionScore ?? (calc.score || null)
    if (order.status === 'SUBMITTED' || order.status === 'COLLECTED') order.status = 'QUALITY_CHECKING'
    const suffix = it.dealPrice == null ? '' : `，成交价 ¥${money(it.dealPrice)}`
    notice.value = `明细 #${it.id} 质检结果已保存（${result === 'PASS' ? '通过' : '不通过'}${suffix}）`
    try { await fetchList() } catch { /* 列表刷新失败不覆盖已保存结果 */ }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存失败，请稍后重试'
  } finally {
    savingId.value = null
    busy.value = false
  }
}
function completeOrder() {
  const o = selected.value
  if (!o) return
  run(async () => {
    await api('admin/recycle/' + o.id + '/complete', 'POST')
    await loadDetail(o.id)
    await fetchList()
    notice.value = `回收单 ${o.orderNo} 已完成质检并生成报价，等待用户确认`
  })
}
function doSettle() {
  const o = confirmSettle.value
  confirmSettle.value = undefined
  if (!o) return
  run(async () => {
    await api('admin/recycle/' + o.id + '/settle', 'POST')
    await loadDetail(o.id)
    await fetchList()
    notice.value = `回收单 ${o.orderNo} 已结算：成交款已入账会员余额并完成回收入库`
  })
}
function clothingCategoryId(it: RecycleItem): number {
  const name = it.categoryName || ''
  if (name.includes('上衣')) return 5
  if (name.includes('外套')) return 6
  return 2
}
function checkLink(it: RecycleItem) {
  run(async () => {
    if (it.itemType === 'BOOK' && !(it.isbn || '').trim()) throw new Error('该明细缺少 ISBN，无法查询联动行情')
    const q = it.itemType === 'BOOK'
      ? 'isbn=' + encodeURIComponent((it.isbn || '').trim())
      : 'categoryId=' + encodeURIComponent(clothingCategoryId(it))
    const d = await api<Record<string, unknown>>('admin/recycle/link-preview?' + q)
    const factor = Number(d.factor ?? 1)
    refInfo.value = {
      itemId: it.id,
      text: `系数 ${Number.isFinite(factor) ? factor.toFixed(2) : '-'}（${d.applied ? '已联动' : '未联动'}`
        + `${d.snapshotDate ? '，快照 ' + d.snapshotDate : ''}，库存 ${d.stock ?? '-'} / 近30天销量 ${d.sales30 ?? '-'}）`
        + `：${d.reason ?? '-'}`
    }
  })
}
function hideImg(e: Event) {
  const el = e.target as HTMLImageElement | null
  if (el) el.style.display = 'none'
}

onMounted(refreshAll)
</script>

<template>
  <div v-if="error || notice" class="rw-toast" :class="{ err: !!error }" role="status" aria-live="polite">
    <span>{{ error || notice }}</span>
    <button type="button" aria-label="关闭提示" @click="clearMsg">×</button>
  </div>

  <section class="panel card">
    <div class="line">
      <h3>回收审核队列</h3>
      <div class="rw-tabs">
        <ElButton
          v-for="t in tabs" :key="t.key" size="small"
          :type="activeTab === t.key ? 'primary' : ''" :disabled="busy"
          @click="changeTab(t.key)"
        >{{ t.label }}</ElButton>
        <ElButton size="small" :disabled="busy" @click="refreshAll">刷新</ElButton>
      </div>
    </div>
    <div class="table-wrap">
    <table>
      <thead>
        <tr><th>回收单</th><th>渠道</th><th>状态</th><th>会员</th><th>件数</th><th>预估合计</th><th>成交合计</th><th>提交时间</th><th>操作</th></tr>
      </thead>
      <tbody>
        <tr v-for="o in orders" :key="o.id" :class="{ picked: selected && selected.id === o.id }">
          <td>#{{ o.id }} {{ o.orderNo }}</td>
          <td>{{ channelText(o.channel) }}</td>
          <td><span class="badge" :class="'st-' + o.status">{{ statusText(o.status) }}</span></td>
          <td>{{ o.memberId ?? '-' }}</td>
          <td>{{ o.itemCount ?? '-' }}</td>
          <td>¥{{ money(o.estimateTotal) }}</td>
          <td>¥{{ money(o.dealTotal) }}</td>
          <td>{{ timeText(o.createdAt) }}</td>
          <td><ElButton size="small" :disabled="busy" @click="open(o)">{{ o.status === 'USER_CONFIRMED' ? '去结算' : '查看/审核' }}</ElButton></td>
        </tr>
      </tbody>
    </table>
    </div>
    <div v-if="!orders.length && !busy" class="empty">该状态下暂无回收单</div>
  </section>

  <section v-if="selected" ref="detailRef" class="panel card rw-detail">
    <div class="line">
      <h3>回收单 {{ selected.orderNo }}（#{{ selected.id }}） · {{ statusText(selected.status) }}</h3>
      <span class="muted">{{ channelText(selected.channel) }} · 会员 #{{ selected.memberId ?? '-' }} · 提交于 {{ timeText(selected.createdAt) }}</span>
    </div>

    <p v-if="editable" class="rw-hint">逐条核对实物：图书与服装均按与用户自查相同的清单逐项勾选，系统自动定品相与成交价（不手填品相与价格）。填写瑕疵说明后点「保存质检」；全部明细已质检后点「完成质检并生成报价」。</p>
    <p v-else-if="selected.status === 'PRICED'" class="rw-hint">报价已生成，等待用户在小程序确认接受或拒绝；确认前不可修改质检结果与成交价。</p>
    <p v-else-if="selected.status === 'USER_CONFIRMED'" class="rw-hint">用户已接受报价，核对成交合计 ¥{{ money(selected.dealTotal) }} 后点击「结算入账」：款项入会员余额并完成回收入库与成本批次登记。</p>
    <p v-else-if="selected.status === 'SETTLED'" class="rw-hint">已结算完成：成交款已入账余额，商品已入库。</p>
    <p v-else-if="selected.status === 'USER_REJECTED'" class="rw-hint">用户已拒绝报价，回收单终止（质检不通过的明细不参与结算与入库）。</p>

    <div class="rw-items">
      <article v-for="it in items" :key="it.id" class="rw-item" :class="{ 'is-pass': it.inspectionResult === 'PASS', 'is-fail': it.inspectionResult === 'FAIL' }">
        <header class="rw-item-head">
          <div class="rw-item-title">
            <template v-if="it.itemType === 'BOOK'">
              <b>{{ it.title || ('ISBN ' + (it.isbn || '-')) }}</b>
              <div class="muted">{{ it.isbn }}<span v-if="it.author"> · {{ it.author }}</span></div>
            </template>
            <template v-else>
              <b>{{ it.categoryName || '服装' }}<span v-if="it.brand"> · {{ it.brand }}</span></b>
              <div v-if="it.clothingDesc" class="muted">{{ it.clothingDesc }}</div>
            </template>
            <div v-for="img in imageList(it)" :key="img" class="rw-img">
              <img :src="img" alt="回收物品图片" @error="hideImg" />
            </div>
          </div>
          <div class="rw-item-tags">
            <span class="badge">{{ it.itemType === 'BOOK' ? '图书' : '服装' }}</span>
            <span class="badge">明细 #{{ it.id }}</span>
            <span v-if="it.inspectionResult === 'PASS'" class="badge st-PASS">质检通过</span>
            <span v-else-if="it.inspectionResult === 'FAIL'" class="badge st-FAIL">质检不通过</span>
            <span v-else class="badge">未质检</span>
          </div>
        </header>

        <div class="rw-facts">
          <span>自查品相：<b>{{ gradeLabel(it.selfGrade) }}</b><template v-if="it.selfConditionScore != null">（{{ it.selfConditionScore }} 分）</template></span>
          <span>预估回收价：<b>¥{{ money(it.estimatePrice) }}</b></span>
          <span v-if="it.inspectionResult">质检品相：<b>{{ gradeLabel(it.actualGrade) }}</b><template v-if="it.qcConditionScore != null">（{{ it.qcConditionScore }} 分）</template></span>
          <span v-if="it.inspectionResult">已录成交价：<b>{{ it.dealPrice == null ? '—' : '¥' + money(it.dealPrice) }}</b></span>
        </div>

        <div v-if="it.selfCondition || it.qcCondition" class="rw-cond-line">
          <span v-if="it.selfCondition"><b>用户自查：</b>{{ conditionSummary(it.selfCondition, it.itemType) }}</span>
          <span v-if="it.qcCondition"><b>质检记录：</b>{{ conditionSummary(it.qcCondition, it.itemType) }}</span>
        </div>

        <div class="rw-form">
          <label v-for="q in rubricFor(it.itemType)" :key="q.key">
            <span>{{ q.label }}</span>
            <select v-model="draftOf(it).condition[q.key]" :disabled="!editable || busy" class="inline-input">
              <option v-for="opt in q.options" :key="opt.key" :value="opt.key">{{ opt.label }}</option>
            </select>
          </label>
          <label>
            <span>质检结论</span>
            <select v-model="draftOf(it).inspectionResult" :disabled="!editable || busy" class="inline-input">
              <option value="PASS">通过（PASS）</option>
              <option value="FAIL">不通过（FAIL）</option>
            </select>
          </label>
          <label class="rw-form-wide">
            <span>瑕疵说明</span>
            <input
              v-model="draftOf(it).flawDesc" class="inline-input" maxlength="500"
              :disabled="!editable || busy"
              :placeholder="it.itemType === 'BOOK' ? '如封面折痕、扉页有签名（不通过时可不填）' : '如领口起球、袖口磨损（不通过时可不填）'"
            />
          </label>
          <div class="rw-cond-preview rw-form-wide" :class="{ invalid: !conditionCalc(draftOf(it).condition, it.itemType).valid }">
            <b>{{ conditionCalc(draftOf(it).condition, it.itemType).label }}</b>
            <template v-if="conditionCalc(draftOf(it).condition, it.itemType).score"> · {{ conditionCalc(draftOf(it).condition, it.itemType).score }} 分</template>
            — {{ conditionCalc(draftOf(it).condition, it.itemType).note }}
            <template v-if="editable && draftOf(it).inspectionResult === 'FAIL'">；已选不通过，保存后不结算成交价。</template>
          </div>
        </div>

        <footer class="rw-item-foot">
          <span class="muted" v-if="editable">
            {{ conditionCalc(draftOf(it).condition, it.itemType).valid
              ? '质检通过时按清单自动计算成交价（同一规则，不手填），保存后回显。'
              : '当前清单命中不回收/低于回收线，保存后自动判不通过、成交价留空。' }}
          </span>
          <span class="muted" v-else-if="draftOf(it).inspectionResult === 'FAIL' && draftOf(it).dealPrice.trim()">不通过时不会结算成交价，成交价将留空。</span>
          <span class="muted" v-else></span>
          <div class="rw-actions">
            <ElButton
              v-if="editable" size="small" color="#195744"
              :loading="savingId === it.id" :disabled="busy && savingId !== it.id"
              @click="saveItem(it)"
            >{{ savingId === it.id ? '保存中…' : '保存质检' }}</ElButton>
            <ElButton size="small" :disabled="busy" @click="checkLink(it)">联动参考</ElButton>
          </div>
        </footer>
      </article>
    </div>
    <div v-if="!items.length" class="empty">该回收单暂无明细</div>

    <div v-if="refInfo" class="rw-ref">
      <b>行情联动参考（明细 #{{ refInfo.itemId }}）</b>：{{ refInfo.text }}
    </div>

    <div class="line rw-footer">
      <template v-if="editable">
        <span class="muted">
          {{ pendingCount > 0 ? `还有 ${pendingCount} 件明细未完成质检，保存后才能完成质检。` : '全部明细已质检，可生成报价并等待用户确认。' }}
        </span>
        <ElButton color="#195744" :loading="busy" :disabled="busy || pendingCount > 0" @click="completeOrder">完成质检并生成报价</ElButton>
      </template>
      <template v-else-if="selected.status === 'USER_CONFIRMED'">
        <span class="muted">成交合计 ¥{{ money(selected.dealTotal) }}；结算后写余额流水（RECYCLE_SETTLE）并回收入库。</span>
        <ElButton color="#195744" :disabled="busy" @click="confirmSettle = selected">结算入账</ElButton>
      </template>
    </div>
  </section>

  <div v-if="confirmSettle" class="overlay" @click.self="confirmSettle = undefined">
    <section role="dialog" aria-modal="true">
      <h3>确认结算回收单 {{ confirmSettle.orderNo }}？</h3>
      <p>成交合计 ¥{{ money(confirmSettle.dealTotal) }} 将计入会员 #{{ confirmSettle.memberId }} 的余额，并完成回收入库与成本批次登记；结算后不可撤销。</p>
      <div class="line">
        <ElButton @click="confirmSettle = undefined">取消</ElButton>
        <ElButton color="#195744" :disabled="busy" @click="doSettle">确认结算</ElButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.warn { color: #a33322; }
.ok-msg { color: #176d48; background: #e5f3e6; padding: 10px 16px; border-radius: 10px; margin-bottom: 20px; }
.rw-toast {
  position: fixed; top: 18px; right: 22px; z-index: 60; max-width: min(520px, calc(100vw - 44px));
  display: flex; align-items: flex-start; gap: 12px; padding: 12px 14px 12px 16px;
  background: #e5f3e6; color: #14533d; border: 1px solid #bfdcc7; border-radius: 12px;
  box-shadow: 0 10px 28px rgba(18, 52, 38, .16); font-size: 13.5px; line-height: 1.5;
  animation: rwToastIn .18s ease-out;
}
.rw-toast.err { background: #fbe9e4; color: #8f2a18; border-color: #efbfb4; }
.rw-toast button {
  flex: none; border: 0; background: transparent; color: inherit; font-size: 18px; line-height: 1;
  cursor: pointer; padding: 0 2px; opacity: .7;
}
.rw-toast button:hover { opacity: 1; }
@keyframes rwToastIn { from { opacity: 0; transform: translateY(-6px); } to { opacity: 1; transform: none; } }
.panel { border-radius: 16px; padding: 8px 20px; background: #fff; }
.table-wrap { overflow-x: auto; }
.card { padding: 20px 24px; margin-bottom: 20px; border-radius: 16px; }
.card h3 { margin: 8px 0 14px; font-size: 16px; }
.line { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin: 14px 0; }
.rw-tabs { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
table { width: 100%; border-collapse: collapse; text-align: left; min-width: 720px; }
td, th { padding: 10px 8px; border-bottom: 1px solid #eef0ec; overflow-wrap: anywhere; font-size: 13.5px; vertical-align: top; }
tr.picked { background: #eef6ef; }
.empty { color: #806446; margin: 14px 0; }
.muted { color: #68786f; font-size: 13px; overflow-wrap: anywhere; }
.badge { padding: 2px 9px; border-radius: 12px; font-size: 12px; background: #eef1ec; color: #44554c; white-space: nowrap; }
.badge.st-PASS { background: #e5f3e6; color: #176d48; }
.badge.st-FAIL { background: #fbe4dd; color: #a33322; }
.badge.st-PRICED { background: #fff4d9; color: #8a6414; }
.badge.st-USER_CONFIRMED { background: #e6effa; color: #24548a; }
.badge.st-SETTLED { background: #e5f3e6; color: #176d48; }
.badge.st-USER_REJECTED { background: #f3e1ef; color: #7c2a66; }
.inline-input {
  display: block; width: 100%; box-sizing: border-box; padding: 7px 9px;
  border: 1px solid #d5ddd4; border-radius: 8px; font: 13.5px/1.5 inherit;
  background: #fbfcf9; color: inherit; transition: border-color .15s, box-shadow .15s;
}
.inline-input:focus { outline: none; border-color: #2f6f57; box-shadow: 0 0 0 3px rgba(47, 111, 87, .14); }
.inline-input:disabled { background: #f1f3ef; color: #8b958e; }
.rw-items { display: flex; flex-direction: column; gap: 14px; margin: 14px 0; }
.rw-item {
  border: 1px solid #e3e8e0; border-radius: 14px; padding: 14px 16px; background: #fcfdfb;
  border-left: 4px solid #d5ddd4;
}
.rw-item.is-pass { border-left-color: #2f8060; }
.rw-item.is-fail { border-left-color: #c0563f; }
.rw-item-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.rw-item-title { min-width: 0; }
.rw-item-title b { font-size: 14.5px; }
.rw-item-tags { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.rw-facts {
  display: flex; flex-wrap: wrap; gap: 8px 22px; margin: 10px 0 12px;
  padding: 8px 12px; background: #f4f7f2; border-radius: 10px; font-size: 13px; color: #44554c;
}
.rw-facts b { color: #193a31; font-weight: 600; }
.rw-cond-line {
  display: flex; flex-direction: column; gap: 4px; margin: 0 0 10px;
  padding: 8px 12px; border-radius: 10px; background: #fbf8ef;
  font-size: 12.5px; line-height: 1.55; color: #5b523f; overflow-wrap: anywhere;
}
.rw-cond-line b { color: #3f3728; font-weight: 600; }
.rw-cond-preview {
  padding: 8px 10px; border-radius: 8px; background: #eef5ee; color: #1f5a44;
  font-size: 12.5px; line-height: 1.55;
}
.rw-cond-preview.invalid { background: #fbe9e4; color: #8f2a18; }
.rw-form { display: grid; grid-template-columns: repeat(3, minmax(140px, 1fr)); gap: 10px 14px; }
.rw-form label { display: flex; flex-direction: column; gap: 4px; font-size: 12.5px; color: #5b6b62; }
.rw-form-wide { grid-column: 1 / -1; }
.rw-item-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-top: 12px; }
.rw-actions { display: flex; flex-wrap: wrap; gap: 6px; }
@media (max-width: 960px) {
  .panel { padding: 8px 12px; }
  td, th { padding: 8px 5px; font-size: 13px; }
}
@media (max-width: 640px) { .rw-form { grid-template-columns: 1fr; } }
.rw-hint { background: #f4f7f2; border-radius: 10px; padding: 10px 14px; font-size: 13px; color: #44554c; margin: 6px 0 12px; }
.rw-ref { background: #f4f7f2; border-radius: 10px; padding: 10px 14px; margin: 10px 0; font-size: 13px; color: #44554c; overflow-wrap: anywhere; }
.rw-footer { margin-top: 16px; }
.rw-img { margin-top: 6px; display: inline-block; margin-right: 6px; }
.rw-img img { width: 54px; height: 54px; object-fit: cover; border-radius: 8px; border: 1px solid #e3e8e0; display: block; }
</style>
