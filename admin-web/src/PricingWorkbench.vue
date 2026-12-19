<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import PricingExplain from './PricingExplain.vue'

const props = defineProps<{ token: string }>()

// ---------- 基础：请求 / 忙碌态 / 提示 / 确认框 ----------
const busy = ref(false)
const busyKey = ref('')
const loading = (key: string) => busyKey.value === key

const toast = ref<{ kind: 'ok' | 'err'; text: string } | null>(null)
let toastTimer: number | undefined
function showToast(kind: 'ok' | 'err', text: string) {
  if (toastTimer) window.clearTimeout(toastTimer)
  toast.value = { kind, text }
  toastTimer = window.setTimeout(() => { toast.value = null }, kind === 'ok' ? 7000 : 12000)
}
function dismissToast() {
  if (toastTimer) window.clearTimeout(toastTimer)
  toast.value = null
}
onUnmounted(() => { if (toastTimer) window.clearTimeout(toastTimer) })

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
async function run(key: string, fn: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  busyKey.value = key
  try { await fn() }
  catch (e) { showToast('err', e instanceof Error ? e.message : '服务暂时不可用') }
  finally { busy.value = false; busyKey.value = '' }
}

type DialogState = { title: string; body: string; detail?: string; okText: string; danger?: boolean; action: () => void }
const dialog = ref<DialogState | null>(null)
function ask(next: DialogState) { dialog.value = next }
function confirmDialog() {
  const d = dialog.value
  dialog.value = null
  d?.action()
}

const pretty = (v: unknown) => JSON.stringify(v, null, 2)
const pct = (v: unknown) => {
  if (v === null || v === undefined || v === '') return '-'
  const n = Number(v)
  return Number.isFinite(n) ? (n * 100).toFixed(2) + '%' : String(v)
}

const gradeName: Record<string, string> = { NEW: '全新', LIKE_NEW: '几乎全新', GOOD: '良好', ACCEPTABLE: '可接受' }
const gradeLabel = (g: string) => gradeName[g] || g

const statusText: Record<string, string> = {
  PENDING: '待确认', APPLIED: '已生效', MANUAL_REVIEW: '需人工处理', IGNORED: '已忽略', CONFLICT: '已失效'
}
const statusHint: Record<string, string> = {
  PENDING: '系统已算出建议价，但还没有改价；确认执行后才会更新商品售价。',
  APPLIED: '已按建议价更新商品售价。',
  MANUAL_REVIEW: '这单风险较高或超出保护范围，需要你决定是否调价。',
  IGNORED: '已选择维持原价，不做调整。',
  CONFLICT: '商品价格已被其他操作修改，这单建议自动作废。'
}
const typeText: Record<string, string> = { BOOK: '图书', CLOTHING: '服装' }
const triggerText = (t: Record<string, any>) => t.triggerType === 'REPRICE' ? '入库定价' : '每日调价'
const triggerLogText: Record<string, string> = { DAILY: '每日调价', REPRICE: '入库定价', MANUAL: '人工改价' }

const reasonLabels: Record<string, string> = {
  NORMAL: '正常调价',
  NO_CHANGE: '建议价与现价相同',
  SLOW_MOVING: '库龄较长，建议降价',
  HOT_SALE: '近期热销，建议提价',
  MISSING_COST: '缺少成本数据，需人工确认',
  NON_POSITIVE_PRICE: '当前售价异常，需人工确认',
  DEVIATION_LIMIT: '调价幅度过大，需人工确认',
  L2_FLOOR_CONFLICT: '参考价低于保本线，需人工确认',
  LOW_MARGIN: '毛利不足，需人工确认',
  LOW_MARGIN_FINAL: '调价后毛利不足，需人工确认',
  AI_ANOMALY: 'AI 检查发现异常',
  AI_INVALID: 'AI 检查结果无效'
}
const reasonLabel = (code: unknown) => reasonLabels[String(code)] || String(code ?? '-')

function changeRate(orig: unknown, suggested: unknown): number | null {
  const o = Number(orig), s = Number(suggested)
  if (!Number.isFinite(o) || !Number.isFinite(s) || o <= 0) return null
  return (s - o) / o
}
function changeText(orig: unknown, suggested: unknown) {
  const r = changeRate(orig, suggested)
  if (r === null) return '-'
  if (Math.abs(r) < 0.00005) return '不变'
  return (r > 0 ? '↑ 涨 ' : '↓ 降 ') + Math.abs(r * 100).toFixed(1) + '%'
}
function changeClass(orig: unknown, suggested: unknown) {
  const r = changeRate(orig, suggested)
  if (r === null || Math.abs(r) < 0.00005) return 'flat'
  return r > 0 ? 'up' : 'down'
}

const dialogOpen = computed(() => dialog.value !== null)

// ---------- 策略参数 / 自动开关 / 回测 ----------
const policy = ref<Record<string, any>>({})
const policyForm = ref<Record<string, any>>({})
const GRADE_KEYS = ['NEW', 'LIKE_NEW', 'GOOD', 'ACCEPTABLE'] as const
const lastBacktest = computed<Record<string, any>>(() => policy.value.lastBacktest ?? {})

const POLICY_FIELDS = [
  'fulfillCost', 'targetMargin', 'minMargin', 'deviationLimit', 'dailyLimit', 'hotLimit', 'slowAfterDays',
  'slowStepDays', 'slowStepRate', 'ageFloor', 'hotSales30d', 'hotUplift', 'hotMaxUplift', 'l2MinSamples', 'l2Weight',
  'marketFactor', 'recycleOverstockStock', 'recycleHotSales'
] as const
const POLICY_LABELS: Record<string, string> = {
  fulfillCost: '单件履约成本', targetMargin: '目标毛利率', minMargin: '最低毛利率',
  deviationLimit: '单次调价幅度上限', dailyLimit: '每日累计涨跌幅上限', hotLimit: '热销单日上调上限',
  slowAfterDays: '库龄起算天数', slowStepDays: '库龄折价步长天数', slowStepRate: '库龄每档折价率', ageFloor: '库龄最低系数',
  hotSales30d: '热销近 30 天销量', hotUplift: '热销首档上浮', hotMaxUplift: '热销最高上浮',
  l2MinSamples: '历史成交最少样本数', l2Weight: '历史成交参考权重',
  marketFactor: '行情调节系数', recycleOverstockStock: '回收积压阈值', recycleHotSales: '回收热销阈值'
}

