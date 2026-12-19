<script setup lang="ts">
import { computed, nextTick, ref, onMounted, onUnmounted } from 'vue'
import { ElButton, ElInput } from 'element-plus'
import 'element-plus/es/components/button/style/css'
import 'element-plus/es/components/input/style/css'
import ContentWorkbench from './ContentWorkbench.vue'
import PricingWorkbench from './PricingWorkbench.vue'
import RecycleWorkbench from './RecycleWorkbench.vue'
import CatalogWorkbench from './CatalogWorkbench.vue'
import OrderWorkbench from './OrderWorkbench.vue'
import OpsWorkbench from './OpsWorkbench.vue'

type Login = { token: string; role: 'ADMIN' | 'OPERATOR' }
type Member = { id: string; nickname: string; memberLevel: number; status: 'ACTIVE' | 'DISABLED' }
type StepItem = { step: string; status: string; attempt: number; durationMs: number; detail?: Record<string, unknown> }
type PipelineTask = {
  taskId: string; taskType: string; sourceKey: string; inputVersion: number; status: string
  retryCount: number; errorMessage: string | null; createdAt: string; pendingReview: boolean
  steps: StepItem[]; input: Record<string, unknown> | null; output: Record<string, any> | null
}
type ReviewRow = {
  reviewId: string; taskId: string; taskType: string; sourceKey: string; taskStatus: string
  reviewReason: string | null; reviewMessage: string | null; lowConfidenceFields: string[] | null
}

const auth = ref<Login>()
const rows = ref<Member[]>([])
const username = ref('')
const password = ref('')
const health = ref('正在检查')
const page = ref(1)
const busy = ref(false)
const error = ref('')
const confirm = ref<Member>()
const tab = ref<'members' | 'pipeline' | 'content' | 'pricing' | 'recycle' | 'catalog' | 'orders' | 'ops'>('members')
const pageMeta = computed(() => ({
  members: { title: '会员管理', desc: '查看会员资料，必要时启用或停用账号。' },
  pipeline: { title: 'AI 商品录入', desc: '上传商品图片，由 AI 识别并生成资料；识别把握不高的字段会进入待人工确认。' },
  content: { title: '内容生成与审核', desc: '生成商品文案并人工审核，审核通过后发布上架。' },
  pricing: { title: '智能定价', desc: '查看系统给出的调价建议，确认后才会更新售价；也可以按需开启自动调价。' },
  recycle: { title: '回收审核', desc: '核对用户寄来的物品，录入质检结果与成交价，并完成结算入账。' },
  catalog: { title: '商品管理', desc: '管理回收入库的二手图书与服装：补齐图片、文案、售价与分类，审核通过后上架到小程序；也支持下架、重新上架与库存盘点。' },
  orders: { title: '订单与资金', desc: '处理订单发货（填写物流单号）、退款申请审核与余额提现打款审核；会员可在小程序查看物流并申请退款。' },
  ops: { title: '运营配置', desc: '配置小程序首页 Banner、公告栏与热门搜索词；保存后小程序重新进入首页或搜索页即可看到最新内容。' }
}[tab.value]))

// ---------- AI 管线 ----------
const tasks = ref<PipelineTask[]>([])
const detail = ref<PipelineTask>()
const reviews = ref<ReviewRow[]>([])
const selectedTaskId = ref('')
const corrected = ref('{}')
const imageUrl = ref('')
const taskType = ref('GOODS_BOOK_PIPELINE')
const sourceKey = ref('')
const selfGrade = ref('GOOD')
const supText = ref('')
const lowConf = ref('')
const uploading = ref(false)
const qcOrder = ref('')
const qcItem = ref('')
const qcImage = ref('')
let timer: number | undefined

async function check() {
  try {
    const res = await fetch('/actuator/health', {signal:AbortSignal.timeout(5000)})
    health.value = res.ok && (await res.json()).status === 'UP' ? '服务正常' : '服务异常'
  } catch { health.value = '连接失败' }
}
onMounted(() => {
  check()
  timer = window.setInterval(() => {
    if (auth.value && tab.value === 'pipeline' && !busy.value) void pollPipeline()
  }, 2500)
})
onUnmounted(() => { if (timer) window.clearInterval(timer) })

