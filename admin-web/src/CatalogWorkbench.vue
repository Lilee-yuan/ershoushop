<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import 'element-plus/es/components/button/style/css'

const props = defineProps<{ token: string }>()

type ProductRow = {
  id: number; productCode: string; productType: 'BOOK' | 'CLOTHING'; title: string; mainImage?: string | null
  categoryName?: string | null; displayPrice?: number | string | null; marketPrice?: number | string | null
  stockQty: number; status: string; source?: string | null; inboundStatus?: string | null
  clothingStatus?: string | null; pendingReviewCount: number; publishedAt?: string | null; createdAt?: string | null
}
type ProductPage = { items: ProductRow[]; total: number; page: number; size: number }
type SkuRow = { skuId: number; isbn: string; grade: string; salePrice: number | string; stockQty: number; lockedQty: number }
type ProductDetail = {
  id: number; productCode: string; productType: 'BOOK' | 'CLOTHING'; title: string; subTitle?: string | null
  description?: string | null; categoryId: number | null; categoryName?: string | null; mainImage?: string | null
  salePrice?: number | string | null; marketPrice?: number | string | null; stockMode?: string; status: string
  source?: string | null; inboundStatus?: string | null; stockTotal: number
  content: {
    version: number; hasPending: boolean; pendingTitle?: string | null; pendingDesc?: string | null
    pendingApproved: boolean; publishedVersion?: number | null; latestReviewId?: number | null
  }
  book?: { isbn?: string | null; author?: string | null; publisher?: string | null; masterStatus?: string | null; skus: SkuRow[] } | null
  clothing?: {
    itemCode: string; kind?: string | null; brand?: string | null; color?: string | null; material?: string | null
    size?: string | null; grade?: string | null; flawDesc?: string | null; status?: string | null
  } | null
  recycle?: { recycleOrderId: number; orderNo: string; actualGrade?: string | null; dealPrice?: number | string | null; flawDesc?: string | null } | null
  issues: string[]; canPublish: boolean; canPublishRevision: boolean; canTakeOffShelf: boolean
}
type CategoryChild = { id: number; name: string; type?: string | null; productCount: number; parentId?: number }
type CategoryNode = { id: number; name: string; type?: string | null; productCount: number; children: CategoryChild[] }
type FormState = {
  title: string; subTitle: string; description: string; categoryId: number | null; mainImage: string
  salePrice: string; marketPrice: string; skus: { skuId: number; salePrice: string }[]
  clothingKind: string; clothingBrand: string; clothingColor: string; clothingMaterial: string
  clothingSize: string; clothingGrade: string; clothingFlawDesc: string
}
type StockDraft = { delta: string; reason: string }

const statusTabs = [
  { key: 'DRAFT', label: '待上架' },
  { key: 'ON_SALE', label: '在售' },
  { key: 'OFF_SHELF', label: '已下架' },
  { key: 'ALL', label: '全部' }
]
const statusLabel: Record<string, string> = { DRAFT: '待上架', ON_SALE: '在售', OFF_SHELF: '已下架' }
const gradeLabel: Record<string, string> = { NEW: '全新', LIKE_NEW: '几乎全新', GOOD: '品相良好', ACCEPTABLE: '可接受' }
const clothingStatusLabel: Record<string, string> = {
  PENDING: '未入库', IN_STOCK: '在库', LOCKED: '订单锁定', SOLD: '已售出', QUARANTINED: '隔离'
}

const busy = ref(false)
const busyKey = ref('')
const error = ref('')
const notice = ref('')
let toastTimer: number | undefined
watch([error, notice], ([err, ok]) => {
  if (toastTimer) window.clearTimeout(toastTimer)
  if (err || ok) toastTimer = window.setTimeout(() => { error.value = ''; notice.value = '' }, err ? 12000 : 7000)
})

const filters = ref<{ status: string; type: string; categoryId: number | ''; keyword: string }>({
  status: 'DRAFT', type: 'ALL', categoryId: '', keyword: ''
})
const page = ref(1)
const pageSize = 12
const total = ref(0)
const rows = ref<ProductRow[]>([])
const categories = ref<CategoryNode[]>([])
const showCategories = ref(false)
const newCategoryNames = ref<Record<number, string>>({})
const renamingId = ref<number | null>(null)
const renameName = ref('')
const deletingId = ref<number | null>(null)

const selectedId = ref<number | null>(null)
const detail = ref<ProductDetail | null>(null)
const detailRef = ref<HTMLElement | null>(null)
const form = ref<FormState>(emptyForm())
const savedSnapshot = ref('')
const stockDrafts = ref<Record<number, StockDraft>>({})
const uploading = ref(false)
const confirmOff = ref(false)

function emptyForm(): FormState {
  return {
    title: '', subTitle: '', description: '', categoryId: null, mainImage: '', salePrice: '', marketPrice: '', skus: [],
    clothingKind: '', clothingBrand: '', clothingColor: '', clothingMaterial: '', clothingSize: '', clothingGrade: '', clothingFlawDesc: ''
  }
}
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const descLen = computed(() => form.value.description.trim().length)
// 早期直接上架的商品（内容版本 v0）可能没有填写 150～250 字描述，此时不能提示“商品资料齐全”。
const descMissing = computed(() => {
  const d = detail.value
  if (!d || d.content.version > 0) return false
  const len = effectiveDesc(d).trim().length
  return len < 150 || len > 250
})
const isDirty = computed(() => savedSnapshot.value !== '' && JSON.stringify(form.value) !== savedSnapshot.value)

