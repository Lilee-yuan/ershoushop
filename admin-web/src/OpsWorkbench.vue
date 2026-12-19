<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import 'element-plus/es/components/button/style/css'

const props = defineProps<{ token: string }>()

type AdminBanner = {
  id: string; tag: string; title: string; subtitle: string; cta: string; tone: string
  linkUrl: string; tab: boolean; sort: number; enabled: boolean
  createdAt?: string | null; updatedAt?: string | null
}
type AdminNotice = { id: string; content: string; sort: number; enabled: boolean; createdAt?: string | null; updatedAt?: string | null }
type AdminKeyword = { id: string; keyword: string; sort: number; enabled: boolean; createdAt?: string | null; updatedAt?: string | null }
type OpsContent = { banners: AdminBanner[]; notices: AdminNotice[]; hotKeywords: AdminKeyword[] }
type BannerForm = {
  id: string; tag: string; title: string; subtitle: string; cta: string; tone: string
  linkUrl: string; tab: boolean; sort: number; enabled: boolean
}
type NoticeForm = { id: string; content: string; sort: number; enabled: boolean }
type KeywordForm = { id: string; keyword: string; sort: number; enabled: boolean }
type DeleteState = { kind: 'banner' | 'notice' | 'keyword'; id: string; label: string }

const TONES = [
  { value: 'b-green', label: '品牌绿' },
  { value: 'b-clay', label: '陶土橙' },
  { value: 'b-ink', label: '墨蓝' }
]
const TAB_PAGES = ['/pages/index', '/pages/category', '/pages/mine']

const busy = ref(false)
const busyKey = ref('')
const error = ref('')
const notice = ref('')
let toastTimer: number | undefined
watch([error, notice], ([err, ok]) => {
  if (toastTimer) window.clearTimeout(toastTimer)
  if (err || ok) toastTimer = window.setTimeout(() => { error.value = ''; notice.value = '' }, err ? 12000 : 7000)
})

const section = ref<'banners' | 'notices' | 'keywords'>('banners')
const data = ref<OpsContent>({ banners: [], notices: [], hotKeywords: [] })
const loaded = ref(false)
const sectionTabs = computed(() => [
  { key: 'banners' as const, label: '首页 Banner', count: data.value.banners.length },
  { key: 'notices' as const, label: '公告栏', count: data.value.notices.length },
  { key: 'keywords' as const, label: '热门搜索词', count: data.value.hotKeywords.length }
])

const bannerForm = ref<BannerForm | null>(null)
const noticeForm = ref<NoticeForm | null>(null)
const keywordForm = ref<KeywordForm | null>(null)
const deleteState = ref<DeleteState | null>(null)