function clear() {
  auth.value=undefined
  confirm.value=undefined
  rows.value=[]
  password.value=''
  page.value=1
  tasks.value=[]; detail.value=undefined; reviews.value=[]; selectedTaskId.value=''; corrected.value='{}'
  imageUrl.value=''; sourceKey.value=''; supText.value=''; lowConf.value=''
}
async function api<T>(path: string, method='GET', body?: object): Promise<T> {
  const response = await fetch('/api/'+path,{
    method, signal:AbortSignal.timeout(10000),
    headers: { 'Content-Type':'application/json', ...(auth.value ? {Authorization:'Bearer '+auth.value.token} : {}) },
    body: JSON.stringify(body)
  })
  if (response.status===401) {
    clear()
    throw new Error(path==='admin/login' ? '账号或密码错误' : '登录已过期，请重新登录')
  }
  if (!response.headers.get('content-type')?.includes('json')) throw new Error('后端未连接')
  const result = await response.json()
  if (!response.ok || result.code!==0) throw new Error(result.message || '请求失败')
  return result.data
}
async function uploadImage(file: File): Promise<string> {
  const form = new FormData()
  form.append('file', file)
  const response = await fetch('/api/file/upload', {
    method: 'POST', signal: AbortSignal.timeout(15000),
    headers: auth.value ? { Authorization: 'Bearer ' + auth.value.token } : {},
    body: form
  })
  if (!response.headers.get('content-type')?.includes('json')) throw new Error('后端未连接')
  const result = await response.json()
  if (!response.ok || result.code !== 0) throw new Error(result.message || '上传失败')
  return result.data.url as string
}
async function run(fn: ()=>Promise<void>) {
  if (busy.value) return
  busy.value=true
  error.value=''
  try { await fn() }
  catch(e) { error.value=e instanceof Error ? e.message : '服务暂时不可用' }
  finally { busy.value=false }
}
async function load(n=1) {
  rows.value=await api<Member[]>('admin/members?page='+n)
  page.value=n
}
function login() {
  run(async ()=>{
    auth.value=await api<Login>('admin/login','POST',{username:username.value.trim(), password:password.value})
    password.value=''
    await load()
  })
}
function logout() {
  run(async ()=>{try { await api('auth/logout','POST') } finally {clear()} })
}
function change(m: Member) {
  run(async ()=>{
    confirm.value=undefined
    await api('admin/members/'+m.id+'/status','PUT',{status:m.status==='ACTIVE'?'DISABLED':'ACTIVE'})
    await load(page.value)
  })
}

