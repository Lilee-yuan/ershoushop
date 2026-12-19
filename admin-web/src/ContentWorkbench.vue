<script setup lang="ts">
import { nextTick, ref, onMounted, onUnmounted } from 'vue'
import { ElButton, ElInput } from 'element-plus'
import 'element-plus/es/components/button/style/css'
import 'element-plus/es/components/input/style/css'

const props = defineProps<{ token: string }>()

type ContentTask = {
  taskId: string; taskType: string; sourceKey: string; inputVersion: number; status: string
  errorMessage: string | null; createdAt: string; output: Record<string, any> | null
}
type Claim = { type: string; text: string }
type DiffRow = { field: string; original: unknown; ai: unknown; changed: boolean }
type ReviewItem = {
  reviewId: string; reviewType: string; source: string; taskId: string | null; taskType: string | null
  taskStatus: string | null; sourceKey: string | null; contentVersion: number | null
  createdAt: string; pendingMs: number; productId: string | null
  ai: Record<string, any> | null; confidence: Record<string, number> | null
  lowConfidenceFields: string[] | null; unverifiedClaims: Claim[] | null
  templateVersions: Record<string, string> | null; original: Record<string, any> | null; diffs: DiffRow[] | null
  reviewReason?: string | null; reviewMessage?: string | null; reviewData?: any
}
type Stats = {
  pending: number; decided: number; pass: number; modify: number; reject: number; approved: number
  passRate: string; modifyRate: string; rejectRate: string; adoptRate: string
  fieldsCompared: number; fieldsAdopted: number; avgReviewMs: number
}
type PublishStatus = {
  productId: string; productCode: string; productType: string; title: string; description: string | null
  status: string; salePrice: string; publishedAt: string | null; inboundStatus: string
  contentVersion: number; approvedContentVersion: number | null; publishedContentVersion: number | null
  contentApproved: boolean; pendingTitle: string | null
  skus?: { skuId: string; grade: string; stockQty: number; lockedQty: number }[]
  clothing?: { itemCode: string; kind?: string; brand?: string; color?: string; material?: string; size?: string; grade?: string; flawDesc?: string; status: string }
}
type PromptTpl = {
  id: string; name: string; scene: string; version: number; active: boolean; grayRatio: string; template: string; variables: string[]
}

const busy = ref(false)
const error = ref('')
const notice = ref('')