async function api<T>(path: string, method = 'GET', body?: object): Promise<T> {
  const res = await fetch('/api/' + path, {
    method, signal: AbortSignal.timeout(30000),
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + props.token },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  if (!res.headers.get('content-type')?.includes('json')) throw new Error('后端未连接，请确认服务已启动')
  const result = await res.json()
  if (!res.ok || result.code !== 0) throw new Error(result.message || '请求失败')
  return result.data as T
}
async function run(fn: () => Promise<void>, key = '') {
  if (busy.value) return
  busy.value = true
  busyKey.value = key
  error.value = ''
  notice.value = ''
  try {
    await fn()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '操作失败，请稍后重试'
  } finally {
    busy.value = false
    busyKey.value = ''
  }
}
function timeText(v?: string | null) {
  if (!v) return '—'
  return String(v).replace('T', ' ').slice(0, 16)
}
function toneText(tone: string) {
  return TONES.find(t => t.value === tone)?.label || tone
}

async function loadData() {
  const res = await api<OpsContent>('admin/ops/content')
  data.value = {
    banners: res.banners || [],
    notices: res.notices || [],
    hotKeywords: res.hotKeywords || []
  }
  loaded.value = true
}
function refresh() {
  run(async () => {
    await loadData()
    notice.value = '运营配置已刷新'
  }, 'refresh')
}

// ---------- Banner ----------
function startCreateBanner() {
  bannerForm.value = {
    id: '', tag: '', title: '', subtitle: '', cta: '去逛逛', tone: 'b-green',
    linkUrl: '/pages/category', tab: false, sort: (data.value.banners.reduce((m, b) => Math.max(m, b.sort || 0), 0) + 10), enabled: true
  }
}
function editBanner(b: AdminBanner) {
  bannerForm.value = {
    id: b.id, tag: b.tag, title: b.title, subtitle: b.subtitle || '', cta: b.cta, tone: b.tone,
    linkUrl: b.linkUrl || '', tab: !!b.tab, sort: b.sort, enabled: b.enabled
  }
}
function saveBanner() {
  const f = bannerForm.value
  if (!f) return
  run(async () => {
    const body = {
      tag: f.tag.trim(), title: f.title.trim(), subtitle: f.subtitle.trim(), cta: f.cta.trim(),
      tone: f.tone, linkUrl: f.linkUrl.trim(), tab: !!f.tab, sort: Number(f.sort) || 0, enabled: !!f.enabled
    }
    if (!body.tag || !body.title || !body.cta) throw new Error('请填写标签、主标题与行动文案')
    if (body.linkUrl && !body.linkUrl.startsWith('/pages/')) throw new Error('跳转路径需为小程序站内页面（以 /pages/ 开头）')
    if (body.linkUrl.includes('..') || /\s/.test(body.linkUrl)) throw new Error('跳转路径不能包含空白或 ..')
    if (body.tab && !TAB_PAGES.includes(body.linkUrl)) throw new Error('底部 Tab 跳转仅支持 /pages/index、/pages/category、/pages/mine')
    if (body.sort < 0 || body.sort > 9999) throw new Error('排序值需在 0~9999 之间')
    if (f.id) await api('admin/ops/banners/' + f.id, 'PUT', body)
    else await api('admin/ops/banners', 'POST', body)
    bannerForm.value = null
    await loadData()
    notice.value = f.id ? 'Banner 已更新，小程序重新进入首页即可看到（本地缓存最多 1 分钟）' : 'Banner 已新增，小程序重新进入首页即可看到（本地缓存最多 1 分钟）'
  }, 'save-banner')
}
function toggleBanner(b: AdminBanner) {
  run(async () => {
    await api('admin/ops/banners/' + b.id, 'PUT', {
      tag: b.tag, title: b.title, subtitle: b.subtitle || '', cta: b.cta, tone: b.tone,
      linkUrl: b.linkUrl || '', tab: !!b.tab, sort: b.sort, enabled: !b.enabled
    })
    await loadData()
    notice.value = `Banner「${b.title}」已${b.enabled ? '停用' : '启用'}`
  }, 'toggle-banner-' + b.id)
}

// ---------- 公告 ----------
function startCreateNotice() {
  noticeForm.value = { id: '', content: '', sort: data.value.notices.reduce((m, n) => Math.max(m, n.sort || 0), 0) + 10, enabled: true }
}
function editNotice(n: AdminNotice) {
  noticeForm.value = { id: n.id, content: n.content, sort: n.sort, enabled: n.enabled }
}
function saveNotice() {
  const f = noticeForm.value
  if (!f) return
  run(async () => {
    const content = f.content.trim()
    if (!content) throw new Error('请填写公告内容')
    if (content.length > 200) throw new Error('公告内容最多 200 个字')
    const sort = Number(f.sort) || 0
    if (sort < 0 || sort > 9999) throw new Error('排序值需在 0~9999 之间')
    const body = { content, sort, enabled: !!f.enabled }
    if (f.id) await api('admin/ops/notices/' + f.id, 'PUT', body)
    else await api('admin/ops/notices', 'POST', body)
    noticeForm.value = null
    await loadData()
    notice.value = f.id ? '公告已更新' : '公告已新增'
  }, 'save-notice')
}
function toggleNotice(n: AdminNotice) {
  run(async () => {
    await api('admin/ops/notices/' + n.id, 'PUT', { content: n.content, sort: n.sort, enabled: !n.enabled })
    await loadData()
    notice.value = `公告已${n.enabled ? '停用' : '启用'}`
  }, 'toggle-notice-' + n.id)
}

// ---------- 热搜词 ----------
function startCreateKeyword() {
  keywordForm.value = { id: '', keyword: '', sort: data.value.hotKeywords.reduce((m, k) => Math.max(m, k.sort || 0), 0) + 10, enabled: true }
}
function editKeyword(k: AdminKeyword) {
  keywordForm.value = { id: k.id, keyword: k.keyword, sort: k.sort, enabled: k.enabled }
}
function saveKeyword() {
  const f = keywordForm.value
  if (!f) return
  run(async () => {
    const keyword = f.keyword.trim()
    if (!keyword) throw new Error('请填写热搜词')
    if (keyword.length > 40) throw new Error('热搜词最多 40 个字')
    const sort = Number(f.sort) || 0
    if (sort < 0 || sort > 9999) throw new Error('排序值需在 0~9999 之间')
    const body = { keyword, sort, enabled: !!f.enabled }
    if (f.id) await api('admin/ops/hot-keywords/' + f.id, 'PUT', body)
    else await api('admin/ops/hot-keywords', 'POST', body)
    keywordForm.value = null
    await loadData()
    notice.value = f.id ? '热搜词已更新' : '热搜词已新增'
  }, 'save-keyword')
}
function toggleKeyword(k: AdminKeyword) {
  run(async () => {
    await api('admin/ops/hot-keywords/' + k.id, 'PUT', { keyword: k.keyword, sort: k.sort, enabled: !k.enabled })
    await loadData()
    notice.value = `热搜词「${k.keyword}」已${k.enabled ? '停用' : '启用'}`
  }, 'toggle-keyword-' + k.id)
}

// ---------- 删除确认 ----------
function askDelete(kind: DeleteState['kind'], id: string, label: string) {
  deleteState.value = { kind, id, label }
}
function confirmDelete() {
  const d = deleteState.value
  if (!d) return
  const path = d.kind === 'banner' ? 'banners' : d.kind === 'notice' ? 'notices' : 'hot-keywords'
  run(async () => {
    await api('admin/ops/' + path + '/' + d.id, 'DELETE')
    deleteState.value = null
    await loadData()
    notice.value = '已删除'
  }, 'delete')
}

onMounted(() => {
  run(loadData, 'init')
})
</script>

<template>
  <div v-if="error || notice" class="ops-toast" :class="{ err: !!error }" role="status" aria-live="polite">
    <span>{{ error || notice }}</span>
    <button type="button" aria-label="关闭提示" @click="error = ''; notice = ''">×</button>
  </div>

  <section class="panel card">
    <div class="line">
      <div class="ops-tabs">
        <ElButton
          v-for="t in sectionTabs" :key="t.key" size="small"
          :type="section === t.key ? 'primary' : ''" :disabled="busy"
          @click="section = t.key; bannerForm = null; noticeForm = null; keywordForm = null"
        >{{ t.label }}（{{ t.count }}）</ElButton>
      </div>
      <div class="ops-actions">
        <span class="muted">保存后立即生效；小程序端有最多约 1 分钟的本地缓存，重新进入首页或搜索页即可看到最新内容。</span>
        <ElButton size="small" :loading="busyKey === 'refresh'" :disabled="busy" @click="refresh">刷新</ElButton>
      </div>
    </div>
  </section>

  <!-- Banner -->
  <template v-if="section === 'banners'">
    <section v-if="bannerForm" class="panel card">
      <h3>{{ bannerForm.id ? '编辑 Banner #' + bannerForm.id : '新增首页 Banner' }}</h3>
      <div class="ops-grid">
        <label>标签（角标小字）
          <input v-model="bannerForm.tag" class="ops-input" maxlength="40" :disabled="busy" placeholder="例如：有偿回收" />
        </label>
        <label>主标题
          <input v-model="bannerForm.title" class="ops-input" maxlength="80" :disabled="busy" placeholder="例如：旧书旧衣 上门回收" />
        </label>
        <label>副标题
          <input v-model="bannerForm.subtitle" class="ops-input" maxlength="160" :disabled="busy" placeholder="例如：质检后估价 · 确认即结算" />
        </label>
        <label>行动文案
          <input v-model="bannerForm.cta" class="ops-input" maxlength="40" :disabled="busy" placeholder="例如：立即估价" />
        </label>
        <label>配色
          <select v-model="bannerForm.tone" class="ops-input" :disabled="busy">
            <option v-for="t in TONES" :key="t.value" :value="t.value">{{ t.label }}（{{ t.value }}）</option>
          </select>
        </label>
        <label>排序（越小越靠前）
          <input v-model.number="bannerForm.sort" class="ops-input" type="number" min="0" max="9999" :disabled="busy" />
        </label>
        <label class="ops-span">跳转路径
          <input v-model="bannerForm.linkUrl" class="ops-input" maxlength="200" :disabled="busy" placeholder="/pages/category" />
          <small>站内页面，可带参数，例如 /pages/category、/pages/recycle/create、/pages/search?keyword=旧书、/pages/goods/detail?id=12；留空则仅展示不跳转。</small>
        </label>
      </div>
      <div class="ops-checks">
        <label class="ops-check"><input v-model="bannerForm.tab" type="checkbox" :disabled="busy" /> 底部 Tab 页面（switchTab，仅支持 /pages/index、/pages/category、/pages/mine，不能带参数）</label>
        <label class="ops-check"><input v-model="bannerForm.enabled" type="checkbox" :disabled="busy" /> 启用（小程序首页展示）</label>
      </div>
      <div class="ops-footer">
        <ElButton :disabled="busy" @click="bannerForm = null">取消</ElButton>
        <ElButton color="#195744" :loading="busyKey === 'save-banner'" :disabled="busy" @click="saveBanner">保存</ElButton>
      </div>
    </section>

    <section class="panel card">
      <div class="line">
        <div>
          <h3>首页 Banner</h3>
          <p class="muted">轮播展示在小程序首页顶部；停用的 Banner 不会下发。建议保持 2~5 条启用。</p>
        </div>
        <ElButton color="#195744" :disabled="busy" @click="startCreateBanner">＋ 新增 Banner</ElButton>
      </div>
      <div class="table-wrap">
      <table>
        <thead>
          <tr><th>排序</th><th>标签 / 标题 / 副标题</th><th>行动文案</th><th>配色</th><th>跳转</th><th>状态</th><th>更新时间</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="b in data.banners" :key="b.id">
            <td>{{ b.sort }}</td>
            <td><div class="muted">{{ b.tag }}</div><b>{{ b.title }}</b><div class="muted">{{ b.subtitle || '—' }}</div></td>
            <td>{{ b.cta }}</td>
            <td><span class="tone-dot" :class="b.tone"></span><span class="tone-name">{{ toneText(b.tone) }}</span></td>
            <td>
              <template v-if="b.linkUrl"><code>{{ b.linkUrl }}</code><div v-if="b.tab" class="muted">Tab 切换</div></template>
              <span v-else class="muted">不跳转</span>
            </td>
            <td><span class="badge" :class="b.enabled ? 'on' : 'off'">{{ b.enabled ? '启用' : '停用' }}</span></td>
            <td class="muted">{{ timeText(b.updatedAt || b.createdAt) }}</td>
            <td class="ops-row-actions">
              <ElButton size="small" :disabled="busy" @click="editBanner(b)">编辑</ElButton>
              <ElButton size="small" :loading="busyKey === 'toggle-banner-' + b.id" :disabled="busy" @click="toggleBanner(b)">{{ b.enabled ? '停用' : '启用' }}</ElButton>
              <ElButton size="small" type="danger" plain :disabled="busy" @click="askDelete('banner', b.id, b.title)">删除</ElButton>
            </td>
          </tr>
        </tbody>
      </table>
      </div>
      <div v-if="loaded && !data.banners.length && !busy" class="empty">暂无 Banner，点击「新增 Banner」创建</div>
    </section>
  </template>

  <!-- 公告 -->
  <template v-else-if="section === 'notices'">
    <section v-if="noticeForm" class="panel card">
      <h3>{{ noticeForm.id ? '编辑公告 #' + noticeForm.id : '新增公告' }}</h3>
      <div class="ops-grid">
        <label class="ops-span">公告内容
          <textarea v-model="noticeForm.content" class="ops-input" rows="2" maxlength="200" :disabled="busy" placeholder="例如：旧书旧衣有偿回收，质检后估价结算；下单后请在 30 分钟内完成支付。"></textarea>
          <small>{{ noticeForm.content.length }}/200 字；多条启用公告会在首页轮播展示。</small>
        </label>
        <label>排序（越小越靠前）
          <input v-model.number="noticeForm.sort" class="ops-input" type="number" min="0" max="9999" :disabled="busy" />
        </label>
      </div>
      <div class="ops-checks">
        <label class="ops-check"><input v-model="noticeForm.enabled" type="checkbox" :disabled="busy" /> 启用（小程序首页展示）</label>
      </div>
      <div class="ops-footer">
        <ElButton :disabled="busy" @click="noticeForm = null">取消</ElButton>
        <ElButton color="#195744" :loading="busyKey === 'save-notice'" :disabled="busy" @click="saveNotice">保存</ElButton>
      </div>
    </section>

    <section class="panel card">
      <div class="line">
        <div>
          <h3>首页公告栏</h3>
          <p class="muted">展示在小程序首页搜索框下方；多条启用公告自动纵向轮播。</p>
        </div>
        <ElButton color="#195744" :disabled="busy" @click="startCreateNotice">＋ 新增公告</ElButton>
      </div>
      <div class="table-wrap">
      <table>
        <thead>
          <tr><th>排序</th><th>公告内容</th><th>状态</th><th>更新时间</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="n in data.notices" :key="n.id">
            <td>{{ n.sort }}</td>
            <td>{{ n.content }}</td>
            <td><span class="badge" :class="n.enabled ? 'on' : 'off'">{{ n.enabled ? '启用' : '停用' }}</span></td>
            <td class="muted">{{ timeText(n.updatedAt || n.createdAt) }}</td>
            <td class="ops-row-actions">
              <ElButton size="small" :disabled="busy" @click="editNotice(n)">编辑</ElButton>
              <ElButton size="small" :loading="busyKey === 'toggle-notice-' + n.id" :disabled="busy" @click="toggleNotice(n)">{{ n.enabled ? '停用' : '启用' }}</ElButton>
              <ElButton size="small" type="danger" plain :disabled="busy" @click="askDelete('notice', n.id, n.content.slice(0, 20))">删除</ElButton>
            </td>
          </tr>
        </tbody>
      </table>
      </div>
      <div v-if="loaded && !data.notices.length && !busy" class="empty">暂无公告，点击「新增公告」创建</div>
    </section>
  </template>

  <!-- 热搜词 -->
  <template v-else>
    <section v-if="keywordForm" class="panel card">
      <h3>{{ keywordForm.id ? '编辑热搜词 #' + keywordForm.id : '新增热搜词' }}</h3>
      <div class="ops-grid">
        <label>热搜词
          <input v-model="keywordForm.keyword" class="ops-input" maxlength="40" :disabled="busy" placeholder="例如：旧书" />
        </label>
        <label>排序（越小越靠前）
          <input v-model.number="keywordForm.sort" class="ops-input" type="number" min="0" max="9999" :disabled="busy" />
        </label>
      </div>
      <div class="ops-checks">
        <label class="ops-check"><input v-model="keywordForm.enabled" type="checkbox" :disabled="busy" /> 启用（小程序搜索页展示）</label>
      </div>
      <div class="ops-footer">
        <ElButton :disabled="busy" @click="keywordForm = null">取消</ElButton>
        <ElButton color="#195744" :loading="busyKey === 'save-keyword'" :disabled="busy" @click="saveKeyword">保存</ElButton>
      </div>
    </section>

    <section class="panel card">
      <div class="line">
        <div>
          <h3>热门搜索词</h3>
          <p class="muted">展示在小程序搜索页「热门搜索」，点击后直接按该关键词搜索；热搜词不能重复。</p>
        </div>
        <ElButton color="#195744" :disabled="busy" @click="startCreateKeyword">＋ 新增热搜词</ElButton>
      </div>
      <div class="table-wrap">
      <table>
        <thead>
          <tr><th>排序</th><th>热搜词</th><th>状态</th><th>更新时间</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="k in data.hotKeywords" :key="k.id">
            <td>{{ k.sort }}</td>
            <td><b>{{ k.keyword }}</b></td>
            <td><span class="badge" :class="k.enabled ? 'on' : 'off'">{{ k.enabled ? '启用' : '停用' }}</span></td>
            <td class="muted">{{ timeText(k.updatedAt || k.createdAt) }}</td>
            <td class="ops-row-actions">
              <ElButton size="small" :disabled="busy" @click="editKeyword(k)">编辑</ElButton>
              <ElButton size="small" :loading="busyKey === 'toggle-keyword-' + k.id" :disabled="busy" @click="toggleKeyword(k)">{{ k.enabled ? '停用' : '启用' }}</ElButton>
              <ElButton size="small" type="danger" plain :disabled="busy" @click="askDelete('keyword', k.id, k.keyword)">删除</ElButton>
            </td>
          </tr>
        </tbody>
      </table>
      </div>
      <div v-if="loaded && !data.hotKeywords.length && !busy" class="empty">暂无热搜词，点击「新增热搜词」创建</div>
    </section>
  </template>

  <div v-if="deleteState" class="ops-overlay" role="dialog" aria-modal="true" @click.self="deleteState = null">
    <section>
      <h3>确认删除？</h3>
      <p class="ops-confirm-body">将删除「{{ deleteState.label }}」，删除后不可恢复；如只想暂时下线，可改用「停用」。</p>
      <div class="line">
        <ElButton :disabled="busy" @click="deleteState = null">取消</ElButton>
        <ElButton color="#a33322" :loading="busyKey === 'delete'" :disabled="busy" @click="confirmDelete">确认删除</ElButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.ops-toast {
  position: fixed; top: 18px; right: 22px; z-index: 60; max-width: min(540px, calc(100vw - 44px));
  display: flex; align-items: flex-start; gap: 12px; padding: 12px 14px 12px 16px;
  background: #e5f3e6; color: #14533d; border: 1px solid #bfdcc7; border-radius: 12px;
  box-shadow: 0 10px 28px rgba(18, 52, 38, .16); font-size: 13.5px; line-height: 1.5;
}
.ops-toast.err { background: #fbe9e4; color: #8f2a18; border-color: #efbfb4; }
.ops-toast button { flex: none; border: 0; background: transparent; color: inherit; font-size: 18px; line-height: 1; cursor: pointer; padding: 0 2px; opacity: .7; }
.ops-toast button:hover { opacity: 1; }
.panel { border-radius: 16px; padding: 14px 20px; background: #fff; }
.table-wrap { overflow-x: auto; }
.card { padding: 18px 22px; margin-bottom: 18px; border-radius: 16px; }
.card h3 { margin: 6px 0 8px; font-size: 16px; }
.line { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin: 10px 0; }
.ops-tabs { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.ops-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.ops-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 10px 18px; }
.ops-grid label { margin: 6px 0; font-size: 13px; color: #44554c; }
.ops-span { grid-column: 1 / -1; }
.ops-input {
  display: block; width: 100%; margin-top: 4px; padding: 8px 10px; box-sizing: border-box;
  border: 1px solid #d5ddd4; border-radius: 8px; font: 14px/1.5 inherit; background: #fbfcf9; color: inherit;
  transition: border-color .15s, box-shadow .15s;
}
textarea.ops-input { resize: vertical; min-height: 64px; }
.ops-input:focus { outline: none; border-color: #2f6f57; box-shadow: 0 0 0 3px rgba(47, 111, 87, .14); }
.ops-input:disabled { background: #f1f3ef; color: #8b958e; }
.ops-grid small { display: block; margin-top: 4px; color: #68786f; font-size: 12px; line-height: 1.5; }
.ops-checks { display: flex; align-items: center; gap: 8px 22px; flex-wrap: wrap; margin: 10px 0 4px; }
.ops-check { display: inline-flex; align-items: start; gap: 6px; font-size: 13px; color: #44554c; }
.ops-check input { margin-top: 3px; }
.ops-footer { display: flex; justify-content: flex-end; gap: 10px; margin-top: 14px; padding-top: 12px; border-top: 1px dashed #dce3da; }
table { width: 100%; border-collapse: collapse; text-align: left; min-width: 720px; }
td, th { padding: 10px 8px; border-bottom: 1px solid #eef0ec; overflow-wrap: anywhere; font-size: 13.5px; vertical-align: top; }
th { font-size: 12.5px; color: #68786f; font-weight: 600; white-space: nowrap; }
.muted { color: #68786f; font-size: 12.5px; overflow-wrap: anywhere; }
.empty { color: #806446; margin: 14px 0; }
.badge { display: inline-block; padding: 2px 9px; border-radius: 12px; font-size: 12px; white-space: nowrap; }
.badge.on { background: #e5f3e6; color: #176d48; }
.badge.off { background: #eef1ec; color: #68786f; }
.tone-dot { display: inline-block; width: 10px; height: 10px; border-radius: 50%; margin-right: 6px; vertical-align: -1px; }
.tone-dot.b-green { background: #2f5b4e; }
.tone-dot.b-clay { background: #c98a5e; }
.tone-dot.b-ink { background: #3d4a5c; }
.tone-name { white-space: nowrap; }
code { font: 12.5px/1.5 ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; background: #f4f7f2; padding: 1px 5px; border-radius: 5px; }
.ops-row-actions { display: flex; gap: 6px; flex-wrap: wrap; }
.ops-overlay { position: fixed; inset: 0; background: rgba(13, 38, 29, .45); display: grid; place-items: center; z-index: 70; padding: 20px; }
.ops-overlay section { border-radius: 18px; max-width: 460px; width: 100%; padding: 24px; background: #fff; box-shadow: 0 24px 60px rgba(13, 38, 29, .28); overflow-wrap: anywhere; }
.ops-overlay h3 { margin: 0 0 10px; font-size: 17px; }
.ops-confirm-body { margin: 0 0 12px; font-size: 13.5px; line-height: 1.65; color: #44554c; }
.ops-overlay .line { justify-content: flex-end; margin-top: 16px; }
@media (max-width: 960px) {
  .card { padding: 16px 14px; }
  td, th { padding: 8px 5px; font-size: 13px; }
  td code { overflow-wrap: anywhere; word-break: break-all; }
  .ops-row-actions { gap: 4px; }
}
</style>
