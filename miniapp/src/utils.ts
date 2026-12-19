export type Cat = { id: string; name: string; parentId?: string; children?: Cat[] }
export type Goods = {
  id: string
  type: string
  title: string
  subTitle?: string | null
  mainImage?: string | null
  price: string
  marketPrice?: string | null
  soldOut?: boolean
}
export type PageResult<T> = { items: T[]; total: number; page: number; size: number }

export const HOT_KEYWORDS = ['旧书', '外套', '衬衫', '优衣库', '山谷', '棉质']

/** 运营配置（首页 Banner / 公告 / 热搜词），由管理端「运营配置」维护。 */
export type OpsBanner = {
  id?: string
  tag: string
  title: string
  subtitle: string
  cta: string
  tone: string
  linkUrl: string
  tab: boolean
}
export type OpsNotice = { id?: string; content: string }
export type OpsContent = { banners: OpsBanner[]; notices: OpsNotice[]; hotKeywords: string[] }
export const OPS_PATH = '/api/ops/content'

/** 运营配置接口不可用时的兜底首页 Banner（与初始配置一致）。 */
export const DEFAULT_BANNERS: OpsBanner[] = [
  { tag: '拾光集 · 旧物新生', title: '好书好衣，第二人生', subtitle: '每件旧物都经过品相核验', cta: '去逛逛', tone: 'b-green', linkUrl: '/pages/category', tab: true },
  { tag: '有偿回收', title: '旧书旧衣 上门回收', subtitle: '质检后估价 · 确认即结算', cta: '立即估价', tone: 'b-clay', linkUrl: '/pages/recycle/create', tab: true },
  { tag: '如实披露', title: '品相分级 瑕疵透明', subtitle: '所见即所得，放心下单', cta: '浏览分类', tone: 'b-ink', linkUrl: '/pages/category', tab: true }
]

export const DEFAULT_NOTICES: OpsNotice[] = [
  { content: '旧书旧衣有偿回收，质检后估价结算；下单后请在 30 分钟内完成支付。' }
]

export function gradeName(g?: string) {
  return ({ NEW: '全新', LIKE_NEW: '几乎全新', GOOD: '品相良好', ACCEPTABLE: '可接受' } as Record<string, string>)[g || ''] || g || '—'
}

const ORDER_STATUS: Record<string, { label: string; hint: string }> = {
  CREATED: { label: '待支付', hint: '请尽快完成支付，超时订单将自动关闭' },
  PAID: { label: '待发货', hint: '商家正在打包，请耐心等待发货' },
  SHIPPED: { label: '待收货', hint: '包裹正在路上，收到后请确认收货' },
  COMPLETED: { label: '已完成', hint: '感谢你的信任，让旧物继续发光' },
  CANCELLED: { label: '已取消', hint: '订单已取消，库存已释放' },
  CLOSING: { label: '关闭中', hint: '订单正在关闭，请稍后刷新' }
}

export function orderStatusLabel(s: string) {
  return ORDER_STATUS[s]?.label || s
}

export function orderStatusHint(s: string) {
  return ORDER_STATUS[s]?.hint || ''
}

export function formatTime(v?: string | null) {
  if (!v) return ''
  return String(v).slice(0, 19).replace('T', ' ')
}

export function formatShortTime(v?: string | null) {
  if (!v) return ''
  return String(v).slice(0, 16).replace('T', ' ')
}

/** 兼容后端 LocalDateTime 字符串与时间戳，供支付倒计时使用。 */
export function parseDate(v?: string | number | null): Date | undefined {
  if (v === null || v === undefined || v === '') return undefined
  if (typeof v === 'number') return new Date(v)
  const s = String(v).trim()
  if (/^\d{10,}$/.test(s)) return new Date(Number(s))
  let d = new Date(s.includes('T') ? s : s.replace(' ', 'T'))
  if (Number.isNaN(d.getTime())) d = new Date(s.replace(/-/g, '/'))
  return Number.isNaN(d.getTime()) ? undefined : d
}

/** 将毫秒差格式化为「分 秒」倒计时文案；非正数返回空串。 */
export function countdownText(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return ''
  const total = Math.floor(ms / 1000)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const pad = (n: number) => String(n).padStart(2, '0')
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`
}

/** 由种子生成 0~3 的稳定色号，用于无图商品的封面底色。 */
export function toneOf(seed: string): number {
  let h = 0
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0
  return h % 4
}

/** 去掉「八成新｜」这类前缀，方便在列表与封面上阅读。 */
export function cleanTitle(title?: string | null): string {
  if (!title) return ''
  const parts = title.split(/[｜|]/)
  return (parts.length > 1 ? parts.slice(1).join(' ') : title).trim() || title
}

export function splitTitle(title?: string | null): { prefix: string; main: string } {
  if (!title) return { prefix: '', main: '' }
  const idx = title.search(/[｜|]/)
  if (idx > 0) return { prefix: title.slice(0, idx).trim(), main: title.slice(idx + 1).trim() }
  return { prefix: '', main: title.trim() }
}

/**
 * 微信隐私协议授权：相册/相机等敏感 API 调用前主动触发授权弹窗。
 * 低版本基础库无此 API、或未开启隐私检查时静默通过；用户拒绝则由后续敏感 API 自行失败。
 */
export function ensurePrivacy(): Promise<void> {
  return new Promise(resolve => {
    const api = (uni as any).requirePrivacyAuthorize
    if (typeof api !== 'function') { resolve(); return }
    try {
      api({ success: () => resolve(), fail: () => resolve() })
    } catch { resolve() }
  })
}