// ---------- 管线操作 ----------
async function pollPipeline() {
  try {
    await refreshPipeline()
  } catch { /* 轮询失败不打断页面 */ }
}
async function refreshPipeline() {
  const [t, r] = await Promise.all([
    api<PipelineTask[]>('admin/ai/pipeline/tasks?page=1&size=20'),
    api<ReviewRow[]>('admin/ai/pipeline/reviews')
  ])
  tasks.value = t
  reviews.value = r
  if (selectedTaskId.value) {
    detail.value = await api<PipelineTask>('admin/ai/pipeline/tasks/' + selectedTaskId.value)
  }
}
function openTab(next: 'members' | 'pipeline' | 'content' | 'pricing' | 'recycle' | 'catalog' | 'orders' | 'ops') {
  tab.value = next
  if (next === 'pipeline') run(refreshPipeline)
}
function onFile(ev: Event) {
  const input = ev.target as HTMLInputElement
  const file = input.files && input.files[0]
  if (!file) return
  run(async () => {
    uploading.value = true
    try { imageUrl.value = await uploadImage(file) } finally { uploading.value = false }
  })
}
function submitTask() {
  run(async () => {
    if (!imageUrl.value) throw new Error('请先上传图片')
    const payload: Record<string, unknown> = { imageUrls: [imageUrl.value] }
    if (supText.value.trim()) payload.text = supText.value.trim()
    if (selfGrade.value) payload.selfGrade = selfGrade.value
    if (lowConf.value.trim()) payload.mockLowConfidenceFields = lowConf.value.split(',').map(s => s.trim()).filter(Boolean)
    const task = await api<PipelineTask>('admin/ai/pipeline/tasks', 'POST', {
      taskType: taskType.value, sourceKey: sourceKey.value.trim() || undefined, input: payload
    })
    selectedTaskId.value = task.taskId
    detail.value = task
    corrected.value = '{}'
    await refreshPipeline()
  })
}
const taskDetailRef = ref<HTMLElement | null>(null)
function scrollToTaskDetail() {
  nextTick(() => taskDetailRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
}
function selectTask(t: PipelineTask) {
  selectedTaskId.value = t.taskId
  detail.value = t
  const rd = t.output?.reviewData as Record<string, unknown> | undefined
  corrected.value = JSON.stringify(rd && (rd.attrs || rd.isbn || rd.candidates) ? (rd.attrs || rd) : {}, null, 2)
  scrollToTaskDetail()
}
function rerun(id: string) {
  run(async () => {
    const t = await api<PipelineTask>('admin/ai/pipeline/tasks/' + id + '/rerun', 'POST')
    selectedTaskId.value = t.taskId
    detail.value = t
    await refreshPipeline()
  })
}
function resolve(taskId: string, result: 'PASS' | 'MODIFY' | 'REJECT') {
  run(async () => {
    let data: Record<string, unknown> = {}
    if (result === 'MODIFY' && corrected.value.trim()) {
      try { data = JSON.parse(corrected.value) } catch { throw new Error('修正内容需为合法 JSON') }
    }
    await api('admin/ai/pipeline/tasks/' + taskId + '/review', 'POST', { result, correctedData: data })
    await refreshPipeline()
  })
}
function submitQc() {
  run(async () => {
    if (!qcOrder.value.trim() || !qcItem.value.trim() || !qcImage.value.trim()) throw new Error('请填写回收单号、明细 ID 与图片地址')
    const t = await api<PipelineTask>('admin/ai/pipeline/recycle-isbn', 'POST', {
      recycleOrderId: Number(qcOrder.value), itemId: Number(qcItem.value), imageUrl: qcImage.value.trim()
    })
    selectedTaskId.value = t.taskId
    detail.value = t
    await refreshPipeline()
  })
}
const pretty = (v: unknown) => JSON.stringify(v, null, 2)
</script>

<template>
  <header class="topbar">
    <div class="brandmark"><strong>拾光集</strong><span>运营中心</span></div>
    <button type="button" class="health" title="点击重新检查后端连接" @click="check"><i :class="{ok: health==='服务正常'}"></i>{{ health }} ↻</button>
  </header>
  <main v-if="!auth" class="entry">
    <section class="brand">
      <small>SHIGUANG　 /　 运营工作台</small>
      <h1>旧书与衣物，<br>再遇新主人。</h1>
      <div class="books" aria-hidden="true"><b v-for="n in 6" :key="n"></b></div>
    </section>
    <form @submit.prevent="login">
      <h2>员工登录</h2>
      <label>账号<ElInput v-model="username" autocomplete="username" size="large" placeholder="请输入员工账号"/></label>
      <label>密码<ElInput v-model="password" autocomplete="current-password" size="large" type="password" show-password placeholder="请输入密码"/></label>
      <p v-if="error" role="alert">{{error}}</p>
      <ElButton native-type="submit" color="#195744" size="large" :loading="busy" :disabled="!username.trim() || !password">登录工作台</ElButton>
    </form>
  </main>
  <main v-else class="workspace">
    <div class="topnav">
      <nav class="tabs" aria-label="功能导航">
        <button type="button" class="tab" :class="{active: tab==='members'}" :disabled="busy" @click="openTab('members')">会员管理</button>
        <button type="button" class="tab" :class="{active: tab==='pipeline'}" :disabled="busy" @click="openTab('pipeline')">AI 商品录入</button>
        <button type="button" class="tab" :class="{active: tab==='content'}" :disabled="busy" @click="openTab('content')">内容审核</button>
        <button type="button" class="tab" :class="{active: tab==='pricing'}" :disabled="busy" @click="openTab('pricing')">智能定价</button>
        <button type="button" class="tab" :class="{active: tab==='recycle'}" :disabled="busy" @click="openTab('recycle')">回收审核</button>
        <button type="button" class="tab" :class="{active: tab==='catalog'}" :disabled="busy" @click="openTab('catalog')">商品管理</button>
        <button type="button" class="tab" :class="{active: tab==='orders'}" :disabled="busy" @click="openTab('orders')">订单与资金</button>
        <button type="button" class="tab" :class="{active: tab==='ops'}" :disabled="busy" @click="openTab('ops')">运营配置</button>
      </nav>
      <div class="who">
        <span>{{ auth.role==='ADMIN' ? '管理员' : '运营人员' }}</span>
        <button type="button" class="logout" :disabled="busy" @click="logout">退出</button>
      </div>
    </div>
    <div class="page-head">
      <h2>{{ pageMeta.title }}</h2>
      <p>{{ pageMeta.desc }}</p>
    </div>
    <p v-if="error" class="alert" role="alert">{{error}}</p>

    <template v-if="tab==='members'">
      <section class="panel">
        <table>
          <thead><tr><th>会员编号</th><th>昵称</th><th>等级</th><th>状态</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="m in rows" :key="m.id">
              <td>{{m.id}}</td><td>{{m.nickname}}</td><td>Lv. {{m.memberLevel}}</td>
              <td><span :class="{active:m.status==='ACTIVE'}">{{m.status==='ACTIVE'?'正常':'已停用'}}</span></td>
              <td><ElButton v-if="auth.role==='ADMIN'" :disabled="busy" @click="confirm=m">{{m.status==='ACTIVE'?'停用':'启用'}}</ElButton><span v-else>只读</span></td>
            </tr>
          </tbody>
        </table>
        <div v-if="!rows.length && !busy" class="empty">本页暂无会员</div>
      </section>
      <div class="line">
        <ElButton :disabled="busy" @click="run(()=>load(page))">刷新</ElButton>
        <div><ElButton :disabled="busy || page===1" @click="run(()=>load(page-1))">上一页</ElButton>　第 {{page}} 页　<ElButton :disabled="busy || rows.length<20" @click="run(()=>load(page+1))">下一页</ElButton></div>
      </div>
    </template>

    <template v-else-if="tab==='pipeline'">
      <section class="panel card">
        <h3>发起 AI 管线（上传图片 → 异步处理 → 草稿/REVIEW）</h3>
        <div class="grid">
          <label>图片（复用 /api/file/upload）
            <input type="file" accept="image/png,image/jpeg" @change="onFile" />
            <small v-if="uploading">上传中…</small>
            <small v-else-if="imageUrl">已上传：{{imageUrl}}</small>
          </label>
          <label>任务类型
            <select v-model="taskType">
              <option value="GOODS_BOOK_PIPELINE">图书管线 GOODS_BOOK_PIPELINE</option>
              <option value="GOODS_CLOTHING_PIPELINE">服装管线 GOODS_CLOTHING_PIPELINE</option>
            </select>
          </label>
          <label>来源编号 sourceKey（留空自动生成，同来源重跑复用草稿）
            <input v-model="sourceKey" placeholder="如 manual-book-1" />
          </label>
          <label>品相 selfGrade（图书用）
            <select v-model="selfGrade">
              <option value="NEW">NEW</option><option value="LIKE_NEW">LIKE_NEW</option>
              <option value="GOOD">GOOD</option><option value="ACCEPTABLE">ACCEPTABLE</option>
            </select>
          </label>
          <label>补充文本
            <input v-model="supText" placeholder="可选：颜色/瑕疵等描述" />
          </label>
          <label>模拟低置信字段（仅 mock 测试，逗号分隔，如 color）
            <input v-model="lowConf" placeholder="留空表示正常置信度" />
          </label>
        </div>
        <div class="line"><ElButton color="#195744" :loading="busy" :disabled="uploading || !imageUrl" @click="submitTask">发起管线任务</ElButton></div>
      </section>

      <section class="panel card">
        <div class="line"><h3>任务列表</h3><ElButton :disabled="busy" @click="run(refreshPipeline)">刷新</ElButton></div>
        <table>
          <thead><tr><th>任务</th><th>类型</th><th>来源</th><th>版本</th><th>状态</th><th>重试</th><th>结果/原因</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="t in tasks" :key="t.taskId" :class="{picked: selectedTaskId===t.taskId}">
              <td>#{{t.taskId}}</td>
              <td>{{t.taskType==='GOODS_BOOK_PIPELINE'?'图书':'服装'}}</td>
              <td>{{t.sourceKey}}</td>
              <td>v{{t.inputVersion}}</td>
              <td><span :class="{active:t.status==='SUCCESS'}">{{t.status}}</span></td>
              <td>{{t.retryCount}}</td>
              <td>{{t.output?.result?.action || t.output?.reviewReason || t.errorMessage || '-'}}</td>
              <td>
                <ElButton size="small" @click="selectTask(t)">查看</ElButton>
                <ElButton size="small" :disabled="busy || !['FAILED','REVIEW','SUCCESS'].includes(t.status)" @click="rerun(t.taskId)">重跑</ElButton>
              </td>
            </tr>
          </tbody>
        </table>
        <div v-if="!tasks.length && !busy" class="empty">暂无任务</div>
      </section>

      <section v-if="detail" ref="taskDetailRef" class="panel card">
        <h3>任务 #{{detail.taskId}} 详情（{{detail.status}}）</h3>
        <p v-if="detail.errorMessage" class="warn">错误：{{detail.errorMessage}}</p>
        <div class="cols">
          <div>
            <h4>步骤明细（steps_json）</h4>
            <pre>{{ pretty(detail.steps) }}</pre>
          </div>
          <div>
            <h4>输出（output_json 摘要）</h4>
            <pre>{{ pretty({ result: detail.output?.result, reviewReason: detail.output?.reviewReason, reviewMessage: detail.output?.reviewMessage, lowConfidenceFields: detail.output?.lowConfidenceFields, reviewData: detail.output?.reviewData }) }}</pre>
          </div>
        </div>
      </section>

      <section class="panel card">
        <h3>待人工确认（REVIEW 列表）</h3>
        <table>
          <thead><tr><th>任务</th><th>类型</th><th>来源</th><th>状态</th><th>原因</th><th>低置信字段</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="r in reviews" :key="r.reviewId">
              <td>#{{r.taskId}}</td>
              <td>{{r.taskType==='GOODS_BOOK_PIPELINE'?'图书':'服装'}}</td>
              <td>{{r.sourceKey}}</td>
              <td>{{r.taskStatus}}</td>
              <td>{{r.reviewReason || '-'}}<br><small>{{r.reviewMessage}}</small></td>
              <td>{{r.lowConfidenceFields?.join(', ') || '-'}}</td>
              <td><ElButton size="small" :disabled="busy" @click="run(async()=>{ const t = await api<PipelineTask>('admin/ai/pipeline/tasks/'+r.taskId); selectTask(t) })">查看/修正</ElButton></td>
            </tr>
          </tbody>
        </table>
        <div v-if="!reviews.length && !busy" class="empty">暂无待审任务</div>
        <div v-if="reviews.length" class="resolve">
          <label>人工修正 JSON（当前选中任务 #{{selectedTaskId || '-' }}；如 {"isbn":"978..."} / {"title":"...","author":"..."} / {"color":"深蓝"} / {"grade":"GOOD"}）
            <textarea v-model="corrected" rows="3"></textarea>
          </label>
          <div class="line">
            <ElButton :disabled="busy || !selectedTaskId" @click="resolve(selectedTaskId, 'PASS')">通过 PASS</ElButton>
            <ElButton color="#195744" :disabled="busy || !selectedTaskId" @click="resolve(selectedTaskId, 'MODIFY')">修正提交 MODIFY</ElButton>
            <ElButton :disabled="busy || !selectedTaskId" @click="resolve(selectedTaskId, 'REJECT')">驳回 REJECT</ElButton>
          </div>
        </div>
      </section>

      <section class="panel card">
        <h3>回收质检 · 拍照识别 ISBN 一键补录（仅回填 recycle_item，不建商品不建库存）</h3>
        <div class="grid">
          <label>回收单 ID<input v-model="qcOrder" placeholder="如 4" /></label>
          <label>回收明细 ID<input v-model="qcItem" placeholder="如 5" /></label>
          <label>图片地址<input v-model="qcImage" placeholder="/api/file/..." /></label>
        </div>
        <div class="line"><ElButton color="#195744" :disabled="busy" @click="submitQc">发起 ISBN 识别补录</ElButton></div>
      </section>
    </template>

    <template v-else-if="tab==='content'">
      <ContentWorkbench :token="auth.token" />
    </template>

    <template v-else-if="tab==='recycle'">
      <RecycleWorkbench :token="auth.token" />
    </template>

    <template v-else-if="tab==='catalog'">
      <CatalogWorkbench :token="auth.token" />
    </template>

    <template v-else-if="tab==='orders'">
      <OrderWorkbench :token="auth.token" :role="auth.role" />
    </template>

    <template v-else-if="tab==='ops'">
      <OpsWorkbench :token="auth.token" />
    </template>

    <PricingWorkbench v-else-if="tab==='pricing'" :token="auth.token" />

    <div v-if="confirm" class="overlay" @click.self="confirm=undefined">
      <section role="dialog" aria-modal="true">
        <h3>确认{{confirm.status==='ACTIVE'?'停用':'启用'}}会员「{{confirm.nickname}}」？</h3>
        <div v-if="confirm.status==='ACTIVE'">该会员的现有登录将立即失效。</div>
        <div class="line"><ElButton @click="confirm=undefined">取消</ElButton><ElButton color="#195744" @click="change(confirm)">确认</ElButton></div>
      </section>
    </div>
  </main>
</template>

<style>
:root{--ink:#193a31;--ink-2:#44554c;--muted:#68786f;--brand:#195744;--brand-dark:#134536;--brand-soft:#e9f1ec;--line:#dce3da;--line-soft:#eef0ec;--bg:#f5f6f1;--danger:#a33322;--amber:#8a6414}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.6 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}
button,input,select,textarea{font-family:inherit}
header.topbar{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:16px 6vw;border-bottom:1px solid var(--line);background:#fff}
.brandmark{display:flex;align-items:baseline}
.brandmark strong{font:bold 22px/1.2 serif;letter-spacing:3px}
.brandmark span{margin-left:18px;padding-left:18px;border-left:1px solid #cad4ca;color:var(--ink-2);font-size:14px}
.health{display:inline-flex;align-items:center;gap:6px;border:1px solid transparent;border-radius:999px;background:#f1f5f0;padding:5px 12px;color:inherit;cursor:pointer;font-size:13px;transition:background .15s ease,border-color .15s ease,transform .1s ease}
.health:hover{background:#e7efe8;border-color:#c9d8cc}
.health:active{transform:translateY(1px)}
.health i{display:inline-block;width:8px;height:8px;background:#c87151;border-radius:50%}
.health i.ok{background:#29895c}
main{max-width:1240px;width:92%;margin:26px auto 56px}
main.entry{max-width:960px;width:90%;margin:10vh auto;display:grid;grid-template-columns:1fr 1fr;overflow:hidden;border-radius:22px;box-shadow:0 18px 48px #1234260d;background:#fff;padding:0}
.brand{padding:12%;background:#164837;color:#f9f4db;display:flex;flex-direction:column}
.brand small{font-size:13px;letter-spacing:1px;color:#f9f4db;opacity:.85}
.brand h1{font:bold clamp(32px,3.3vw,52px)/1.4 serif;margin:38px 0}
.books{display:flex;align-items:end;gap:5px;margin-top:auto;border-bottom:3px solid #b6ceb4}
.books b{height:70px;width:22px;background:#f3ce88;border-top:7px double #164837}
.books b:nth-child(even){height:90px;background:#a2cabb}
.books b:nth-child(3){height:80px;background:#d8896c;width:32px}
.books b:last-child{transform:rotate(-18deg);transform-origin:left bottom;margin-left:3px}
main.entry form{padding:12%;background:#fff}
main.entry h2{margin:0 0 6px;font-size:22px}
main.entry label{display:block;margin:20px 0;color:var(--ink-2);font-size:14px}
main.entry label .el-input{margin-top:6px}
main.entry .el-button{width:100%;margin-top:10px}
main.entry [role="alert"]{color:var(--danger);font-size:14px;margin:10px 0 0}
.topnav{display:flex;align-items:center;justify-content:space-between;gap:14px;flex-wrap:wrap}
.tabs{display:flex;flex-wrap:wrap;gap:4px;padding:4px;background:#e9eee8;border-radius:13px}
.tab{border:0;background:transparent;color:#3c5047;font:500 14px/1 inherit;padding:9px 15px;border-radius:9px;cursor:pointer;transition:background-color .15s ease,color .15s ease,box-shadow .15s ease,transform .1s ease}
.tab:hover:not(:disabled):not(.active){background:#f7faf7;color:var(--ink)}
.tab:active:not(:disabled){transform:translateY(1px)}
.tab:focus-visible{outline:2px solid #7fb6a0;outline-offset:2px}
.tab.active{background:#fff;color:var(--brand);font-weight:700;box-shadow:0 1px 3px rgba(25,58,49,.18);cursor:default}
.tab:disabled{opacity:.55;cursor:not-allowed}
.who{display:flex;align-items:center;gap:10px;color:var(--ink-2);font-size:14px}
.logout{border:1px solid #d2dbd2;background:#fff;color:var(--ink-2);border-radius:9px;padding:7px 13px;font:500 13px/1.2 inherit;cursor:pointer;transition:background-color .15s ease,border-color .15s ease,color .15s ease,transform .1s ease}
.logout:hover:not(:disabled){background:#f4f8f4;color:var(--danger);border-color:#e2c9c3}
.logout:active:not(:disabled){transform:translateY(1px)}
.logout:disabled{opacity:.55;cursor:not-allowed}
.page-head{margin:22px 0 14px}
.page-head h2{margin:0 0 4px;font-size:22px;letter-spacing:.4px}
.page-head p{margin:0;color:var(--muted);font-size:13.5px}
.alert{color:var(--danger);background:#fdeeea;border:1px solid #efc3b8;border-radius:10px;padding:9px 14px;font-size:13.5px;margin:12px 0}
.line{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.line,.empty{margin:14px 0}
.panel{background:#fff;border:1px solid #e6ebe4;border-radius:16px;padding:20px 22px;overflow:auto;box-shadow:0 1px 2px rgba(25,58,49,.05)}
.card{padding:20px 22px;margin-bottom:18px;border-radius:16px;background:#fff;border:1px solid #e6ebe4;box-shadow:0 1px 2px rgba(25,58,49,.05)}
.card h3{margin:6px 0 12px;font-size:16px}
.card h4{margin:12px 0 6px;font-size:14px}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:10px 18px}
.grid label{margin:6px 0;font-size:13px;color:var(--ink-2)}
.grid input,.grid select,textarea{display:block;width:100%;margin-top:4px;padding:8px 10px;border:1px solid #d5ddd4;border-radius:8px;font:14px/1.5 inherit;background:#fbfcf9;color:inherit}
input:focus-visible,select:focus-visible,textarea:focus-visible{outline:2px solid #7fb6a0;outline-offset:1px;border-color:#7fb6a0}
table{width:100%;border-collapse:collapse;text-align:left;min-width:540px}
th{font-size:12.5px;font-weight:600;color:var(--muted);white-space:nowrap}
td,th{padding:10px 8px;border-bottom:1px solid var(--line-soft);overflow-wrap:anywhere;font-size:14px;vertical-align:top}
.empty{color:#806446}
.active{color:#176d48;background:#e5f3e6;padding:4px 10px;border-radius:15px}
.warn{color:var(--danger)}
.cols{display:grid;grid-template-columns:1fr 1fr;gap:16px}
pre{background:#f4f7f2;border-radius:10px;padding:12px;overflow:auto;max-height:320px;font-size:12px;line-height:1.5}
tr.picked{background:#eef6ef}
.resolve{border-top:1px dashed var(--line);padding-top:10px}
small{color:var(--muted)}
.overlay{position:fixed;inset:0;background:rgba(13,38,29,.45);display:grid;place-items:center;z-index:70;padding:20px}
.overlay section{border-radius:18px;max-width:460px;width:100%;padding:24px;background:#fff;box-shadow:0 24px 60px rgba(13,38,29,.28);overflow-wrap:anywhere}
.overlay section h3{margin:0 0 10px;font-size:17px}
.overlay section .line{justify-content:flex-end;margin-top:18px}
.el-button{transition:transform .1s ease,box-shadow .16s ease,background-color .16s ease,border-color .16s ease,color .16s ease,opacity .16s ease}
.el-button:not(.is-disabled):active{transform:translateY(1px) scale(.98)}
.el-button:not(.is-disabled):hover{box-shadow:0 2px 8px rgba(25,87,68,.14)}
.el-button:focus-visible{outline:2px solid #7fb6a0;outline-offset:2px}
.el-button.is-disabled{opacity:.5}
.el-button.is-loading{cursor:progress}
@media(max-width:760px){main.entry{display:block;margin-top:4vh}.brand{display:none}.page-head{margin-top:16px}.cols{grid-template-columns:1fr}.topnav{align-items:flex-start;flex-direction:column}.who{width:100%;justify-content:flex-end}}
</style>