async function api<T>(path: string, method = 'GET', body?: object): Promise<T> {
  const res = await fetch('/api/' + path, {
    method, signal: AbortSignal.timeout(15000),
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
const pretty = (v: unknown) => JSON.stringify(v, null, 2)
const pct = (s: string) => (Number(s) * 100).toFixed(1) + '%'
const secs = (ms: number) => (ms / 1000).toFixed(1) + 's'

// ---------- 批量生成 ----------
const batchIds = ref('')
const batchClaim = ref('')
const batchLowConf = ref('')
const tasks = ref<ContentTask[]>([])

function parseIds(text: string): number[] {
  return text.split(/[,，\s]+/).map(s => Number(s.trim())).filter(n => Number.isInteger(n) && n > 0)
}
async function refreshTasks() {
  tasks.value = await api<ContentTask[]>('admin/ai/content/tasks?page=1&size=20')
}
function submitBatch() {
  run(async () => {
    const ids = parseIds(batchIds.value)
    if (!ids.length) throw new Error('请输入商品 ID（逗号分隔，如 30,31,32）')
    const payload: Record<string, unknown> = { productIds: ids }
    if (batchClaim.value.trim()) payload.mockClaim = batchClaim.value.trim()
    const lows = batchLowConf.value.split(/[,，]/).map(s => s.trim()).filter(Boolean)
    if (lows.length) payload.mockLowConfidenceFields = lows
    const res = await api<{ total: number; queued: number; failed: number; items: { productId: string; status: string; taskId?: string; error?: string }[] }>(
      'admin/ai/content/batch-generate', 'POST', payload)
    notice.value = `批量任务：共 ${res.total}，已排队 ${res.queued}，失败 ${res.failed}`
    await Promise.all([refreshTasks(), refreshReview()])
  })
}

// ---------- 审核工作台 ----------
const workSource = ref<'ALL' | 'CONTENT' | 'PIPELINE'>('ALL')
const workbench = ref<ReviewItem[]>([])
const stats = ref<Stats>()
const selected = ref<ReviewItem>()
const editTitle = ref('')
const editDesc = ref('')
const editAttrs = ref('{}')

async function refreshReview() {
  const q = workSource.value === 'ALL' ? '' : '&source=' + workSource.value
  const [list, st] = await Promise.all([
    api<ReviewItem[]>('admin/ai/review/workbench?page=1&size=30' + q),
    api<Stats>('admin/ai/review/stats')
  ])
  workbench.value = list
  stats.value = st
}
async function refreshAll() {
  await Promise.all([refreshTasks(), refreshReview()])
}
const detailRef = ref<HTMLElement | null>(null)
function selectReview(r: ReviewItem) {
  selected.value = r
  editTitle.value = String(r.ai?.title ?? '')
  editDesc.value = String(r.ai?.desc ?? '')
  editAttrs.value = JSON.stringify(r.ai?.attrs ?? {}, null, 2)
  pubStatus.value = undefined
  compareResult.value = undefined
  nextTick(() => detailRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
  if (r.productId) run(async () => { await loadPublish(r.productId as string) })
}
function parseEditAttrs(): Record<string, unknown> {
  const raw = editAttrs.value.trim()
  if (!raw) return {}
  try {
    const v = JSON.parse(raw)
    if (!v || typeof v !== 'object' || Array.isArray(v)) throw new Error('attrs 需为对象')
    return v as Record<string, unknown>
  } catch { throw new Error('属性修正需为合法 JSON 对象，如 {"color":"黑色"}') }
}
function decide(result: 'PASS' | 'MODIFY' | 'REJECT') {
  run(async () => {
    const r = selected.value
    if (!r) throw new Error('请先在待审列表选择一条记录')
    const payload: Record<string, unknown> = { result }
    if (result === 'MODIFY') {
      const attrs = parseEditAttrs()
      payload.correctedData = { title: editTitle.value.trim(), desc: editDesc.value.trim(), attrs }
    }
    const res = await api<Record<string, any>>('admin/ai/review/' + r.reviewId + '/decide', 'POST', payload)
    notice.value = `审核 #${r.reviewId} 已提交：${res.result}${res.modifiedFields?.length ? '（修正：' + res.modifiedFields.join('、') + '）' : ''}`
    selected.value = undefined
    await refreshAll()
  })
}
function saveManualEdit() {
  run(async () => {
    const r = selected.value
    if (!r || !r.productId) throw new Error('请先选择一条内容待审记录')
    const attrs = parseEditAttrs()
    const res = await api<Record<string, any>>('admin/ai/content/' + r.productId + '/pending', 'POST', {
      title: editTitle.value.trim(), desc: editDesc.value.trim(), attrs
    })
    notice.value = `已保存为人工编辑版本 v${res.contentVersion}，待审 #${res.reviewId}（旧批准已失效）`
    await refreshAll()
    const fresh = workbench.value.find(x => x.reviewId === String(res.reviewId))
    if (fresh) selectReview(fresh)
  })
}

// ---------- 发布上架 ----------
const pubStatus = ref<PublishStatus>()
const inboundSku = ref('')
const inboundQty = ref('1')
async function loadPublish(productId: string) {
  pubStatus.value = await api<PublishStatus>('admin/ai/publish/' + productId + '/status')
}
function confirmInbound() {
  run(async () => {
    const s = pubStatus.value
    if (!s) throw new Error('请先选择商品')
    const body: Record<string, unknown> = {}
    if (s.productType === 'BOOK') {
      body.skuId = Number(inboundSku.value)
      body.quantity = Number(inboundQty.value)
      if (!body.skuId || !body.quantity) throw new Error('图书入库确认需填写 SKU 与数量')
    }
    const res = await api<Record<string, any>>('admin/ai/publish/' + s.productId + '/inbound', 'POST', body)
    notice.value = `入库确认成功：商品 ${s.productId}，入库 ${res.stockAdded} 件，当前库存 ${res.stockQty ?? '-'}`
    await loadPublish(s.productId)
  })
}
function publishProduct() {
  run(async () => {
    const s = pubStatus.value
    if (!s) throw new Error('请先选择商品')
    const res = await api<Record<string, any>>('admin/ai/publish/' + s.productId, 'POST')
    notice.value = `发布成功：${res.action}（内容版本 v${res.contentVersion}）`
    await loadPublish(s.productId)
  })
}

// ---------- 模板对比与灰度 ----------
const cmpProduct = ref('')
const cmpScene = ref('GOODS_TITLE_BOOK')
const cmpA = ref('1')
const cmpB = ref('2')
const compareResult = ref<Record<string, any>>()
const prompts = ref<PromptTpl[]>([])
const promptScene = ref('GOODS_TITLE_BOOK')
const scenes = ['GOODS_TITLE_BOOK', 'GOODS_TITLE_CLOTHING', 'GOODS_DESC_BOOK', 'GOODS_DESC_CLOTHING', 'GOODS_ATTR_FILL']

async function loadPrompts() {
  prompts.value = await api<PromptTpl[]>('admin/ai/prompts?scene=' + promptScene.value)
}
function runCompare() {
  run(async () => {
    const pid = Number(cmpProduct.value)
    if (!pid) throw new Error('请填写对比用的商品 ID')
    compareResult.value = await api<Record<string, any>>('admin/ai/content/compare', 'POST', {
      productId: pid, scene: cmpScene.value, versionA: Number(cmpA.value), versionB: Number(cmpB.value)
    })
  })
}
function saveGray(p: PromptTpl) {
  run(async () => {
    const ratio = Number(p.grayRatio)
    if (Number.isNaN(ratio) || ratio < 0 || ratio > 1) throw new Error('灰度比例需在 0~1 之间')
    await api('admin/ai/prompts/' + p.id + '/gray', 'POST', { ratio })
    notice.value = `模板 ${p.scene} ${p.name} v${p.version} 灰度比例已设为 ${ratio}`
    await loadPrompts()
  })
}

let timer: number | undefined
onMounted(() => {
  run(refreshAll)
  run(loadPrompts)
  timer = window.setInterval(() => { if (!busy.value) void refreshAll().catch(() => {}) }, 4000)
})
onUnmounted(() => { if (timer) window.clearInterval(timer) })
</script>

<template>
  <p v-if="error" class="warn" role="alert">⚠ {{ error }}</p>
  <p v-if="notice" class="ok-msg">✓ {{ notice }}</p>

  <section class="panel card">
    <h3>AI 内容生成（批量：图书标题/描述 + 服装属性补全；结果写入待审版本，不覆盖正式字段）</h3>
    <div class="grid">
      <label>商品 ID（逗号分隔）<input v-model="batchIds" placeholder="如 30,33,34,31,32" /></label>
      <label>模拟未核实主张（仅 mock 测试，如 附赠限量书签）<input v-model="batchClaim" placeholder="留空为正常生成" /></label>
      <label>模拟低置信属性（仅 mock，逗号分隔，如 color）<input v-model="batchLowConf" placeholder="低于 0.7 的值留空进审核" /></label>
    </div>
    <div class="line">
      <ElButton color="#195744" :loading="busy" @click="submitBatch">批量生成</ElButton>
      <ElButton :disabled="busy" @click="run(refreshAll)">刷新</ElButton>
    </div>
    <table>
      <thead><tr><th>任务</th><th>来源</th><th>输入版本</th><th>状态</th><th>结果 / 错误</th><th>创建时间</th></tr></thead>
      <tbody>
        <tr v-for="t in tasks" :key="t.taskId">
          <td>#{{ t.taskId }}</td><td>{{ t.sourceKey }}</td><td>v{{ t.inputVersion }}</td>
          <td><span :class="{ active: t.status === 'SUCCESS' }">{{ t.status }}</span></td>
          <td>{{ t.output?.result?.action || t.errorMessage || '-' }}</td>
          <td>{{ t.createdAt?.replace('T', ' ') }}</td>
        </tr>
      </tbody>
    </table>
    <div v-if="!tasks.length && !busy" class="empty">暂无内容生成任务</div>
  </section>

  <section class="panel card">
    <div class="line">
      <h3>审核工作台（来源：阶段八低置信 REVIEW + AI 生成待确认）</h3>
      <div>
        <select v-model="workSource" @change="run(refreshReview)">
          <option value="ALL">全部待审</option>
          <option value="CONTENT">AI 内容待确认</option>
          <option value="PIPELINE">识别低置信复核</option>
        </select>
        <ElButton :disabled="busy" @click="run(refreshReview)">刷新待审</ElButton>
      </div>
    </div>
    <div v-if="stats" class="stats">
      <div><small>待审</small><b>{{ stats.pending }}</b></div>
      <div><small>已审</small><b>{{ stats.decided }}</b></div>
      <div><small>通过率</small><b>{{ pct(stats.passRate) }}</b></div>
      <div><small>人工修正率</small><b>{{ pct(stats.modifyRate) }}</b></div>
      <div><small>AI 建议采纳率</small><b>{{ pct(stats.adoptRate) }}</b><small>{{ stats.fieldsAdopted }}/{{ stats.fieldsCompared }} 字段</small></div>
      <div><small>平均审核耗时</small><b>{{ secs(stats.avgReviewMs) }}</b></div>
    </div>
    <table>
      <thead><tr><th>审核</th><th>来源</th><th>商品</th><th>版本</th><th>置信/低置信字段</th><th>未核实主张</th><th>等待</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="r in workbench" :key="r.reviewId" :class="{ picked: selected?.reviewId === r.reviewId }">
          <td>#{{ r.reviewId }}</td>
          <td>{{ r.source === 'PIPELINE_REVIEW' ? '识别复核' : (r.reviewType === 'MANUAL' ? '人工编辑待审' : 'AI 生成待确认') }}</td>
          <td>{{ r.productId ?? '-' }}<small v-if="r.sourceKey"> · {{ r.sourceKey }}</small></td>
          <td>v{{ r.contentVersion }}</td>
          <td>{{ r.lowConfidenceFields?.length ? r.lowConfidenceFields.join(', ') : '-' }}<small v-if="r.confidence && Object.keys(r.confidence).length"> · {{ pretty(r.confidence) }}</small></td>
          <td>{{ r.unverifiedClaims?.length ? r.unverifiedClaims.map(c => c.type + ':' + c.text).join('；') : (r.reviewReason ? r.reviewReason + ' ' + (r.reviewMessage || '') : '-') }}</td>
          <td>{{ secs(r.pendingMs) }}</td>
          <td><ElButton size="small" :disabled="busy" @click="selectReview(r)">查看 / 审核</ElButton></td>
        </tr>
      </tbody>
    </table>
    <div v-if="!workbench.length && !busy" class="empty">暂无待审记录</div>
  </section>

  <section v-if="selected" ref="detailRef" class="panel card">
    <h3>审核 #{{ selected.reviewId }} · 商品 {{ selected.productId }} · 内容版本 v{{ selected.contentVersion }} · {{ selected.source === 'PIPELINE_REVIEW' ? '识别低置信复核' : 'AI 内容' }}</h3>
    <p v-if="selected.unverifiedClaims?.length" class="warn">
      未核实主张（不得通过/发布，需修改描述或先核实主数据）：{{ selected.unverifiedClaims.map(c => c.type + '「' + c.text + '」').join('、') }}
    </p>
    <h4>正式字段 vs 待审建议（差异高亮）</h4>
    <table>
      <thead><tr><th>字段</th><th>正式内容（未上架为当前草稿）</th><th>待审建议</th><th>变更</th></tr></thead>
      <tbody>
        <tr v-for="d in (selected.diffs || [])" :key="d.field" :class="{ changed: d.changed }">
          <td>{{ d.field }}</td><td>{{ d.original ?? '—' }}</td><td>{{ d.ai ?? '—' }}</td><td>{{ d.changed ? '有修改' : '一致' }}</td>
        </tr>
      </tbody>
    </table>
    <p v-if="selected.templateVersions" class="muted">模板版本：{{ pretty(selected.templateVersions) }}</p>

    <div class="editor">
      <label>标题（≤30 字，当前 {{ editTitle.trim().length }} 字）
        <ElInput v-model="editTitle" maxlength="60" />
      </label>
      <label>描述（150~250 字，当前 {{ editDesc.trim().length }} 字）
        <textarea v-model="editDesc" rows="6"></textarea>
      </label>
      <label>属性补全结果 / 修正（JSON，仅服装生效；高置信≥0.7 已填入，低置信留空）
        <textarea v-model="editAttrs" rows="3"></textarea>
      </label>
    </div>
    <div class="line">
      <ElButton :disabled="busy" @click="decide('PASS')">通过 PASS（采用 AI 建议）</ElButton>
      <ElButton color="#195744" :disabled="busy" @click="decide('MODIFY')">修改后通过 MODIFY</ElButton>
      <ElButton type="danger" plain :disabled="busy" @click="decide('REJECT')">驳回 REJECT</ElButton>
      <ElButton :disabled="busy" @click="saveManualEdit">保存人工修改并重新送审</ElButton>
    </div>

    <div v-if="pubStatus" class="publish">
      <h4>发布上架（审核通过仅保留待发布版本，发布时才覆盖正式字段；库存只由入库确认/回收结算写入）</h4>
      <div class="pubgrid">
        <div><small>商品状态</small><b>{{ pubStatus.status }}</b></div>
        <div><small>入库确认</small><b>{{ pubStatus.inboundStatus }}</b></div>
        <div><small>内容版本</small><b>v{{ pubStatus.contentVersion }} / 已批准 {{ pubStatus.approvedContentVersion ?? '-' }} / 已发布 {{ pubStatus.publishedContentVersion ?? '-' }}</b></div>
        <div><small>当前版本已批准</small><b>{{ pubStatus.contentApproved ? '是' : '否' }}</b></div>
      </div>
      <p>正式标题：{{ pubStatus.title }}</p>
      <p class="muted">正式描述：{{ pubStatus.description || '（暂无）' }}</p>
      <p v-if="pubStatus.clothing" class="muted">服装单品：{{ pretty(pubStatus.clothing) }}</p>
      <p v-if="pubStatus.skus" class="muted">图书 SKU：{{ pretty(pubStatus.skus) }}</p>
      <div class="line">
        <template v-if="pubStatus.productType === 'BOOK'">
          <label class="inline">SKU ID <input v-model="inboundSku" placeholder="如 54" style="width:90px" /></label>
          <label class="inline">入库数量 <input v-model="inboundQty" style="width:70px" /></label>
        </template>
        <ElButton :disabled="busy || pubStatus.inboundStatus === 'CONFIRMED'" @click="confirmInbound">入库确认（手工入库）</ElButton>
        <ElButton color="#195744" :disabled="busy" @click="publishProduct">发布上架</ElButton>
      </div>
    </div>
  </section>

  <section class="panel card">
    <h3>模板版本对比与灰度切流（Few-shot 模板：2 正例 + 1 反例；调用日志记录模板版本）</h3>
    <div class="grid">
      <label>对比商品 ID<input v-model="cmpProduct" placeholder="如 34" /></label>
      <label>场景
        <select v-model="cmpScene">
          <option v-for="s in scenes" :key="s" :value="s">{{ s }}</option>
        </select>
      </label>
      <label>版本 A<input v-model="cmpA" /></label>
      <label>版本 B<input v-model="cmpB" /></label>
    </div>
    <div class="line"><ElButton :disabled="busy" @click="runCompare">对比两版模板输出</ElButton></div>
    <pre v-if="compareResult">{{ pretty(compareResult) }}</pre>

    <div class="line">
      <h4>模板版本列表</h4>
      <div>
        <select v-model="promptScene" @change="run(loadPrompts)">
          <option v-for="s in scenes" :key="s" :value="s">{{ s }}</option>
        </select>
        <ElButton :disabled="busy" @click="run(loadPrompts)">刷新模板</ElButton>
      </div>
    </div>
    <table>
      <thead><tr><th>ID</th><th>场景</th><th>名称</th><th>版本</th><th>生效</th><th>灰度比例(0~1)</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-for="p in prompts" :key="p.id">
          <td>{{ p.id }}</td><td>{{ p.scene }}</td><td>{{ p.name }}</td><td>v{{ p.version }}</td>
          <td><span :class="{ active: p.active }">{{ p.active ? '生效' : '备用' }}</span></td>
          <td><input v-model="p.grayRatio" style="width:80px" :disabled="p.active" /></td>
          <td><ElButton size="small" :disabled="busy || p.active" @click="saveGray(p)">设置灰度</ElButton></td>
        </tr>
      </tbody>
    </table>
    <small>说明：生效版本不可设灰度；非生效版本按商品 ID 确定性分桶切流（比例 0 关闭）。</small>
  </section>
</template>

<style scoped>
.warn { color: #a33322; }
.ok-msg { color: #176d48; }
.panel { border-radius: 16px; overflow: auto; padding: 8px 20px; background: #fff; }
.card { padding: 20px 24px; margin-bottom: 20px; border-radius: 16px; }
.card h3 { margin: 8px 0 14px; font-size: 16px; }
.card h4 { margin: 12px 0 6px; font-size: 14px; }
.grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 10px 18px; }
.grid label { margin: 6px 0; font-size: 13px; display: block; }
.grid input, .grid select, textarea, select { display: block; width: 100%; margin-top: 4px; padding: 8px 10px; border: 1px solid #d5ddd4; border-radius: 8px; font: 14px/1.5 inherit; background: #fbfcf9; color: inherit; }
table { width: 100%; border-collapse: collapse; text-align: left; min-width: 540px; }
td, th { padding: 10px 8px; border-bottom: 1px solid #eef0ec; overflow-wrap: anywhere; font-size: 14px; vertical-align: top; }
.empty { color: #806446; margin: 14px 0; }
.active { color: #176d48; background: #e5f3e6; padding: 4px 10px; border-radius: 15px; }
.line { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin: 14px 0; }
.line > div { display: flex; align-items: center; gap: 8px; }
.stats, .pubgrid { display: grid; grid-template-columns: repeat(auto-fit, minmax(130px, 1fr)); gap: 10px; margin: 12px 0; }
.stats div, .pubgrid div { background: #f4f7f2; border-radius: 10px; padding: 10px 12px; }
.stats small, .pubgrid small { display: block; color: #68786f; font-size: 12px; }
.stats b, .pubgrid b { font-size: 18px; }
tr.picked { background: #eef6ef; }
tr.changed td { background: #fff8ec; }
.editor label { display: block; margin: 10px 0; font-size: 13px; }
.editor textarea { font: 13px/1.6 inherit; }
.publish { border-top: 1px dashed #dce3da; margin-top: 16px; padding-top: 8px; }
.muted { color: #68786f; font-size: 13px; overflow-wrap: anywhere; }
.inline { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; }
pre { background: #f4f7f2; border-radius: 10px; padding: 12px; overflow: auto; max-height: 360px; font-size: 12px; line-height: 1.5; }
</style>