async function loadPolicy() {
  const p = await api<Record<string, any>>('admin/pricing/policy')
  policy.value = p
  const f: Record<string, any> = {}
  for (const k of POLICY_FIELDS) f[k] = p[k] === null || p[k] === undefined ? '' : String(p[k])
  for (const g of GRADE_KEYS) f['g_' + g] = String(p.gradeFactors?.[g] ?? '')
  policyForm.value = f
}
function buildPolicyPayload(): Record<string, unknown> {
  const f = policyForm.value
  const num = (k: string) => {
    const v = Number(f[k])
    if (f[k] === '' || f[k] === undefined || !Number.isFinite(v)) throw new Error(`「${POLICY_LABELS[k] || k}」需要填写数字`)
    return v
  }
  const int = (k: string) => {
    const v = num(k)
    if (!Number.isInteger(v)) throw new Error(`「${POLICY_LABELS[k] || k}」需要填写整数`)
    return v
  }
  const gradeFactors: Record<string, number> = {}
  for (const g of GRADE_KEYS) {
    const raw = f['g_' + g]
    const v = Number(raw)
    if (raw === '' || raw === undefined || !Number.isFinite(v)) throw new Error(`「品相系数·${gradeLabel(g)}」需要填写数字`)
    gradeFactors[g] = v
  }
  return {
    fulfillCost: num('fulfillCost'), targetMargin: num('targetMargin'), minMargin: num('minMargin'),
    deviationLimit: num('deviationLimit'), dailyLimit: num('dailyLimit'), hotLimit: num('hotLimit'),
    slowAfterDays: int('slowAfterDays'), slowStepDays: int('slowStepDays'), slowStepRate: num('slowStepRate'),
    ageFloor: num('ageFloor'), hotSales30d: int('hotSales30d'), hotUplift: num('hotUplift'), hotMaxUplift: num('hotMaxUplift'),
    l2MinSamples: int('l2MinSamples'), l2Weight: num('l2Weight'), marketFactor: num('marketFactor'),
    gradeFactors, recycleOverstockStock: int('recycleOverstockStock'), recycleHotSales: int('recycleHotSales')
  }
}
function savePolicy() {
  let payload: Record<string, unknown>
  try { payload = buildPolicyPayload() }
  catch (e) { showToast('err', e instanceof Error ? e.message : '参数填写有误'); return }
  ask({
    title: '保存定价策略参数？',
    body: '新参数只影响之后新生成的调价建议，不会修改已有建议单和历史成交价。',
    okText: '保存参数',
    action: () => run('save-policy', async () => {
      await api('admin/pricing/policy', 'PUT', payload)
      await loadPolicy()
      showToast('ok', '策略参数已保存，新参数将对之后的调价建议生效')
    })
  })
}
function runBacktest() {
  run('backtest', async () => {
    const r = await api<Record<string, any>>('admin/pricing/backtest', 'POST')
    showToast('ok', r.passed
      ? `准确度验收通过：覆盖率 ${pct(r.coverage)}，平均误差 ${pct(r.modelMape)}（纯规则 ${pct(r.ruleMape)}）。现在可以开启自动调价。`
      : `准确度验收未通过：覆盖率 ${pct(r.coverage)}，平均误差 ${pct(r.modelMape)}，暂时不能开启自动调价。`)
    await loadPolicy()
  })
}
function requestToggleAuto(enabled: boolean) {
  if (enabled && !policy.value.backtestPassed) {
    showToast('err', '请先运行「准确度验收」并通过，再开启自动调价')
    return
  }
  ask(enabled ? {
    title: '开启自动调价？',
    body: '开启后，每天生成的正常调价建议会自动生效并更新商品售价；风险较高或超出波动保护的调价仍会转人工处理。',
    okText: '开启自动调价',
    action: () => toggleAuto(true)
  } : {
    title: '关闭自动调价？',
    body: '关闭后，系统只生成调价建议清单，不会自动修改售价；已有建议需要人工确认后才会生效。',
    okText: '关闭自动调价',
    danger: true,
    action: () => toggleAuto(false)
  })
}
function toggleAuto(enabled: boolean) {
  run(enabled ? 'auto-on' : 'auto-off', async () => {
    await api('admin/pricing/auto', 'POST', { enabled })
    await loadPolicy()
    showToast('ok', enabled ? '自动调价已开启，之后正常的调价建议会自动生效' : '自动调价已关闭，之后只生成建议、不自动改价')
  })
}

// ---------- 自动任务：快照 / 生成建议 ----------
const snapshotDate = ref('')
const runDate = ref('')
const mockIds = ref('')
function runSnapshot() {
  run('snapshot', async () => {
    const r = await api<Record<string, any>>('admin/pricing/snapshot', 'POST', { businessDate: snapshotDate.value.trim() || undefined })
    showToast('ok', `数据汇总完成（${r.businessDate}）：共处理 ${r.objects} 件商品，不会改动价格`)
  })
}
function parseIds(text: string): number[] {
  return text.split(/[,，\s]+/).map(s => Number(s.trim())).filter(n => Number.isInteger(n) && n > 0)
}
function runDaily() {
  run('daily', async () => {
    const payload: Record<string, unknown> = {}
    if (runDate.value.trim()) payload.businessDate = runDate.value.trim()
    const ids = parseIds(mockIds.value)
    if (ids.length) payload.mockAnomalyProductIds = ids
    const r = await api<Record<string, any>>('admin/pricing/run', 'POST', payload)
    showToast('ok', `调价建议已生成（${r.businessDate}）：新建 ${r.created} 条，更新 ${r.refreshed} 条，无变化 ${r.noChange} 条；待确认 ${r.pending} 条，${r.autoEnabled ? '自动生效' : '已生效'} ${r.applied} 条，需人工处理 ${r.manualReview} 条`)
    await refreshOrders(1)
  })
}

// ---------- 价格试算 ----------
const pvProductId = ref('')
const pvSkuId = ref('')
const pvMock = ref(false)
const preview = ref<Record<string, any>>()
const previewExplain = computed<Record<string, any> | undefined>(() => {
  const p = preview.value
  if (!p) return undefined
  return {
    l1: p.l1, l2: p.l2, l3: p.l3, deterministic: p.deterministic, smoothing: p.smoothing,
    flags: p.flags, manualReasons: p.manualReasons, manual: p.manual, reasonCode: p.reasonCode,
    input: { grade: p.grade, currentPrice: p.currentPrice }
  }
})
function runPreview() {
  run('preview', async () => {
    const productId = Number(pvProductId.value)
    if (!Number.isInteger(productId) || productId <= 0) throw new Error('请输入商品编号（图书需要同时填写规格编号）')
    const payload: Record<string, unknown> = { productId, mockAnomaly: pvMock.value }
    if (pvSkuId.value.trim()) payload.skuId = Number(pvSkuId.value)
    preview.value = await api<Record<string, any>>('admin/pricing/preview', 'POST', payload)
  })
}

// ---------- 调价建议 ----------
const orders = ref<Record<string, any>[]>([])
const orderTotal = ref(0)
const orderPage = ref(1)
const orderPageSize = 12
const qStatus = ref('')
const qDate = ref('')
const qProductId = ref('')
const selected = ref<Record<string, any>>()
const resolvePrice = ref('')
const resolveNote = ref('')