const categoryFilterOptions = computed(() => {
  const out: { id: number; label: string }[] = []
  for (const root of categories.value) {
    out.push({ id: root.id, label: root.name + '（全部）' })
    for (const c of root.children) out.push({ id: c.id, label: root.name + ' / ' + c.name })
  }
  return out
})
const formCategoryOptions = computed(() => {
  const type = detail.value?.productType
  const out: { id: number; label: string }[] = []
  for (const root of categories.value) {
    if (type && root.type && root.type !== type) continue
    out.push({ id: root.id, label: root.name + '（大类，未细分）' })
    for (const c of root.children) out.push({ id: c.id, label: root.name + ' / ' + c.name })
  }
  return out
})

function money(v: unknown) {
  const n = Number(v ?? 0)
  return Number.isFinite(n) ? n.toFixed(2) : '0.00'
}
function moneyInput(v: unknown) {
  if (v === null || v === undefined || v === '') return ''
  const n = Number(v)
  return Number.isFinite(n) ? n.toFixed(2) : ''
}
function toNumber(text: string, label: string) {
  const n = Number(text)
  if (text.trim() === '' || !Number.isFinite(n)) throw new Error(`请填写有效的${label}`)
  return n
}
function thumb(url?: string | null, w = 240) {
  if (!url) return ''
  return url + (url.includes('?') ? '&' : '?') + 'w=' + w
}
function hideImg(e: Event) {
  const el = e.target as HTMLImageElement | null
  if (el) el.style.display = 'none'
}
function effectiveTitle(d: ProductDetail) {
  return d.content.pendingTitle != null ? d.content.pendingTitle : d.title
}
function effectiveDesc(d: ProductDetail) {
  return d.content.pendingDesc != null ? d.content.pendingDesc : (d.description || '')
}
function toForm(d: ProductDetail): FormState {
  return {
    title: effectiveTitle(d) || '',
    subTitle: d.subTitle || '',
    description: effectiveDesc(d),
    categoryId: d.categoryId ?? null,
    mainImage: d.mainImage || '',
    salePrice: moneyInput(d.salePrice),
    marketPrice: d.marketPrice == null ? '' : moneyInput(d.marketPrice),
    skus: d.book ? d.book.skus.map(s => ({ skuId: s.skuId, salePrice: moneyInput(s.salePrice) })) : [],
    clothingKind: d.clothing?.kind || '',
    clothingBrand: d.clothing?.brand || '',
    clothingColor: d.clothing?.color || '',
    clothingMaterial: d.clothing?.material || '',
    clothingSize: d.clothing?.size || '',
    clothingGrade: d.clothing?.grade || '',
    clothingFlawDesc: d.clothing?.flawDesc || ''
  }
}
function skuPriceEntry(skuId: number) {
  const found = form.value.skus.find(x => x.skuId === skuId)
  if (!found) throw new Error('SKU 不在当前表单中，请刷新后重试')
  return found
}
function applyDetail(d: ProductDetail) {
  detail.value = d
  form.value = toForm(d)
  savedSnapshot.value = JSON.stringify(form.value)
  const drafts: Record<number, StockDraft> = {}
  for (const s of d.book?.skus || []) drafts[s.skuId] = { delta: '', reason: '' }
  stockDrafts.value = drafts
  confirmOff.value = false
}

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
function buildQuery() {
  const params = new URLSearchParams()
  params.set('page', String(page.value))
  params.set('size', String(pageSize))
  if (filters.value.status) params.set('status', filters.value.status)
  if (filters.value.type && filters.value.type !== 'ALL') params.set('type', filters.value.type)
  if (filters.value.categoryId !== '' && filters.value.categoryId != null) {
    params.set('categoryId', String(filters.value.categoryId))
  }
  if (filters.value.keyword.trim()) params.set('keyword', filters.value.keyword.trim())
  return params.toString()
}
async function loadCategories() {
  categories.value = await api<CategoryNode[]>('admin/categories')
}
async function loadList() {
  const res = await api<ProductPage>('admin/products?' + buildQuery())
  rows.value = res.items
  total.value = res.total
}
function refreshAll() {
  run(async () => { await Promise.all([loadCategories(), loadList()]) })
}
function search() {
  page.value = 1
  run(loadList)
}
function changeStatus(key: string) {
  filters.value.status = key
  page.value = 1
  run(loadList)
}
function gotoPage(n: number) {
  if (n < 1 || n > totalPages.value) return
  page.value = n
  run(loadList)
}
function selectProduct(row: ProductRow) {
  run(async () => {
    selectedId.value = row.id
    const d = await api<ProductDetail>('admin/products/' + row.id)
    applyDetail(d)
    await nextTick()
    detailRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }, 'detail')
}
function refreshDetail() {
  const id = selectedId.value
  if (id == null) return
  run(async () => {
    applyDetail(await api<ProductDetail>('admin/products/' + id))
    await Promise.all([loadList(), loadCategories()])
  }, 'refresh')
}

async function onUpload(ev: Event) {
  const input = ev.target as HTMLInputElement
  const file = input.files && input.files[0]
  input.value = ''
  if (!file) return
  error.value = ''
  if (!file.type.startsWith('image/')) { error.value = '请选择图片文件（jpg/png/webp）'; return }
  if (file.size > 8 * 1024 * 1024) { error.value = '图片超过 8MB，请压缩后再上传'; return }
  uploading.value = true
  try {
    const fd = new FormData()
    fd.append('file', file)
    const res = await fetch('/api/file/upload', {
      method: 'POST', signal: AbortSignal.timeout(30000),
      headers: { Authorization: 'Bearer ' + props.token }, body: fd
    })
    if (!res.headers.get('content-type')?.includes('json')) throw new Error('后端未连接，请确认服务已启动')
    const result = await res.json()
    if (!res.ok || result.code !== 0) throw new Error(result.message || '图片上传失败')
    form.value.mainImage = String(result.data.url)
    notice.value = '主图已上传，请点击「保存资料」生效'
  } catch (e) {
    error.value = e instanceof Error ? e.message : '图片上传失败'
  } finally {
    uploading.value = false
  }
}

function buildSavePayload(d: ProductDetail) {
  const f = form.value
  const title = f.title.trim()
  if (!title) throw new Error('请填写商品标题')
  if (title.length > 30) throw new Error(`商品标题不能超过 30 字（当前 ${title.length} 字）`)
  if (f.categoryId == null) throw new Error('请选择商品分类')
  if (d.productType === 'CLOTHING' && !f.salePrice.trim()) throw new Error('请填写商品售价')
  const desc = f.description.trim()
  const contentChanged = title !== effectiveTitle(d).trim() || desc !== effectiveDesc(d).trim()
  if (contentChanged) {
    if (!desc) throw new Error('商品描述不能为空（需 150～250 字）')
    if (desc.length < 150 || desc.length > 250) throw new Error(`商品描述字数需在 150～250 之间（当前 ${desc.length} 字）`)
  }
  const clothing = d.productType === 'CLOTHING'
  return {
    title,
    subTitle: f.subTitle.trim() || null,
    description: desc,
    categoryId: f.categoryId,
    mainImage: f.mainImage.trim() || null,
    salePrice: clothing ? toNumber(f.salePrice, '商品售价') : null,
    marketPrice: f.marketPrice.trim() === '' ? null : toNumber(f.marketPrice, '划线价'),
    skus: d.productType === 'BOOK' ? f.skus.map(s => ({ skuId: s.skuId, salePrice: toNumber(s.salePrice, 'SKU 售价') })) : null,
    clothingKind: clothing ? f.clothingKind.trim() || null : null,
    clothingBrand: clothing ? f.clothingBrand.trim() || null : null,
    clothingColor: clothing ? f.clothingColor.trim() || null : null,
    clothingMaterial: clothing ? f.clothingMaterial.trim() || null : null,
    clothingSize: clothing ? f.clothingSize.trim() || null : null,
    clothingGrade: clothing ? f.clothingGrade || null : null,
    clothingFlawDesc: clothing ? f.clothingFlawDesc.trim() || null : null
  }
}

function doSave() {
  const d = detail.value
  if (!d) return
  run(async () => {
    const payload = buildSavePayload(d)
    const updated = await api<ProductDetail>('admin/products/' + d.id, 'PUT', payload)
    applyDetail(updated)
    await Promise.all([loadList(), loadCategories()])
    if (updated.content.hasPending && !updated.content.pendingApproved) {
      notice.value = '资料已保存；标题/描述修改待审核，请点击「审核通过」'
    } else if (updated.content.hasPending) {
      notice.value = '资料已保存；标题/描述已通过审核，上架或发布后生效'
    } else {
      notice.value = '资料已保存并生效'
    }
  }, 'save')
}

function doApprove() {
  const d = detail.value
  if (!d) return
  run(async () => {
    const res = await api<{ alreadyApproved: boolean; detail: ProductDetail }>('admin/products/' + d.id + '/approve', 'POST')
    applyDetail(res.detail)
    await Promise.all([loadList(), loadCategories()])
    const next = res.detail.status === 'DRAFT' ? '上架' : res.detail.status === 'OFF_SHELF' ? '重新上架' : '发布内容更新'
    notice.value = res.alreadyApproved
      ? '内容已通过审核'
      : `审核通过（内容版本 v${res.detail.content.version}），可点击「${next}」`
  }, 'approve')
}

function doPublish() {
  const d = detail.value
  if (!d) return
  run(async () => {
    if (isDirty.value) throw new Error('有未保存的修改，请先点击「保存资料」')
    const res = await api<{ action: string; detail: ProductDetail }>('admin/products/' + d.id + '/publish', 'POST')
    applyDetail(res.detail)
    await Promise.all([loadList(), loadCategories()])
    if (res.action === 'PUBLISHED') notice.value = '已上架，小程序商城现在可以看到该商品'
    else if (res.action === 'RESHELVED') notice.value = '已重新上架，小程序商城恢复展示'
    else if (res.action === 'CONTENT_REVISED') notice.value = '内容修订已发布生效'
    else notice.value = '操作成功'
  }, 'publish')
}

function doOffShelf() {
  const d = detail.value
  if (!d) return
  run(async () => {
    if (isDirty.value) throw new Error('有未保存的修改，请先点击「保存资料」')
    const updated = await api<ProductDetail>('admin/products/' + d.id + '/off-shelf', 'POST')
    applyDetail(updated)
    await loadList()
    notice.value = '已下架，小程序商城不再展示该商品；可随时重新上架'
  }, 'off')
}