async function refreshOrders(page = orderPage.value) {
  const params = new URLSearchParams({ page: String(page), size: String(orderPageSize) })
  if (qStatus.value) params.set('status', qStatus.value)
  if (qDate.value.trim()) params.set('businessDate', qDate.value.trim())
  if (qProductId.value.trim()) params.set('productId', qProductId.value.trim())
  const r = await api<Record<string, any>>('admin/pricing/orders?' + params.toString())
  orders.value = r.items ?? []
  orderTotal.value = r.total ?? 0
  orderPage.value = r.page ?? page
}
function searchOrders() {
  run('orders-search', async () => {
    selected.value = undefined
    await refreshOrders(1)
  })
}
function resetFilters() {
  qStatus.value = ''; qDate.value = ''; qProductId.value = ''
  searchOrders()
}
function refreshAll() {
  run('refresh', async () => {
    await loadPolicy()
    await Promise.all([refreshOrders(orderPage.value), refreshReports()])
    showToast('ok', '数据已刷新')
  })
}
const detailRef = ref<HTMLElement | null>(null)
function scrollToDetail() {
  nextTick(() => detailRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
}
function selectOrder(id: string) {
  run('order-' + id, async () => {
    selected.value = await api<Record<string, any>>('admin/pricing/orders/' + id)
    resolvePrice.value = ''
    resolveNote.value = ''
    scrollToDetail()
  })
}
function askApply(t: Record<string, any>) {
  ask({
    title: `确认按建议价 ¥${t.suggestedPrice} 调价？`,
    body: `${t.title}：¥${t.originalPrice} → ¥${t.suggestedPrice}（${changeText(t.originalPrice, t.suggestedPrice)}）`,
    detail: '确认后立即更新商品售价并写入价格变更记录，操作不可撤销。',
    okText: '确认执行',
    action: () => applyTask(t.id)
  })
}
function applyTask(id: string) {
  run('apply-' + id, async () => {
    const r = await api<Record<string, any>>('admin/pricing/orders/' + id + '/apply', 'POST')
    selected.value = r
    showToast('ok', `调价已生效：${r.title || '商品'} 售价 ¥${r.originalPrice} → ¥${r.appliedPrice}`)
    await refreshOrders()
  })
}
function askResolve(action: 'ADOPT' | 'IGNORE' | 'REPRICE') {
  const t = selected.value
  if (!t) return
  let price = 0
  if (action === 'REPRICE') {
    price = Number(resolvePrice.value)
    if (!Number.isFinite(price) || price <= 0) { showToast('err', '请输入大于 0 的改价金额'); return }
  }
  const targetText = action === 'ADOPT' ? `¥${t.suggestedPrice}` : action === 'IGNORE' ? `¥${t.originalPrice}` : `¥${price}`
  const okText = action === 'ADOPT' ? '采纳建议价' : action === 'IGNORE' ? '维持原价' : '按指定价格生效'
  ask({
    title: `确认「${okText}」？`,
    body: `${t.title}：¥${t.originalPrice} → ${targetText}`,
    detail: action === 'IGNORE' ? '商品价格保持原价不变，这单建议标记为已忽略。' : '确认后立即更新商品售价并写入价格变更记录。',
    okText,
    danger: action === 'IGNORE',
    action: () => resolveSelected(action)
  })
}
function resolveSelected(action: 'ADOPT' | 'IGNORE' | 'REPRICE') {
  run('resolve-' + action, async () => {
    const t = selected.value
    if (!t) throw new Error('请先选择一条调价建议')
    const payload: Record<string, unknown> = { action, note: resolveNote.value.trim() || undefined }
    if (action === 'REPRICE') {
      const p = Number(resolvePrice.value)
      if (!Number.isFinite(p) || p <= 0) throw new Error('改价金额必须大于 0')
      payload.price = p
    }
    const r = await api<Record<string, any>>('admin/pricing/orders/' + t.id + '/resolve', 'POST', payload)
    selected.value = r
    showToast('ok', action === 'IGNORE'
      ? `已忽略建议，售价保持 ¥${r.originalPrice} 不变`
      : `处理成功：售价 ¥${r.originalPrice} → ¥${r.appliedPrice ?? resolvePrice.value}`)
    await refreshOrders()
  })
}

// ---------- 价格历史 ----------
const histProductId = ref('')
const histSkuId = ref('')
const history = ref<Record<string, any>>()
const chart = computed(() => {
  const pts: Record<string, any>[] = history.value?.points ?? []
  if (!pts.length) return { polyline: '', dots: [] as Record<string, any>[], grid: [] as Record<string, any>[] }
  const seq = [{ price: Number(pts[0].oldPrice), time: '起始价' }, ...pts.map(p => ({ price: Number(p.newPrice), time: String(p.time) }))]
  const vals = seq.map(s => s.price)
  let min = Math.min(...vals), max = Math.max(...vals)
  if (min === max) { min = Math.max(0, min - 5); max = max + 5 }
  const pad = (max - min) * 0.2; min -= pad; max += pad
  const W = 640, H = 190, L = 52, R = 18, T = 24, B = 26
  const x = (i: number) => seq.length === 1 ? (L + W - R) / 2 : L + i * (W - L - R) / (seq.length - 1)
  const y = (v: number) => T + (H - T - B) * (1 - (v - min) / (max - min))
  const dots = seq.map((s, i) => ({
    x: Math.round(x(i) * 10) / 10, y: Math.round(y(s.price) * 10) / 10,
    price: s.price.toFixed(2), time: s.time
  }))
  const grid = [max, (max + min) / 2, min].map(v => ({ y: Math.round(y(v) * 10) / 10, label: v.toFixed(2) }))
  return { polyline: dots.map(d => `${d.x},${d.y}`).join(' '), dots, grid }
})
function loadHistory() {
  run('history', async () => {
    if (!histProductId.value.trim()) throw new Error('请输入商品编号')
    const params = new URLSearchParams({ productId: histProductId.value.trim() })
    if (histSkuId.value.trim()) params.set('skuId', histSkuId.value.trim())
    history.value = await api<Record<string, any>>('admin/pricing/history?' + params.toString())
  })
}

// ---------- 策略周报 ----------
const reportStart = ref('')
const reportEnd = ref('')
const reports = ref<Record<string, any>[]>([])
const reportDetail = ref<Record<string, any>>()
async function refreshReports() {
  reports.value = await api<Record<string, any>[]>('admin/pricing/reports?page=1&size=20')
}
function generateReport() {
  run('report-gen', async () => {
    const payload: Record<string, unknown> = {}
    if (reportStart.value.trim()) payload.start = reportStart.value.trim()
    if (reportEnd.value.trim()) payload.end = reportEnd.value.trim()
    const r = await api<Record<string, any>>('admin/pricing/reports', 'POST', payload)
    reportDetail.value = r
    showToast('ok', `周报已生成（${r.periodStart} ~ ${r.periodEnd}）`)
    await refreshReports()
  })
}
function showReport(id: string) {
  run('report-' + id, async () => { reportDetail.value = await api<Record<string, any>>('admin/pricing/reports/' + id) })
}

// ---------- 人工改价 / 服装入库定价 ----------
const mpProductId = ref('')
const mpSkuId = ref('')
const mpPrice = ref('')
const mpReason = ref('')
function manualPrice() {
  const productId = Number(mpProductId.value)
  const price = Number(mpPrice.value)
  if (!Number.isInteger(productId) || productId <= 0) { showToast('err', '请输入商品编号'); return }
  if (!Number.isFinite(price) || price <= 0) { showToast('err', '请输入大于 0 的新价格'); return }
  const payload: Record<string, unknown> = { productId, price, reason: mpReason.value.trim() || undefined }
  if (mpSkuId.value.trim()) payload.skuId = Number(mpSkuId.value)
  ask({
    title: `确认把商品 #${productId} 的价格改为 ¥${price}？`,
    body: `人工改价立即生效并记录价格变更日志；该商品旧的调价建议会因价格变动自动失效。`,
    okText: '确认改价',
    danger: true,
    action: () => run('manual-price', async () => {
      const r = await api<Record<string, any>>('admin/pricing/manual-price', 'POST', payload)
      showToast('ok', `人工改价成功：商品 #${r.productId}${r.skuId ? ' / 规格 ' + r.skuId : ''} ¥${r.oldPrice} → ¥${r.newPrice}`)
    })
  })
}
const repriceProductId = ref('')
function repriceClothing() {
  const id = Number(repriceProductId.value)
  if (!Number.isInteger(id) || id <= 0) { showToast('err', '请输入服装商品编号'); return }
  ask({
    title: `为服装商品 #${id} 生成入库定价建议？`,
    body: '系统会参考同类历史成交价与品相给出一次性建议价并生成调价建议单，每件商品只生成一次。',
    okText: '生成建议',
    action: () => run('reprice', async () => {
      const r = await api<Record<string, any>>('admin/pricing/reprice/' + id, 'POST')
      showToast('ok', r.created
        ? `已生成入库定价建议 ${r.taskNo}：¥${r.originalPrice} → ¥${r.suggestedPrice}（${statusText[r.status] || r.status}）`
        : String(r.note || '未生成新的入库定价建议'))
      await refreshOrders(1)
    })
  })
}

onMounted(() => {
  run('init', async () => {
    await loadPolicy()
    await Promise.all([refreshOrders(1), refreshReports()])
  })
})
</script>

<template>
  <div class="pw">
    <!-- 顶部：当前状态与关键结论 -->
    <section class="card hero" :class="policy.autoEnabled ? 'is-on' : 'is-off'">
      <div class="hero-main">
        <div>
          <span class="eyebrow">智能定价</span>
          <h3>{{ policy.autoEnabled ? '自动调价已开启' : '自动调价未开启' }}</h3>
          <p v-if="policy.autoEnabled">每天生成的正常调价建议会自动更新商品售价；超出波动保护范围或风险较高的商品仍会转人工处理。</p>
          <p v-else>系统只生成调价建议清单，不会自动改价。你可以在下方「调价建议」里逐单确认执行；通过准确度验收后也可以开启自动调价。</p>
        </div>
        <div class="hero-actions">
          <button type="button" class="btn" :disabled="busy" @click="refreshAll">
            <span v-if="loading('refresh')" class="spin" aria-hidden="true"></span>{{ loading('refresh') ? '刷新中…' : '刷新' }}
          </button>
          <button v-if="!policy.autoEnabled" type="button" class="btn primary" :disabled="busy || !policy.backtestPassed" @click="requestToggleAuto(true)">开启自动调价</button>
          <button v-else type="button" class="btn danger" :disabled="busy" @click="requestToggleAuto(false)">关闭自动调价</button>
        </div>
      </div>
      <p v-if="!policy.autoEnabled && !policy.backtestPassed" class="hero-note">开启自动调价前，需要先运行「准确度验收」并确认通过。</p>

      <div class="kpis">
        <div class="kpi">
          <small>准确度验收</small>
          <b :class="policy.backtestPassed ? 'good' : 'bad'">{{ policy.backtestPassed ? '已通过' : '未通过' }}</b>
          <em>用历史成交检验定价是否可靠</em>
        </div>
        <div class="kpi">
          <small>估价平均误差</small>
          <b>{{ pct(lastBacktest.modelMape) }}</b>
          <em>越低越准；纯规则算法 {{ pct(lastBacktest.ruleMape) }}</em>
        </div>
        <div class="kpi">
          <small>样本覆盖率</small>
          <b>{{ pct(lastBacktest.coverage) }}</b>
          <em>参与检验的历史成交占比</em>
        </div>
        <div class="kpi">
          <small>行情调节系数</small>
          <b>{{ policy.marketFactor ?? '-' }}</b>
          <em>1 = 不变；高于 1 整体上调，低于 1 整体下调</em>
        </div>
      </div>

      <div class="hero-actions backtest-row">
        <button type="button" class="btn" :disabled="busy" @click="runBacktest">
          <span v-if="loading('backtest')" class="spin" aria-hidden="true"></span>{{ loading('backtest') ? '验收中…' : (policy.backtestPassed ? '重新运行准确度验收' : '运行准确度验收') }}
        </button>
        <span class="hint">用历史成交数据检验系统定价的误差，通过后才能开启自动调价。</span>
      </div>

      <details class="fold">
        <summary>查看验收明细与名词说明</summary>
        <div class="fold-body">
          <p v-if="lastBacktest.runAt" class="muted">
            最近一次验收：{{ lastBacktest.runAt }}；验证样本 {{ lastBacktest.validationSamples ?? '-' }} 个，覆盖率 {{ pct(lastBacktest.coverage) }}，可用历史成交较少的样本 {{ lastBacktest.coldStartSamples ?? '-' }} 个。
          </p>
          <p v-if="lastBacktest.note" class="muted">系统说明：{{ lastBacktest.note }}</p>
          <ul class="glossary">
            <li><b>准确度验收（回测）</b>：拿已有历史成交数据检验系统建议价与实际成交价的差距，误差越小越可靠。</li>
            <li><b>估价平均误差（MAPE）</b>：建议价与实际成交价的平均偏差百分比。</li>
            <li><b>样本覆盖率</b>：参与检验的样本占全部样本的比例。</li>
            <li><b>纯规则算法</b>：只按成本、库龄、品相等固定规则算价，不参考历史成交。</li>
            <li><b>可用历史成交较少</b>：历史成交样本不足、只能按固定规则定价的商品。</li>
          </ul>
        </div>
      </details>
    </section>

    <!-- 自动任务 -->
    <section class="card">
      <div class="card-head">
        <h3>自动任务</h3>
        <span class="muted">系统每天 02:00 自动汇总数据，02:30 自动生成调价建议</span>
      </div>
      <p class="lead">如果当天数据有变化、想立刻更新，可以按顺序手动执行这两步：</p>
      <div class="steps">
        <div class="step">
          <span class="step-no">1</span>
          <div class="step-body">
            <b>汇总当天数据</b>
            <p>统计销量、库存、库龄、成本等信息，不会改动任何价格。</p>
          </div>
          <button type="button" class="btn" :disabled="busy" @click="runSnapshot">
            <span v-if="loading('snapshot')" class="spin" aria-hidden="true"></span>{{ loading('snapshot') ? '汇总中…' : '立即汇总' }}
          </button>
        </div>
        <div class="step">
          <span class="step-no">2</span>
          <div class="step-body">
            <b>生成调价建议</b>
            <p>按当前策略算出每件商品的建议售价，并生成下方「调价建议」清单。</p>
          </div>
          <button type="button" class="btn primary" :disabled="busy" @click="runDaily">
            <span v-if="loading('daily')" class="spin" aria-hidden="true"></span>{{ loading('daily') ? '生成中…' : '立即生成' }}
          </button>
        </div>
      </div>
      <details class="fold">
        <summary>高级选项：指定日期 / 模拟异常商品</summary>
        <div class="fold-body grid">
          <label>指定汇总日期（留空 = 今天）
            <input v-model="snapshotDate" type="date" />
          </label>
          <label>指定生成日期（留空 = 今天）
            <input v-model="runDate" type="date" />
          </label>
          <label>模拟 AI 异常的商品编号（仅测试演示，逗号分隔）
            <input v-model="mockIds" placeholder="如 48" />
          </label>
        </div>
      </details>
    </section>

    <!-- 调价建议列表 -->
    <section class="card">
      <div class="card-head">
        <div>
          <h3>调价建议</h3>
          <p class="lead">待确认的建议不会改价，点「确认执行」后才会更新商品售价。</p>
        </div>
        <span class="count-pill">共 {{ orderTotal }} 条</span>
      </div>
      <div class="filters">
        <select v-model="qStatus" aria-label="按状态筛选" @change="searchOrders">
          <option value="">全部状态</option>
          <option value="PENDING">待确认</option>
          <option value="MANUAL_REVIEW">需人工处理</option>
          <option value="APPLIED">已生效</option>
          <option value="IGNORED">已忽略</option>
          <option value="CONFLICT">已失效</option>
        </select>
        <input v-model="qDate" type="date" aria-label="按生成日期筛选" />
        <input v-model="qProductId" inputmode="numeric" placeholder="商品编号" aria-label="按商品编号筛选" @keyup.enter="searchOrders" />
        <button type="button" class="btn" :disabled="busy" @click="searchOrders">
          <span v-if="loading('orders-search')" class="spin" aria-hidden="true"></span>{{ loading('orders-search') ? '查询中…' : '查询' }}
        </button>
        <button v-if="qStatus || qDate || qProductId" type="button" class="btn ghost" :disabled="busy" @click="resetFilters">清空条件</button>
      </div>

      <div class="table-wrap">
        <table>
          <thead>
            <tr><th>建议单号</th><th>商品</th><th>原价 → 建议价</th><th>涨跌幅</th><th>状态 / 原因</th><th>操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="t in orders" :key="t.id" :class="{ picked: selected && selected.id === t.id }">
              <td><b class="mono">#{{ t.id }}</b><br /><small>{{ t.taskNo }}</small></td>
              <td>
                <b class="cell-title">{{ t.title }}</b><br />
                <small>#{{ t.productId }}{{ t.skuId ? ' · 规格 ' + t.skuId : '' }} · {{ typeText[t.productType] || t.productType }} · {{ triggerText(t) }}</small>
              </td>
              <td class="nowrap">¥{{ t.originalPrice }} → <b class="sug">¥{{ t.suggestedPrice ?? '-' }}</b></td>
              <td class="nowrap" :class="changeClass(t.originalPrice, t.suggestedPrice)">{{ changeText(t.originalPrice, t.suggestedPrice) }}</td>
              <td>
                <span class="badge" :class="t.status">{{ statusText[t.status] || t.status }}</span><br />
                <small>{{ reasonLabel(t.reasonCode) }}</small>
              </td>
              <td class="nowrap">
                <button type="button" class="btn small" :disabled="busy" @click="selectOrder(t.id)">
                  <span v-if="loading('order-' + t.id)" class="spin" aria-hidden="true"></span>{{ loading('order-' + t.id) ? '加载中…' : '查看明细' }}
                </button>
                <button v-if="t.status === 'PENDING'" type="button" class="btn small primary" :disabled="busy" @click="askApply(t)">
                  <span v-if="loading('apply-' + t.id)" class="spin" aria-hidden="true"></span>{{ loading('apply-' + t.id) ? '执行中…' : '确认执行' }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-if="!orders.length && !busy" class="empty-box">
        <b>还没有调价建议</b>
        <span v-if="qStatus || qDate || qProductId">换个筛选条件再试试。</span>
        <span v-else>先在上方「自动任务」里点「立即生成」。</span>
      </div>

      <div class="pager">
        <span class="muted">共 {{ orderTotal }} 条，第 {{ orderPage }} 页</span>
        <div>
          <button type="button" class="btn small" :disabled="busy || orderPage <= 1" @click="run('orders-page', () => refreshOrders(orderPage - 1))">上一页</button>
          <button type="button" class="btn small" :disabled="busy || orderPage * orderPageSize >= orderTotal" @click="run('orders-page', () => refreshOrders(orderPage + 1))">下一页</button>
        </div>
      </div>
    </section>

    <!-- 选中建议单详情 -->
    <section v-if="selected" ref="detailRef" class="card detail">
      <div class="card-head">
        <div>
          <h3>
            建议单 #{{ selected.id }}
            <span class="badge" :class="selected.status">{{ statusText[selected.status] || selected.status }}</span>
          </h3>
          <p class="lead">{{ statusHint[selected.status] || '' }}</p>
        </div>
        <button type="button" class="btn small ghost" @click="selected = undefined">收起</button>
      </div>

      <div class="kpis">
        <div class="kpi">
          <small>商品</small>
          <b>#{{ selected.productId }} {{ selected.title }}</b>
          <em>{{ typeText[selected.productType] || selected.productType }} · {{ selected.skuId ? '规格 ' + selected.skuId : (selected.itemCode || '单品') }} · {{ triggerText(selected) }}</em>
        </div>
        <div class="kpi"><small>原价</small><b>¥{{ selected.originalPrice }}</b><em>调价前的售价</em></div>
        <div class="kpi"><small>建议价</small><b class="sug">¥{{ selected.suggestedPrice ?? '-' }}</b><em>{{ changeText(selected.originalPrice, selected.suggestedPrice) }}</em></div>
        <div class="kpi"><small>实际执行价</small><b>{{ selected.appliedPrice != null ? '¥' + selected.appliedPrice : '尚未执行' }}</b></div>
        <div class="kpi">
          <small>系统判断</small>
          <b>{{ reasonLabel(selected.reasonCode) }}</b>
          <em>AI 检查：{{ selected.aiAnomaly ? '发现异常' : '未发现异常' }}</em>
        </div>
      </div>

      <p v-if="selected.aiReason" class="callout" :class="{ warn: selected.aiAnomaly }">AI 检查意见：{{ selected.aiReason }}</p>
      <p v-if="selected.resolutionNote" class="callout">处理备注：{{ selected.resolutionNote }}<span v-if="selected.resolvedBy">（操作人 {{ selected.resolvedBy }}）</span></p>

      <div v-if="selected.status === 'PENDING'" class="action-box">
        <div>
          <b>这单还没有生效</b>
          <p>确认后将按建议价 ¥{{ selected.suggestedPrice }} 更新商品售价，并写入价格变更记录。</p>
        </div>
        <button type="button" class="btn primary" :disabled="busy" @click="askApply(selected)">
          <span v-if="loading('apply-' + selected.id)" class="spin" aria-hidden="true"></span>{{ loading('apply-' + selected.id) ? '执行中…' : '确认执行' }}
        </button>
      </div>

      <div v-else-if="selected.status === 'MANUAL_REVIEW' && !selected.resolvedAt" class="action-box col">
        <div>
          <b>需要你决定怎么处理</b>
          <p>系统判断这单风险较高（{{ reasonLabel(selected.reasonCode) }}），不会自动改价。请选择一种处理方式：</p>
        </div>
        <div class="resolve-row">
          <button type="button" class="btn primary" :disabled="busy" @click="askResolve('ADOPT')">
            <span v-if="loading('resolve-ADOPT')" class="spin" aria-hidden="true"></span>采纳建议价 ¥{{ selected.suggestedPrice ?? '-' }}
          </button>
          <button type="button" class="btn" :disabled="busy" @click="askResolve('IGNORE')">
            <span v-if="loading('resolve-IGNORE')" class="spin" aria-hidden="true"></span>维持原价 ¥{{ selected.originalPrice }}
          </button>
        </div>
        <div class="resolve-row wrap">
          <label class="inline-field">指定新价格（元）
            <input v-model="resolvePrice" type="number" min="0" step="0.01" placeholder="如 29.9" />
          </label>
          <button type="button" class="btn" :disabled="busy" @click="askResolve('REPRICE')">
            <span v-if="loading('resolve-REPRICE')" class="spin" aria-hidden="true"></span>按指定价格生效
          </button>
          <label class="inline-field grow">处理备注（可选）
            <input v-model="resolveNote" maxlength="200" placeholder="例如：参考同款市场价" />
          </label>
        </div>
      </div>

      <div v-else-if="selected.status === 'APPLIED'" class="action-box done">
        这单已执行，当前售价 <b>¥{{ selected.appliedPrice ?? selected.suggestedPrice }}</b>。
      </div>

      <details class="fold">
        <summary>查看这单是怎么算出来的（计算明细）</summary>
        <div class="fold-body">
          <PricingExplain :explain="selected.explain" />
          <details class="fold inner">
            <summary>原始数据（技术人员查看）</summary>
            <div class="fold-body"><pre>{{ pretty(selected.explain) }}</pre></div>
          </details>
        </div>
      </details>
    </section>

    <!-- 工具 -->
    <section class="card">
      <div class="card-head"><h3>更多工具</h3></div>
      <p class="lead">以下工具默认收起，点击标题展开使用。</p>
      <div class="tool-list">
        <!-- 试算 -->
        <details class="fold">
          <summary>试算工具：看一件商品大概该卖多少钱（只计算，不改价）</summary>
          <div class="fold-body">
            <div class="grid">
              <label>商品编号<input v-model="pvProductId" inputmode="numeric" placeholder="图书如 43，服装如 49" /></label>
              <label>规格编号（图书有多个规格时填写，服装不用填）<input v-model="pvSkuId" inputmode="numeric" placeholder="图书如 64" /></label>
              <label class="check"><span>模拟 AI 发现异常（测试用）</span><input v-model="pvMock" type="checkbox" /></label>
            </div>
            <div class="btn-row">
              <button type="button" class="btn primary" :disabled="busy" @click="runPreview">
                <span v-if="loading('preview')" class="spin" aria-hidden="true"></span>{{ loading('preview') ? '试算中…' : '开始试算' }}
              </button>
              <span class="hint">试算不会修改商品价格，也不会生成调价建议。</span>
            </div>
            <template v-if="preview">
              <div class="kpis">
                <div class="kpi"><small>商品</small><b>#{{ preview.productId }} {{ preview.title }}</b><em>{{ typeText[preview.productType] || preview.productType }} · {{ gradeLabel(preview.grade) }}</em></div>
                <div class="kpi"><small>当前售价 → 建议售价</small><b class="sug">¥{{ preview.currentPrice }} → ¥{{ preview.suggestedPrice ?? '-' }}</b></div>
                <div class="kpi"><small>成本 / 库龄</small><b>¥{{ preview.unitCost ?? '未录入' }} · {{ preview.ageDays }} 天</b></div>
                <div class="kpi"><small>库存 / 近 30 天销量</small><b>{{ preview.stockQty }} 件 / {{ preview.sales30d }} 件</b></div>
                <div class="kpi"><small>近 90 天成交样本 / 均价</small><b>{{ preview.historySamples }} 笔 / ¥{{ preview.historyAvg ?? '-' }}</b><em>历史成交越多，参考越充分</em></div>
                <div class="kpi"><small>市场参考价</small><b>¥{{ preview.marketPrice }}</b></div>
                <div class="kpi"><small>定价方式</small><b :class="preview.coldStart ? 'warn-text' : 'good'">{{ preview.coldStart ? '仅按规则（历史成交少）' : '规则 + 历史成交参考' }}</b></div>
              </div>
              <details class="fold inner">
                <summary>查看计算明细</summary>
                <div class="fold-body"><PricingExplain :explain="previewExplain" /></div>
              </details>
              <details class="fold inner">
                <summary>原始数据（技术人员查看）</summary>
                <div class="fold-body"><pre>{{ pretty(preview) }}</pre></div>
              </details>
            </template>
          </div>
        </details>

        <!-- 价格历史 -->
        <details class="fold">
          <summary>价格变动历史：查看某件商品的价格变化曲线</summary>
          <div class="fold-body">
            <div class="grid">
              <label>商品编号<input v-model="histProductId" inputmode="numeric" placeholder="图书如 43，服装如 49" /></label>
              <label>规格编号（图书有多个规格时填写）<input v-model="histSkuId" inputmode="numeric" placeholder="如 64" /></label>
            </div>
            <div class="btn-row">
              <button type="button" class="btn" :disabled="busy" @click="loadHistory">
                <span v-if="loading('history')" class="spin" aria-hidden="true"></span>{{ loading('history') ? '查询中…' : '查询价格历史' }}
              </button>
            </div>
            <template v-if="history">
              <p class="muted">{{ history.title }}（{{ typeText[history.productType] || history.productType }}，{{ history.skuId ? '规格 ' + history.skuId : (history.itemCode || '单品') }}）当前售价 ¥{{ history.currentPrice }}，共调价 {{ history.points.length }} 次</p>
              <div v-if="history.points.length" class="chart-wrap">
                <svg viewBox="0 0 640 190" class="chart" role="img" aria-label="价格历史曲线">
                  <line v-for="g in chart.grid" :key="g.label" x1="46" :x2="628" :y1="g.y" :y2="g.y" stroke="#e1e8df" stroke-dasharray="3 4" />
                  <text v-for="g in chart.grid" :key="'t' + g.label" x="4" :y="g.y + 4" font-size="11" fill="#68786f">{{ g.label }}</text>
                  <polyline :points="chart.polyline" fill="none" stroke="#195744" stroke-width="2.5" />
                  <circle v-for="(d, i) in chart.dots" :key="i" :cx="d.x" :cy="d.y" r="4" fill="#c87151" />
                  <text v-for="(d, i) in chart.dots" :key="'p' + i" :x="d.x" :y="d.y - 9" text-anchor="middle" font-size="11" fill="#193a31">{{ d.price }}</text>
                </svg>
              </div>
              <table v-if="history.points.length">
                <thead><tr><th>时间</th><th>变更前</th><th>变更后</th><th>变动</th><th>触发方式</th><th>关联建议单</th><th>原因</th></tr></thead>
                <tbody>
                  <tr v-for="p in history.points" :key="p.logId">
                    <td>{{ p.time }}</td><td>¥{{ p.oldPrice }}</td><td>¥{{ p.newPrice }}</td><td>{{ p.changeRate ? pct(p.changeRate) : '-' }}</td>
                    <td>{{ triggerLogText[p.triggerType] || p.triggerType }}</td><td>{{ p.adjustTaskId ? '#' + p.adjustTaskId : '-' }}</td><td>{{ p.reason }}</td>
                  </tr>
                </tbody>
              </table>
              <div v-else class="empty-box">
                <b>暂无价格变更记录</b>
                <span>试算不会改价；确认执行调价建议或人工改价后，这里才会有记录。</span>
              </div>
            </template>
          </div>
        </details>

        <!-- 人工改价 / 服装入库定价 -->
        <details class="fold">
          <summary>人工改价 / 服装入库定价</summary>
          <div class="fold-body two-col">
            <div>
              <h4>人工直接改价</h4>
              <p class="muted">直接设置新售价并立即生效，用于特殊情况。该商品旧的调价建议会自动失效。</p>
              <div class="grid">
                <label>商品编号<input v-model="mpProductId" inputmode="numeric" placeholder="如 45" /></label>
                <label>规格编号（图书必填）<input v-model="mpSkuId" inputmode="numeric" placeholder="如 66" /></label>
                <label>新价格（元）<input v-model="mpPrice" type="number" min="0" step="0.01" placeholder="如 99" /></label>
                <label>改价原因（可选）<input v-model="mpReason" placeholder="例如：门店特价" /></label>
              </div>
              <div class="btn-row">
                <button type="button" class="btn" :disabled="busy" @click="manualPrice">
                  <span v-if="loading('manual-price')" class="spin" aria-hidden="true"></span>{{ loading('manual-price') ? '提交中…' : '提交人工改价' }}
                </button>
              </div>
            </div>
            <div>
              <h4>服装入库定价</h4>
              <p class="muted">为刚收到的二手服装生成一次性入库定价建议（参考同类历史成交价与品相），每件商品只生成一次。</p>
              <div class="grid">
                <label>服装商品编号<input v-model="repriceProductId" inputmode="numeric" placeholder="如 49" /></label>
              </div>
              <div class="btn-row">
                <button type="button" class="btn" :disabled="busy" @click="repriceClothing">
                  <span v-if="loading('reprice')" class="spin" aria-hidden="true"></span>{{ loading('reprice') ? '生成中…' : '生成入库定价建议' }}
                </button>
              </div>
            </div>
          </div>
        </details>

        <!-- 策略参数 -->
        <details class="fold">
          <summary>定价策略参数（高级设置，修改只影响之后新生成的调价建议）</summary>
          <div class="fold-body">
            <p class="hint">以下参数控制系统的算价方式。比例统一填小数：0.3 = 30%。如不确定含义，建议不要修改。</p>
            <fieldset class="policy-group">
              <legend>成本与利润</legend>
              <div class="grid">
                <label>单件履约成本（元）<input v-model="policyForm.fulfillCost" inputmode="decimal" /><small>打包、耗材等每卖出一件要付出的成本</small></label>
                <label>目标毛利率<input v-model="policyForm.targetMargin" inputmode="decimal" /><small>占售价的比例，如 0.35 表示 35%</small></label>
                <label>最低毛利率<input v-model="policyForm.minMargin" inputmode="decimal" /><small>低于这个毛利就不允许自动调价</small></label>
              </div>
            </fieldset>
            <fieldset class="policy-group">
              <legend>调价幅度保护</legend>
              <div class="grid">
                <label>单次调价幅度上限<input v-model="policyForm.deviationLimit" inputmode="decimal" /><small>建议价与现价差距超过此值就转人工，如 0.3 表示 30%</small></label>
                <label>每日累计涨跌幅上限<input v-model="policyForm.dailyLimit" inputmode="decimal" /><small>同件商品一天内最多涨跌多少，如 0.15 表示 15%</small></label>
                <label>热销商品单日上调上限<input v-model="policyForm.hotLimit" inputmode="decimal" /><small>热销商品一天最多上调多少，如 0.1 表示 10%</small></label>
              </div>
            </fieldset>
            <fieldset class="policy-group">
              <legend>库龄与热销</legend>
              <div class="grid">
                <label>库龄起算天数<input v-model="policyForm.slowAfterDays" inputmode="numeric" /><small>上架超过多少天后开始考虑降价</small></label>
                <label>库龄折价步长（天）<input v-model="policyForm.slowStepDays" inputmode="numeric" /><small>每过多少天降一档价</small></label>
                <label>库龄每档折价率<input v-model="policyForm.slowStepRate" inputmode="decimal" /><small>每档降价比例，如 0.05 表示降 5%</small></label>
                <label>库龄最低系数<input v-model="policyForm.ageFloor" inputmode="decimal" /><small>最多降到原价的多少，如 0.6 表示最低 6 折</small></label>
                <label>热销判定：近 30 天销量<input v-model="policyForm.hotSales30d" inputmode="numeric" /><small>近 30 天卖出多少件算热销</small></label>
                <label>热销首档上浮<input v-model="policyForm.hotUplift" inputmode="decimal" /><small>热销商品第一档加价比例，如 0.05 表示 5%</small></label>
                <label>热销最高上浮<input v-model="policyForm.hotMaxUplift" inputmode="decimal" /><small>热销商品最多加价比例，如 0.15 表示 15%</small></label>
              </div>
            </fieldset>
            <fieldset class="policy-group">
              <legend>历史成交参考</legend>
              <div class="grid">
                <label>最少参考样本数<input v-model="policyForm.l2MinSamples" inputmode="numeric" /><small>历史成交少于这个数量时只看固定规则</small></label>
                <label>历史成交参考权重<input v-model="policyForm.l2Weight" inputmode="decimal" /><small>历史成交价在建议价中占的比重，如 0.5 表示 50%</small></label>
              </div>
            </fieldset>
            <fieldset class="policy-group">
              <legend>市场与回收联动</legend>
              <div class="grid">
                <label>行情调节系数<input v-model="policyForm.marketFactor" inputmode="decimal" /><small>1 = 不变；大于 1 整体上调，小于 1 整体下调</small></label>
                <label>回收积压提示阈值（件）<input v-model="policyForm.recycleOverstockStock" inputmode="numeric" /><small>某类商品积压超过多少件时提示降价</small></label>
                <label>回收商品热销阈值（件）<input v-model="policyForm.recycleHotSales" inputmode="numeric" /><small>回收商品近 30 天卖出多少件时提示提价</small></label>
              </div>
            </fieldset>
            <fieldset class="policy-group">
              <legend>品相系数（数值越高定价越高）</legend>
              <div class="grid">
                <label v-for="g in GRADE_KEYS" :key="g">{{ gradeLabel(g) }}<input v-model="policyForm['g_' + g]" inputmode="decimal" /><small>{{ g }}</small></label>
              </div>
            </fieldset>
            <div class="btn-row">
              <button type="button" class="btn primary" :disabled="busy" @click="savePolicy">
                <span v-if="loading('save-policy')" class="spin" aria-hidden="true"></span>{{ loading('save-policy') ? '保存中…' : '保存策略参数' }}
              </button>
            </div>
          </div>
        </details>

        <!-- 策略周报 -->
        <details class="fold">
          <summary>每周经营报告</summary>
          <div class="fold-body">
            <p class="muted">系统每周一自动生成上一周的价格与销售报告，也可以手动生成。</p>
            <div class="grid">
              <label>开始日期（留空 = 近 7 天）<input v-model="reportStart" type="date" /></label>
              <label>结束日期（留空 = 今天）<input v-model="reportEnd" type="date" /></label>
            </div>
            <div class="btn-row">
              <button type="button" class="btn" :disabled="busy" @click="generateReport">
                <span v-if="loading('report-gen')" class="spin" aria-hidden="true"></span>{{ loading('report-gen') ? '生成中…' : '生成周报' }}
              </button>
            </div>
            <div class="table-wrap" v-if="reports.length">
              <table>
                <thead><tr><th>编号</th><th>统计周期</th><th>生成时间</th><th>操作</th></tr></thead>
                <tbody>
                  <tr v-for="r in reports" :key="r.id">
                    <td>#{{ r.id }}</td><td>{{ r.periodStart }} ~ {{ r.periodEnd }}</td><td>{{ r.createdAt }}</td>
                    <td><button type="button" class="btn small" :disabled="busy" @click="showReport(r.id)">{{ loading('report-' + r.id) ? '加载中…' : '查看' }}</button></td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div v-if="reportDetail" class="report-detail">
              <h4>周报 #{{ reportDetail.id }}（{{ reportDetail.periodStart }} ~ {{ reportDetail.periodEnd }}）</h4>
              <pre class="markdown">{{ reportDetail.markdown }}</pre>
            </div>
          </div>
        </details>
      </div>
    </section>

    <!-- 提示 Toast -->
    <div v-if="toast" class="toast" :class="toast.kind" role="status" aria-live="polite">
      <span>{{ toast.text }}</span>
      <button type="button" class="toast-close" aria-label="关闭提示" @click="dismissToast">×</button>
    </div>

    <!-- 确认对话框 -->
    <div v-if="dialogOpen && dialog" class="overlay" @click.self="dialog = null">
      <section role="dialog" aria-modal="true" :aria-label="dialog.title">
        <h3>{{ dialog.title }}</h3>
        <p class="dialog-body">{{ dialog.body }}</p>
        <p v-if="dialog.detail" class="dialog-detail">{{ dialog.detail }}</p>
        <div class="dialog-actions">
          <button type="button" class="btn" @click="dialog = null">取消</button>
          <button type="button" class="btn" :class="dialog.danger ? 'danger-solid' : 'primary'" @click="confirmDialog">{{ dialog.okText }}</button>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.pw { display: flex; flex-direction: column; gap: 18px; }

.card { background: #fff; border: 1px solid #e6ebe4; border-radius: 16px; padding: 22px 24px; margin-bottom: 0; box-shadow: 0 1px 2px rgba(25, 58, 49, .05); }
.card h3 { margin: 0 0 6px; font-size: 17px; }
.card h4 { margin: 0 0 8px; font-size: 14px; }
.card-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 6px; }
.card-head .lead, .lead { margin: 2px 0 0; color: #5c6d63; font-size: 13.5px; }
.muted { color: #68786f; font-size: 13px; overflow-wrap: anywhere; }
.hint { color: #68786f; font-size: 12.5px; }
.warn-text { color: #8a6414; }
.good { color: #176d48; }
.bad { color: #a33322; }

/* Hero */
.hero.is-on { border-left: 4px solid #2b7a5d; }
.hero.is-off { border-left: 4px solid #d0a24e; }
.hero-main { display: flex; align-items: flex-start; justify-content: space-between; gap: 18px; flex-wrap: wrap; }
.eyebrow { display: inline-block; font-size: 12px; font-weight: 600; letter-spacing: 1px; color: #195744; background: #e9f1ec; border-radius: 6px; padding: 2px 8px; margin-bottom: 6px; }
.hero h3 { margin: 0 0 6px; font-size: 21px; }
.hero p { margin: 0; color: #3f544a; font-size: 14px; max-width: 720px; }
.hero-note { margin-top: 8px !important; color: #8a6414 !important; font-size: 13px !important; }
.hero-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.backtest-row { margin-top: 14px; }

/* KPI 卡片 */
.kpis { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 10px; margin: 14px 0 4px; }
.kpi { background: #f5f8f4; border: 1px solid #edf1ea; border-radius: 12px; padding: 11px 13px; }
.kpi small { display: block; color: #6a7a70; font-size: 12px; margin-bottom: 2px; }
.kpi b { display: block; font-size: 16px; line-height: 1.45; overflow-wrap: anywhere; }
.kpi em { display: block; margin-top: 2px; color: #7e8c84; font-size: 11.5px; font-style: normal; line-height: 1.5; }
.kpi b.sug { color: #195744; }

/* 按钮 */
.btn { display: inline-flex; align-items: center; justify-content: center; gap: 6px; border: 1px solid #cfd9d0; background: #fff; color: #193a31; border-radius: 10px; padding: 8px 15px; font: 500 14px/1.35 inherit; cursor: pointer; white-space: nowrap; transition: background-color .15s ease, border-color .15s ease, color .15s ease, box-shadow .16s ease, transform .1s ease; }
.btn:hover:not(:disabled) { background: #f2f7f3; border-color: #a9bfb2; }
.btn:active:not(:disabled) { transform: translateY(1px) scale(.98); box-shadow: inset 0 1px 3px rgba(13, 38, 29, .16); }
.btn:focus-visible { outline: 2px solid #7fb6a0; outline-offset: 2px; }
.btn:disabled { opacity: .5; cursor: not-allowed; }
.btn.primary { background: #195744; border-color: #195744; color: #fff; }
.btn.primary:hover:not(:disabled) { background: #134536; border-color: #134536; box-shadow: 0 3px 10px rgba(25, 87, 68, .22); }
.btn.primary:active:not(:disabled) { background: #0f392c; }
.btn.danger { color: #a33322; border-color: #e3c4bc; background: #fff; }
.btn.danger:hover:not(:disabled) { background: #fdf1ee; border-color: #d9a99c; }
.btn.danger-solid { background: #a33322; border-color: #a33322; color: #fff; }
.btn.danger-solid:hover:not(:disabled) { background: #8d2b1d; border-color: #8d2b1d; }
.btn.ghost { border-color: transparent; background: transparent; color: #5c6d63; }
.btn.ghost:hover:not(:disabled) { background: #f1f5f0; border-color: transparent; }
.btn.small { padding: 5px 10px; font-size: 13px; border-radius: 8px; }
.btn-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-top: 12px; }
.spin { width: 12px; height: 12px; border: 2px solid currentColor; border-right-color: transparent; border-radius: 50%; animation: spin .7s linear infinite; flex: none; }
@keyframes spin { to { transform: rotate(360deg); } }

/* 折叠区 */
.fold { border: 1px solid #e4e9e2; border-radius: 12px; background: #fbfcf9; margin-top: 14px; overflow: hidden; }
.fold > summary { cursor: pointer; padding: 11px 16px; font-weight: 600; font-size: 13.5px; list-style: none; display: flex; align-items: center; justify-content: space-between; gap: 10px; user-select: none; color: #2c463c; }
.fold > summary::-webkit-details-marker { display: none; }
.fold > summary::after { content: '展开 ▾'; font-weight: 400; color: #7a897f; font-size: 12px; flex: none; }
.fold[open] > summary::after { content: '收起 ▴'; }
.fold[open] > summary { border-bottom: 1px solid #e8ede6; }
.fold-body { padding: 14px 16px; }
.fold.inner { background: #f5f8f4; margin-top: 12px; }
.glossary { margin: 10px 0 0; padding-left: 18px; color: #4f6258; font-size: 13px; }
.glossary li { margin: 4px 0; }

/* 自动任务步骤 */
.steps { display: flex; flex-direction: column; gap: 10px; margin: 12px 0 4px; }
.step { display: flex; align-items: center; gap: 12px; border: 1px solid #e7ece5; border-radius: 12px; padding: 12px 14px; background: #fbfcf9; }
.step-no { width: 26px; height: 26px; flex: none; border-radius: 50%; background: #e9f1ec; color: #195744; font-weight: 700; font-size: 13px; display: grid; place-items: center; }
.step-body { flex: 1; min-width: 0; }
.step-body b { display: block; font-size: 14px; }
.step-body p { margin: 2px 0 0; color: #68786f; font-size: 12.5px; }

/* 筛选与表格 */
.filters { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin: 10px 0 6px; }
.filters select, .filters input { width: auto; border: 1px solid #d5ddd4; border-radius: 9px; padding: 7px 10px; font: 13.5px/1.4 inherit; background: #fbfcf9; color: inherit; }
.filters select:focus-visible, .filters input:focus-visible { outline: 2px solid #7fb6a0; outline-offset: 1px; border-color: #7fb6a0; }
.count-pill { background: #e9f1ec; color: #195744; border-radius: 999px; padding: 3px 12px; font-size: 12.5px; font-weight: 600; white-space: nowrap; }
.table-wrap { overflow-x: auto; margin-top: 4px; }
table { width: 100%; border-collapse: collapse; text-align: left; min-width: 760px; }
th { font-size: 12.5px; font-weight: 600; color: #6a7a70; padding: 10px 8px; border-bottom: 1px solid #e8ede6; white-space: nowrap; }
td { padding: 11px 8px; border-bottom: 1px solid #eef1ec; font-size: 13.5px; vertical-align: top; overflow-wrap: anywhere; }
tr.picked { background: #f2f7f3; }
.cell-title { font-size: 13.5px; }
.mono { font-variant-numeric: tabular-nums; }
.nowrap { white-space: nowrap; }
.sug { color: #195744; }
.up { color: #a33322; font-weight: 600; }
.down { color: #176d48; font-weight: 600; }
.flat { color: #7a897f; }
small { color: #7a897f; font-size: 12px; }
.badge { display: inline-block; padding: 2px 9px; border-radius: 999px; font-size: 12px; background: #eef1ec; color: #44554c; white-space: nowrap; font-weight: 500; }
.badge.PENDING { background: #fff4d9; color: #8a6414; }
.badge.APPLIED { background: #e5f3e6; color: #176d48; }
.badge.MANUAL_REVIEW { background: #fbe4dd; color: #a33322; }
.badge.IGNORED { background: #eef1ec; color: #68786f; }
.badge.CONFLICT { background: #f3e1ef; color: #7c2a66; }
.empty-box { display: flex; flex-direction: column; align-items: center; gap: 2px; padding: 26px 10px; color: #7a897f; font-size: 13px; }
.empty-box b { color: #3f544a; font-size: 14px; }
.pager { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; margin-top: 12px; }
.pager > div { display: flex; gap: 8px; }

/* 详情操作区 */
.detail { scroll-margin-top: 20px; }
.action-box { display: flex; align-items: center; justify-content: space-between; gap: 14px; margin: 14px 0 2px; padding: 14px 16px; border-radius: 12px; background: #f5f8f4; border: 1px solid #e4ebe2; }
.action-box.col { flex-direction: column; align-items: stretch; }
.action-box b { font-size: 14px; }
.action-box p { margin: 3px 0 0; color: #5c6d63; font-size: 13px; }
.action-box.done { justify-content: flex-start; color: #176d48; background: #eef7f0; border-color: #cfe5d6; }
.resolve-row { display: flex; align-items: flex-end; gap: 10px; flex-wrap: wrap; }
.resolve-row.wrap { padding-top: 2px; }
.inline-field { display: flex; flex-direction: column; gap: 4px; font-size: 12.5px; color: #5c6d63; }
.inline-field input { border: 1px solid #d5ddd4; border-radius: 9px; padding: 7px 10px; font: 13.5px/1.4 inherit; background: #fff; color: inherit; width: 150px; }
.inline-field.grow { flex: 1; min-width: 200px; }
.inline-field.grow input { width: 100%; }
.callout { margin: 10px 0 0; padding: 9px 13px; border-radius: 10px; background: #f1f5f0; font-size: 13px; color: #3f544a; }
.callout.warn { background: #fdf1ee; color: #8f2b1b; }

/* 工具 */
.tool-list { display: flex; flex-direction: column; gap: 10px; margin-top: 4px; }
.grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 10px 18px; }
.grid label { margin: 0; font-size: 13px; display: block; color: #3f544a; }
.grid input, .grid select { display: block; width: 100%; margin-top: 4px; padding: 8px 10px; border: 1px solid #d5ddd4; border-radius: 8px; font: 14px/1.5 inherit; background: #fff; color: inherit; }
.grid input:focus-visible, .grid select:focus-visible { outline: 2px solid #7fb6a0; outline-offset: 1px; border-color: #7fb6a0; }
.grid label.check { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.grid label.check input { width: auto; margin: 0; }
.grid label small { display: block; color: #7e8c84; font-size: 11.5px; line-height: 1.5; margin-top: 2px; }
.two-col { display: grid; grid-template-columns: 1fr 1fr; gap: 22px; }
.two-col > div { min-width: 0; }
.two-col p { margin: 0 0 8px; }
.policy-group { border: 1px solid #e4e9e2; border-radius: 12px; padding: 12px 14px; margin: 12px 0 0; background: #fff; }
.policy-group legend { padding: 0 6px; font-size: 13px; font-weight: 600; color: #195744; }
.chart-wrap { background: #f4f7f2; border-radius: 12px; padding: 10px; margin: 10px 0; }
.chart { width: 100%; height: auto; display: block; }
pre { background: #edf2ec; border-radius: 10px; padding: 12px; overflow: auto; max-height: 360px; font-size: 12px; line-height: 1.5; margin: 8px 0 0; }
pre.markdown { max-height: 520px; white-space: pre-wrap; font-size: 13px; }
.report-detail { margin-top: 14px; }

/* Toast */
.toast { position: fixed; top: 18px; right: 24px; z-index: 80; max-width: min(440px, 90vw); display: flex; align-items: flex-start; gap: 10px; padding: 12px 14px; border-radius: 12px; font-size: 13.5px; line-height: 1.55; box-shadow: 0 12px 34px rgba(16, 42, 33, .2); }
.toast.ok { background: #eaf5ee; color: #145c3c; border: 1px solid #b7dcc4; }
.toast.err { background: #fdeeea; color: #8f2b1b; border: 1px solid #efc3b8; }
.toast-close { border: 0; background: transparent; color: inherit; font-size: 18px; line-height: 1; cursor: pointer; padding: 0 2px; opacity: .65; }
.toast-close:hover { opacity: 1; }

/* 确认弹窗 */
.overlay { position: fixed; inset: 0; background: rgba(13, 38, 29, .45); display: grid; place-items: center; z-index: 90; padding: 20px; }
.overlay section { background: #fff; border-radius: 16px; max-width: 440px; width: 100%; padding: 24px; box-shadow: 0 24px 60px rgba(13, 38, 29, .28); }
.overlay h3 { margin: 0 0 10px; font-size: 17px; }
.dialog-body { margin: 0; font-size: 14px; color: #193a31; }
.dialog-detail { margin: 8px 0 0; font-size: 13px; color: #68786f; }
.dialog-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 20px; }

@media (max-width: 760px) {
  .two-col { grid-template-columns: 1fr; }
  .step { flex-wrap: wrap; }
  .card { padding: 18px 16px; }
  .toast { left: 16px; right: 16px; top: 12px; max-width: none; }
}
</style>