function doAdjustStock(skuId: number) {
  const d = detail.value
  if (!d) return
  run(async () => {
    const draft = stockDrafts.value[skuId] || { delta: '', reason: '' }
    const delta = Number(draft.delta)
    if (!draft.delta.trim() || !Number.isInteger(delta)) {
      throw new Error('请输入整数调整数量：补录用正数（如 2），报损用负数（如 -1）')
    }
    if (delta === 0) throw new Error('调整数量不能为 0')
    const reason = draft.reason.trim()
    if (!reason) throw new Error('请填写调整原因（如：盘点补录、破损下架）')
    const before = d.book?.skus.find(s => s.skuId === skuId)?.stockQty ?? 0
    const updated = await api<ProductDetail>('admin/products/' + d.id + '/stock-adjust', 'POST', { skuId, delta, reason })
    detail.value = updated
    stockDrafts.value[skuId] = { delta: '', reason: '' }
    await loadList()
    const after = updated.book?.skus.find(s => s.skuId === skuId)?.stockQty ?? before + delta
    notice.value = `库存已调整：${before} → ${after} 件（已记录盘点原因）`
  }, 'stock-' + skuId)
}

// ---------- 分类维护 ----------
function doAddCategory(rootId: number) {
  run(async () => {
    const name = (newCategoryNames.value[rootId] || '').trim()
    if (!name) throw new Error('请输入子分类名称')
    categories.value = await api<CategoryNode[]>('admin/categories', 'POST', { parentId: rootId, name })
    newCategoryNames.value[rootId] = ''
    notice.value = `分类「${name}」已添加`
  }, 'cat-add-' + rootId)
}
function startRename(child: CategoryChild) {
  renamingId.value = child.id
  renameName.value = child.name
  deletingId.value = null
}
function doRename(id: number) {
  run(async () => {
    const name = renameName.value.trim()
    if (!name) throw new Error('请输入分类名称')
    categories.value = await api<CategoryNode[]>('admin/categories/' + id, 'PUT', { name })
    renamingId.value = null
    notice.value = '分类名称已更新'
  }, 'cat-rename-' + id)
}
function doDeleteCategory(id: number) {
  run(async () => {
    categories.value = await api<CategoryNode[]>('admin/categories/' + id, 'DELETE')
    deletingId.value = null
    if (filters.value.categoryId === id) filters.value.categoryId = ''
    notice.value = '分类已删除'
    await loadList()
  }, 'cat-del-' + id)
}

onMounted(() => {
  run(async () => { await Promise.all([loadCategories(), loadList()]) })
})
</script>

<template>
  <div v-if="error || notice" class="cat-toast" :class="{ err: !!error }" role="status" aria-live="polite">
    <span>{{ error || notice }}</span>
    <button type="button" aria-label="关闭提示" @click="error = ''; notice = ''">×</button>
  </div>

  <section class="panel card">
    <div class="line">
      <div>
        <h3>分类管理</h3>
        <p class="cat-sub">图书 / 服装大类下可新增、改名或删除空子分类；已有商品的分类请先把商品调整到其他分类再删除。</p>
      </div>
      <ElButton :disabled="busy" @click="showCategories = !showCategories">{{ showCategories ? '收起分类管理' : '展开分类管理' }}</ElButton>
    </div>
    <div v-if="showCategories" class="cat-tree">
      <div v-for="root in categories" :key="root.id" class="cat-root">
        <div class="cat-root-head">
          <b>{{ root.name }}</b>
          <span class="badge">{{ root.type === 'BOOK' ? '图书大类' : root.type === 'CLOTHING' ? '服装大类' : '大类' }}</span>
        </div>
        <div v-for="child in root.children" :key="child.id" class="cat-child-row">
          <template v-if="renamingId === child.id">
            <input v-model="renameName" class="cat-input cat-inline" maxlength="32" :disabled="busy" />
            <div class="cat-row-actions">
              <ElButton size="small" type="primary" :disabled="busy" @click="doRename(child.id)">保存</ElButton>
              <ElButton size="small" :disabled="busy" @click="renamingId = null">取消</ElButton>
            </div>
          </template>
          <template v-else>
            <span class="cat-child-name">{{ child.name }}<small class="cat-muted">（{{ child.productCount }} 个商品）</small></span>
            <div class="cat-row-actions">
              <template v-if="deletingId === child.id">
                <ElButton size="small" type="danger" :disabled="busy" @click="doDeleteCategory(child.id)">确认删除</ElButton>
                <ElButton size="small" :disabled="busy" @click="deletingId = null">取消</ElButton>
              </template>
              <template v-else>
                <ElButton size="small" :disabled="busy" @click="startRename(child)">改名</ElButton>
                <ElButton size="small" :disabled="busy" @click="deletingId = child.id">删除</ElButton>
              </template>
            </div>
          </template>
        </div>
        <div class="cat-add-row">
          <input
            v-model="newCategoryNames[root.id]" class="cat-input" maxlength="32"
            placeholder="新增子分类名称，例如：科幻 / 连衣裙" :disabled="busy"
            @keyup.enter="doAddCategory(root.id)"
          />
          <ElButton size="small" :disabled="busy || !(newCategoryNames[root.id] || '').trim()" @click="doAddCategory(root.id)">添加</ElButton>
        </div>
      </div>
    </div>
  </section>

  <section class="panel card">
    <div class="line">
      <div>
        <h3>商品列表</h3>
        <p class="cat-sub">回收结算后的商品会以待上架草稿出现在这里；只有上架后小程序商城才会展示。</p>
      </div>
    </div>
    <div class="cat-filters">
      <div class="cat-status-tabs">
        <ElButton
          v-for="s in statusTabs" :key="s.key" size="small"
          :type="filters.status === s.key ? 'primary' : ''" :disabled="busy"
          @click="changeStatus(s.key)"
        >{{ s.label }}</ElButton>
      </div>
      <select v-model="filters.type" class="cat-input cat-select" :disabled="busy" aria-label="商品类型">
        <option value="ALL">全部类型</option>
        <option value="BOOK">图书</option>
        <option value="CLOTHING">服装</option>
      </select>
      <select v-model="filters.categoryId" class="cat-input cat-select" :disabled="busy" aria-label="商品分类">
        <option value="">全部分类</option>
        <option v-for="opt in categoryFilterOptions" :key="opt.id" :value="opt.id">{{ opt.label }}</option>
      </select>
      <input
        v-model="filters.keyword" class="cat-input cat-search" placeholder="搜索标题、ISBN、商品编码"
        :disabled="busy" @keyup.enter="search"
      />
      <ElButton :disabled="busy" @click="search">查询</ElButton>
      <ElButton :disabled="busy" @click="refreshAll">刷新</ElButton>
    </div>
    <div class="table-wrap">
    <table>
      <thead>
        <tr><th>商品</th><th>类型</th><th>分类</th><th>售价</th><th>库存</th><th>状态</th><th>操作</th></tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.id" :class="{ picked: selectedId === row.id }">
          <td>
            <div class="cat-prod-cell">
              <img v-if="row.mainImage" :src="thumb(row.mainImage, 240)" :alt="row.title" class="cat-thumb" @error="hideImg" />
              <span v-else class="cat-thumb cat-thumb-empty">无图</span>
              <div class="cat-prod-meta">
                <b>{{ row.title }}</b>
                <div class="cat-muted">{{ row.productCode }}<template v-if="row.source === 'RECYCLE'"> · 回收入库</template></div>
                <div v-if="row.pendingReviewCount > 0" class="cat-flag">有 {{ row.pendingReviewCount }} 条内容待审核</div>
              </div>
            </div>
          </td>
          <td>{{ row.productType === 'BOOK' ? '图书' : '服装' }}</td>
          <td>{{ row.categoryName || '-' }}</td>
          <td>¥{{ money(row.displayPrice) }}</td>
          <td>
            <template v-if="row.productType === 'BOOK'">{{ row.stockQty }} 件</template>
            <template v-else>{{ clothingStatusLabel[row.clothingStatus || ''] || '-' }}</template>
          </td>
          <td><span class="badge" :class="'st-' + row.status">{{ statusLabel[row.status] || row.status }}</span></td>
          <td><ElButton size="small" :disabled="busy" @click="selectProduct(row)">管理</ElButton></td>
        </tr>
      </tbody>
    </table>
    </div>
    <div v-if="!rows.length && !busy" class="cat-empty">当前筛选条件下没有商品</div>
    <div class="cat-pager">
      <span class="cat-muted">共 {{ total }} 件 · 第 {{ page }} / {{ totalPages }} 页</span>
      <div class="cat-row-actions">
        <ElButton size="small" :disabled="busy || page <= 1" @click="gotoPage(page - 1)">上一页</ElButton>
        <ElButton size="small" :disabled="busy || page >= totalPages" @click="gotoPage(page + 1)">下一页</ElButton>
      </div>
    </div>
  </section>

  <section v-if="detail" ref="detailRef" class="panel card cat-detail">
    <div class="line">
      <div>
        <h3>
          {{ effectiveTitle(detail) }}
          <span class="badge" :class="'st-' + detail.status">{{ statusLabel[detail.status] || detail.status }}</span>
        </h3>
        <span class="cat-muted">
          {{ detail.productType === 'BOOK' ? '图书' : '服装' }} · {{ detail.productCode }}
          <template v-if="detail.recycle"> · 来源：回收单 {{ detail.recycle.orderNo }}（回收成交价 ¥{{ money(detail.recycle.dealPrice) }}）</template>
        </span>
      </div>
      <ElButton :disabled="busy" @click="refreshDetail">刷新</ElButton>
    </div>

    <div v-if="detail.issues.length" class="cat-issues">
      <b>上架前还需处理</b>
      <ul>
        <li v-for="(it, idx) in detail.issues" :key="idx">{{ it }}</li>
      </ul>
    </div>
    <div v-else class="cat-ok">
      <b v-if="detail.status === 'ON_SALE' && detail.canPublishRevision">内容修订已审核通过，可点击「发布内容更新」。</b>
      <b v-else-if="detail.status === 'ON_SALE' && !descMissing">在售中，商品资料齐全。</b>
      <b v-else-if="detail.status === 'ON_SALE'">在售中（早期上架商品）：暂未填写 150～250 字商品描述，不影响继续售卖；补充描述或修改标题保存后需审核通过再发布。</b>
      <b v-else-if="descMissing">资料基本齐全，但尚未填写 150～250 字商品描述；补充描述或修改标题保存后需审核通过再{{ detail.status === 'OFF_SHELF' ? '重新上架' : '上架' }}。</b>
      <b v-else>资料齐全，可以{{ detail.status === 'OFF_SHELF' ? '重新上架' : '上架' }}。</b>
    </div>
    <div v-if="detail.content.hasPending && !detail.content.pendingApproved" class="cat-pending">
      内容待审核（内容版本 v{{ detail.content.version }}）：下方标题/描述为待审版本，正式展示内容暂未变化；请先点击「审核通过」。
    </div>
    <div v-else-if="detail.content.hasPending && detail.content.pendingApproved" class="cat-pending is-ok">
      内容已通过审核（内容版本 v{{ detail.content.version }}）{{ detail.status === 'ON_SALE' ? '，点击「发布内容更新」后正式生效。' : '，上架时一并生效。' }}
    </div>

    <div class="cat-grid">
      <label>
        <span>商品标题 <small class="cat-muted">（最多 30 字）</small></span>
        <input v-model="form.title" class="cat-input" maxlength="60" :disabled="busy" />
        <small class="cat-count" :class="{ over: form.title.trim().length > 30 }">{{ form.title.trim().length }} / 30 字</small>
      </label>
      <label>
        <span>副标题</span>
        <input v-model="form.subTitle" class="cat-input" maxlength="255" :disabled="busy" />
      </label>
      <label>
        <span>分类</span>
        <select v-model="form.categoryId" class="cat-input" :disabled="busy">
          <option :value="null" disabled>请选择分类</option>
          <option v-for="opt in formCategoryOptions" :key="opt.id" :value="opt.id">{{ opt.label }}</option>
        </select>
      </label>
      <label>
        <span>主图</span>
        <div class="cat-upload-row">
          <img v-if="form.mainImage" :src="form.mainImage" alt="商品主图预览" class="cat-preview" @error="hideImg" />
          <span v-else class="cat-preview cat-thumb-empty">暂无主图</span>
          <div class="cat-upload-ctl">
            <input type="file" accept="image/*" :disabled="busy || uploading" @change="onUpload" />
            <div class="cat-muted">{{ uploading ? '图片上传中…' : (form.mainImage ? '上传完成后请点击「保存资料」生效' : '请上传一张清晰的商品主图（上架必需）') }}</div>
          </div>
        </div>
      </label>
      <label v-if="detail.productType === 'CLOTHING'">
        <span>售价（¥）</span>
        <input v-model="form.salePrice" class="cat-input" type="number" min="0" step="0.01" :disabled="busy" />
      </label>
      <label>
        <span>划线价（¥，可留空）</span>
        <input v-model="form.marketPrice" class="cat-input" type="number" min="0" step="0.01" placeholder="原价 / 参考价" :disabled="busy" />
      </label>
    </div>

    <template v-if="detail.productType === 'BOOK' && detail.book">
      <h4>图书信息与品相售价</h4>
      <p class="cat-muted cat-line-text">
        ISBN：{{ detail.book.isbn || '-' }}
        <template v-if="detail.book.author"> · 作者：{{ detail.book.author }}</template>
        <template v-if="detail.book.publisher"> · 出版社：{{ detail.book.publisher }}</template>
      </p>
      <div v-if="detail.book.skus.length" class="cat-sku-list">
        <div v-for="sku in detail.book.skus" :key="sku.skuId" class="cat-sku-row">
          <div class="cat-sku-head">
            <b>{{ gradeLabel[sku.grade] || sku.grade }}</b>
            <span class="cat-muted">
              库存 {{ sku.stockQty }} 件<template v-if="sku.lockedQty > 0">（其中订单锁定 {{ sku.lockedQty }} 件）</template>
            </span>
          </div>
          <div class="cat-sku-fields">
            <label>
              <span>售价（¥）</span>
              <input v-model="skuPriceEntry(sku.skuId).salePrice" class="cat-input" type="number" min="0" step="0.01" :disabled="busy" />
            </label>
            <div class="cat-stock-adjust">
              <span class="cat-muted">盘点调整：</span>
              <input v-model="stockDrafts[sku.skuId].delta" class="cat-input cat-num" type="number" step="1" placeholder="如 2 / -1" :disabled="busy" aria-label="库存调整数量" />
              <input v-model="stockDrafts[sku.skuId].reason" class="cat-input cat-reason" maxlength="200" placeholder="原因：盘点补录 / 破损下架" :disabled="busy" aria-label="库存调整原因" />
              <ElButton size="small" :disabled="busy" @click="doAdjustStock(sku.skuId)">{{ busyKey === 'stock-' + sku.skuId ? '调整中…' : '确认调整' }}</ElButton>
            </div>
          </div>
        </div>
      </div>
      <p v-else class="cat-muted">该图书暂无 SKU 信息，无法上架。</p>
    </template>

    <template v-if="detail.productType === 'CLOTHING' && detail.clothing">
      <h4>服装属性与瑕疵披露</h4>
      <p class="cat-muted cat-line-text">
        单品编码 {{ detail.clothing.itemCode }} · 单品状态：{{ clothingStatusLabel[detail.clothing.status || ''] || detail.clothing.status || '-' }}
      </p>
      <div class="cat-grid">
        <label><span>品类</span><input v-model="form.clothingKind" class="cat-input" maxlength="64" :disabled="busy" /></label>
        <label><span>品牌</span><input v-model="form.clothingBrand" class="cat-input" maxlength="80" :disabled="busy" /></label>
        <label><span>颜色</span><input v-model="form.clothingColor" class="cat-input" maxlength="32" :disabled="busy" /></label>
        <label><span>材质（上架必填）</span><input v-model="form.clothingMaterial" class="cat-input" maxlength="128" :disabled="busy" /></label>
        <label><span>尺码</span><input v-model="form.clothingSize" class="cat-input" maxlength="32" :disabled="busy" /></label>
        <label>
          <span>品相（上架必填）</span>
          <select v-model="form.clothingGrade" class="cat-input" :disabled="busy">
            <option value="">请选择品相</option>
            <option v-for="(label, key) in gradeLabel" :key="key" :value="key">{{ label }}</option>
          </select>
        </label>
        <label class="cat-span">
          <span>瑕疵披露（上架必填）</span>
          <textarea v-model="form.clothingFlawDesc" class="cat-input" rows="2" maxlength="500" placeholder="如实填写瑕疵；无瑕疵请写“无明显瑕疵”" :disabled="busy"></textarea>
        </label>
      </div>
    </template>

    <div class="cat-desc">
      <label>
        <span>商品描述 <small class="cat-muted">（需 150～250 字；修改保存后需审核通过，在上架/发布时生效）</small></span>
        <textarea v-model="form.description" class="cat-input" rows="6" :disabled="busy" placeholder="请描述商品成色、内容、适合人群等，150～250 字"></textarea>
      </label>
      <small class="cat-count" :class="{ over: descLen > 0 && (descLen < 150 || descLen > 250) }">当前 {{ descLen }} 字（要求 150～250 字）</small>
    </div>

    <div class="cat-actions">
      <ElButton color="#195744" :disabled="busy" @click="doSave">{{ busyKey === 'save' ? '保存中…' : (isDirty ? '保存资料（有修改）' : '保存资料') }}</ElButton>
      <ElButton v-if="detail.content.hasPending && !detail.content.pendingApproved" type="primary" :disabled="busy || isDirty" @click="doApprove">{{ busyKey === 'approve' ? '审核中…' : '审核通过' }}</ElButton>
      <ElButton v-if="detail.status === 'DRAFT'" color="#195744" :disabled="busy || !detail.canPublish || isDirty" @click="doPublish">{{ busyKey === 'publish' ? '上架中…' : '上架' }}</ElButton>
      <ElButton v-if="detail.status === 'OFF_SHELF'" color="#195744" :disabled="busy || !detail.canPublish || isDirty" @click="doPublish">{{ busyKey === 'publish' ? '上架中…' : '重新上架' }}</ElButton>
      <ElButton v-if="detail.status === 'ON_SALE' && detail.canPublishRevision" type="primary" :disabled="busy || isDirty" @click="doPublish">{{ busyKey === 'publish' ? '发布中…' : '发布内容更新' }}</ElButton>
      <ElButton v-if="detail.canTakeOffShelf" type="danger" plain :disabled="busy || isDirty" @click="confirmOff = true">下架</ElButton>
    </div>
    <p v-if="isDirty" class="cat-dirty-tip">表单有未保存的修改，请先点击「保存资料」后再审核、上架或下架。</p>
    <div v-if="confirmOff" class="cat-confirm">
      <span>下架后小程序商城不再展示该商品；已生成的订单不受影响，可随时重新上架。</span>
      <div class="cat-row-actions">
        <ElButton size="small" :disabled="busy" @click="confirmOff = false">取消</ElButton>
        <ElButton size="small" type="danger" :disabled="busy" @click="doOffShelf">{{ busyKey === 'off' ? '下架中…' : '确认下架' }}</ElButton>
      </div>
    </div>
  </section>
</template>

<style scoped>
.cat-toast {
  position: fixed; top: 18px; right: 18px; z-index: 60; max-width: min(460px, 86vw);
  display: flex; align-items: flex-start; gap: 10px; padding: 11px 14px; border-radius: 12px;
  background: #e5f3e6; color: #14533d; border: 1px solid #bfdcc7; box-shadow: 0 10px 28px rgba(18, 52, 38, .16);
  font-size: 13.5px; line-height: 1.5; animation: catToastIn .18s ease-out;
}
.cat-toast.err { background: #fbe9e4; color: #8f2a18; border-color: #efbfb4; }
.cat-toast button {
  flex: none; border: 0; background: transparent; color: inherit; font-size: 18px; line-height: 1;
  cursor: pointer; padding: 0 2px; opacity: .7;
}
.cat-toast button:hover { opacity: 1; }
@keyframes catToastIn { from { opacity: 0; transform: translateY(-6px); } to { opacity: 1; transform: none; } }
.panel { border-radius: 16px; padding: 8px 20px; background: #fff; }
.table-wrap { overflow-x: auto; }
.card { padding: 20px 24px; margin-bottom: 20px; border-radius: 16px; }
.card h3 { margin: 8px 0 6px; font-size: 16px; }
.card h4 { margin: 20px 0 6px; font-size: 14.5px; }
.line { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin: 12px 0; }
.cat-sub { margin: 0; color: #68786f; font-size: 13px; }
.cat-muted { color: #68786f; font-size: 13px; }
.cat-line-text { margin: 4px 0 10px; overflow-wrap: anywhere; }
.cat-detail h3 { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.cat-filters { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin: 12px 0 14px; }
.cat-status-tabs { display: flex; gap: 4px; flex-wrap: wrap; }
table { width: 100%; border-collapse: collapse; text-align: left; min-width: 720px; }
td, th { padding: 10px 8px; border-bottom: 1px solid #eef0ec; overflow-wrap: anywhere; font-size: 13.5px; vertical-align: middle; }
tr.picked { background: #eef6ef; }
.badge { padding: 2px 9px; border-radius: 12px; font-size: 12px; background: #eef1ec; color: #44554c; white-space: nowrap; font-weight: 500; }
.badge.st-DRAFT { background: #fff4d9; color: #8a6414; }
.badge.st-ON_SALE { background: #e5f3e6; color: #176d48; }
.badge.st-OFF_SHELF { background: #eceff1; color: #52616b; }
.cat-prod-cell { display: flex; align-items: center; gap: 10px; }
.cat-prod-meta { min-width: 0; }
.cat-prod-meta b { display: block; }
.cat-thumb { width: 48px; height: 48px; border-radius: 8px; object-fit: cover; border: 1px solid #e3e8e0; flex: none; background: #f4f7f2; }
.cat-thumb-empty { display: inline-flex; align-items: center; justify-content: center; color: #68786f; font-size: 12px; }
.cat-flag { display: inline-block; margin-top: 2px; color: #8a6414; font-size: 12px; }
.cat-empty { color: #806446; margin: 14px 0; }
.cat-pager { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin: 12px 0 6px; }
.cat-row-actions { display: flex; align-items: center; gap: 4px; flex-wrap: wrap; }
.cat-input {
  display: block; width: 100%; box-sizing: border-box; padding: 8px 10px; border: 1px solid #d5ddd4;
  border-radius: 8px; font: 13.5px/1.5 inherit; background: #fbfcf9; color: #193a31;
  transition: border-color .15s, box-shadow .15s;
}
.cat-input:focus { outline: none; border-color: #2f6f57; box-shadow: 0 0 0 3px rgba(47, 111, 87, .14); }
.cat-input:disabled { background: #f1f3ef; color: #8b958e; }
.cat-select { width: auto; min-width: 128px; }
.cat-search { width: 220px; }
.cat-inline { width: 160px; display: inline-block; }
.cat-issues { background: #fff7e6; border: 1px solid #f0dcae; color: #7a5a12; border-radius: 12px; padding: 10px 14px; margin: 8px 0 10px; font-size: 13.5px; }
.cat-issues ul { margin: 6px 0 0; padding-left: 20px; }
.cat-issues li { margin: 2px 0; }
.cat-ok { background: #e9f4ec; border: 1px solid #c4dfcc; color: #176d48; border-radius: 12px; padding: 10px 14px; margin: 8px 0 10px; font-size: 13.5px; }
.cat-pending { background: #f3f0fa; border: 1px solid #d8d0ee; color: #51407f; border-radius: 12px; padding: 10px 14px; margin: 8px 0 10px; font-size: 13.5px; }
.cat-pending.is-ok { background: #eaf2fb; border-color: #c5d8ef; color: #24548a; }
.cat-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(230px, 1fr)); gap: 12px 16px; margin: 12px 0; align-items: start; }
.cat-grid label, .cat-desc label { display: flex; flex-direction: column; gap: 5px; font-size: 13px; color: #44554c; }
.cat-span { grid-column: 1 / -1; }
.cat-upload-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.cat-preview { width: 86px; height: 86px; object-fit: cover; border-radius: 10px; border: 1px solid #e3e8e0; background: #f4f7f2; }
.cat-upload-ctl { display: flex; flex-direction: column; gap: 4px; font-size: 13px; }
.cat-count { color: #68786f; font-size: 12px; }
.cat-count.over { color: #a33322; }
.cat-desc { margin: 14px 0 6px; display: flex; flex-direction: column; gap: 4px; }
.cat-actions { display: flex; flex-wrap: wrap; gap: 8px; margin: 16px 0 6px; }
.cat-dirty-tip { color: #8a6414; font-size: 13px; margin: 4px 0; }
.cat-confirm {
  display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap;
  margin-top: 10px; padding: 10px 12px; border-radius: 10px; background: #fdf1ec; border: 1px solid #f0c8ba;
  color: #8f2a18; font-size: 13px;
}
.cat-sku-list { display: flex; flex-direction: column; gap: 8px; margin: 8px 0; }
.cat-sku-row { border: 1px solid #e3e8e0; border-radius: 12px; padding: 10px 12px; background: #fcfdfb; }
.cat-sku-head { display: flex; align-items: baseline; gap: 12px; flex-wrap: wrap; margin-bottom: 6px; }
.cat-sku-fields { display: flex; align-items: flex-end; gap: 12px; flex-wrap: wrap; }
.cat-sku-fields label { display: flex; flex-direction: column; gap: 4px; font-size: 12.5px; color: #5b6b62; width: 130px; }
.cat-stock-adjust { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.cat-num { width: 96px; }
.cat-reason { width: 190px; }
.cat-tree { display: grid; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); gap: 14px; margin: 10px 0 4px; }
.cat-root { border: 1px solid #e3e8e0; border-radius: 12px; padding: 12px 14px; background: #fcfdfb; }
.cat-root-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.cat-child-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; padding: 6px 0; border-bottom: 1px dashed #e7ece5; font-size: 13px; }
.cat-child-name { min-width: 0; overflow-wrap: anywhere; }
.cat-add-row { display: flex; align-items: center; gap: 6px; margin-top: 10px; }
.cat-add-row .cat-input { flex: 1; min-width: 0; }
@media (max-width: 960px) {
  .panel { padding: 8px 12px; }
  td, th { padding: 8px 5px; font-size: 13px; }
}
@media (max-width: 720px) {
  .cat-search { width: 100%; }
  .cat-grid { grid-template-columns: 1fr; }
}
</style>
