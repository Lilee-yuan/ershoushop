type Session = { token: string; id: string; role: string }
type Method = 'GET' | 'POST' | 'PUT' | 'DELETE'
type Envelope<T> = { code: number; message: string; data: T }

let rawBase = import.meta.env.VITE_API_BASE_URL || 'http://127.0.0.1:18081'
// #ifdef H5
// 本地浏览器预览使用同源 Vite 代理，微信开发者工具仍读各自的环境配置。
if (import.meta.env.DEV) rawBase = '/'
// #endif
export const API_BASE = rawBase.replace(/\/+$/, '')
const key = 'mall-session'
let pending: Promise<Session> | undefined
let epoch = 0
export const session = (): Session | undefined => uni.getStorageSync(key) || undefined

/** 后端返回的图片路径（/api/file/xxx）为站内相对路径，统一补全为可访问地址。 */
export function assetUrl(path?: string | null): string {
  if (!path) return ''
  if (/^(https?:|data:|wxfile:|blob:)/i.test(path)) return path
  return API_BASE + (path.startsWith('/') ? path : '/' + path)
}

/** 列表缩略图地址：站内图片追加 ?w= 档位宽度由后端生成小图；非站内地址原样返回。 */
export function thumbUrl(path?: string | null, width = 400): string {
  const u = assetUrl(path)
  if (!u) return ''
  return /\/api\/file\/[0-9a-f]{32}$/i.test(u) ? `${u}?w=${width}` : u
}

export class HttpError extends Error {
  constructor(public status: number, message: string) { super(message) }
}

function send<T>(path: string, method: Method, data: object, token?: string) {
  return new Promise<T>((resolve, reject) => {
    uni.request({
      url: API_BASE + path, method, data, timeout: 10000,
      header: token ? { Authorization: 'Bearer ' + token } : {},
      success(res) {
        const body = res.data as Envelope<T>
        if (res.statusCode === 200 && body?.code === 0) resolve(body.data)
        else reject(new HttpError(res.statusCode, body?.message || '请求失败'))
      },
      fail(err: any) {
        const msg = String(err?.errMsg || '')
        reject(new Error(msg.includes('timeout') ? '请求超时，请稍后重试' : '网络连接失败，请检查网络'))
      }
    })
  })
}

export function notify(error: unknown) {
  uni.showToast({ title: error instanceof Error ? error.message : '操作失败', icon: 'none', duration: 2000 })
}

export function login(): Promise<Session> {
  if (pending) return pending
  const started = epoch
  pending = (async () => {
    const code = import.meta.env.DEV && import.meta.env.VITE_LOCAL_LOGIN === 'true'
      ? 'local' : (await uni.login({ provider: 'weixin' })).code
    const result = await send<Session>('/api/auth/login', 'POST', { code })
    if (epoch !== started) throw new Error('登录已取消')
    uni.setStorageSync(key, result)
    return result
  })().finally(() => { pending = undefined })
  return pending
}

export async function logout() {
  const old = session()
  epoch++
  uni.removeStorageSync(key)
  if (old) await send('/api/auth/logout', 'POST', {}, old.token).catch(notify)
}

// 当前写接口均未声明幂等键，过期时仅重试同一会员的读取。
export async function request<T>(path: string, method: Method = 'GET', data: object = {}): Promise<T> {
  const old = session()
  if (!old) throw new Error('请先登录')
  try {
    return await send<T>(path, method, data, old.token)
  } catch (error) {
    if (!(error instanceof HttpError) || error.status !== 401) throw error
    const active = session()
    if (!active || active.id !== old.id) throw new Error('账号已变更')
    const next = active.token !== old.token ? active : await login().catch(e => {
      if (session()?.token === old.token) uni.removeStorageSync(key)
      throw e
    })
    if (old.id !== next.id) throw new Error('账号已变更，请重新打开页面')
    if (method !== 'GET') throw new Error('登录已更新，请核对后重新提交')
    return send<T>(path, method, data, next.token)
  }
}

// 公开请求：商品读接口无需登录，直接发送。
export async function publicRequest<T>(path: string, method: Method = 'GET', data: object = {}): Promise<T> {
  return send<T>(path, method, data)
}

// ---------- 公开读接口的短时缓存：降低重复请求、加速页面切换 ----------

type CacheEntry = { at: number; data: unknown }
const memory = new Map<string, CacheEntry>()
const inflight = new Map<string, Promise<unknown>>()
const STORAGE_PREFIX = 'mall-cache:'
const PEEK_MAX_AGE = 24 * 3600 * 1000

function cacheKey(path: string, data: object): string {
  const keys = Object.keys(data).sort()
  if (!keys.length) return path
  return path + '?' + keys.map(k => k + '=' + String((data as Record<string, unknown>)[k])).join('&')
}

function readMemory(key: string): CacheEntry | undefined {
  const hit = memory.get(key)
  if (hit && Date.now() - hit.at < PEEK_MAX_AGE) return hit
  if (hit) memory.delete(key)
  return undefined
}

function readStorage(key: string): CacheEntry | undefined {
  try {
    const v = uni.getStorageSync(STORAGE_PREFIX + key)
    if (v && typeof v === 'object' && typeof (v as CacheEntry).at === 'number'
      && Date.now() - (v as CacheEntry).at < PEEK_MAX_AGE) return v as CacheEntry
  } catch { /* 存储不可用时忽略 */ }
  return undefined
}

/** 同步读取已有缓存（内存/本地存储），用于首屏秒开占位。 */
export function peekCached<T>(path: string, data: object = {}): T | undefined {
  const k = cacheKey(path, data)
  const hit = readMemory(k) ?? readStorage(k)
  return hit ? (hit.data as T) : undefined
}

/** 清空公开读缓存（需要强制最新数据时可调用）。 */
export function clearPublicCache() {
  memory.clear()
  try {
    const info = uni.getStorageInfoSync()
    for (const k of info.keys || []) {
      if (k.startsWith(STORAGE_PREFIX)) uni.removeStorageSync(k)
    }
  } catch { /* 忽略 */ }
}

export type UploadedImage = { resourceId: string; url: string; width?: number; height?: number; size?: number }

type UploadResult = { statusCode: number; data: string }

function uploadFile(filePath: string, token: string) {
  return new Promise<UploadResult>((resolve, reject) => {
    uni.uploadFile({
      url: API_BASE + '/api/file/upload',
      filePath,
      name: 'file',
      header: { Authorization: 'Bearer ' + token },
      success(res) {
        const raw = res.data
        resolve({ statusCode: res.statusCode, data: typeof raw === 'string' ? raw : JSON.stringify(raw ?? {}) })
      },
      fail: () => reject(new Error('图片上传失败，请检查网络'))
    })
  })
}

/** 上传接口遇到 401 时与 request 一致：复用/刷新登录态，账号变更则拒绝。 */
async function reloginForUpload(stale: Session): Promise<Session> {
  const active = session()
  if (!active || active.id !== stale.id) throw new Error('账号已变更，请重新登录后再上传')
  const next = active.token !== stale.token ? active : await login().catch(e => {
    if (session()?.token === stale.token) uni.removeStorageSync(key)
    throw e
  })
  if (next.id !== stale.id) throw new Error('账号已变更，请重新打开页面')
  return next
}

/** 上传图片到站内文件服务（需登录；仅 JPEG/PNG，后端重编码剥离 EXIF）。返回站内相对路径 url，如 /api/file/xxx。 */
export async function uploadImage(filePath: string): Promise<UploadedImage> {
  let s = session()
  if (!s) s = await login()
  let res = await uploadFile(filePath, s.token)
  if (res.statusCode === 401) {
    s = await reloginForUpload(s)
    res = await uploadFile(filePath, s.token)
  }
  let body: Envelope<UploadedImage> | undefined
  try { body = JSON.parse(res.data || '{}') as Envelope<UploadedImage> } catch { /* 非 JSON 响应 */ }
  if (res.statusCode === 200 && body?.code === 0 && body.data) return body.data
  throw new Error(body?.message || (res.statusCode === 401 ? '登录已失效，请重新登录后再上传图片' : '图片上传失败'))
}

/**
 * 带 TTL 的公开读请求：
 * - 命中未过期缓存直接返回（毫秒级）；
 * - 同参数并发请求合并为一次；
 * - 网络失败时若存在旧缓存则降级返回旧数据，避免白屏。
 */
export function cachedPublic<T>(
  path: string,
  data: object = {},
  ttlMs = 60000,
  options: { force?: boolean; persist?: boolean } = {}
): Promise<T> {
  const k = cacheKey(path, data)
  const hit = readMemory(k) ?? readStorage(k)
  if (!options?.force && hit && Date.now() - hit.at < ttlMs) return Promise.resolve(hit.data as T)
  const running = inflight.get(k)
  if (running && !options?.force) return running as Promise<T>
  const task = (async () => {
    try {
      const result = await send<T>(path, 'GET', data)
      const entry: CacheEntry = { at: Date.now(), data: result }
      memory.set(k, entry)
      if (options?.persist) {
        try { uni.setStorageSync(STORAGE_PREFIX + k, entry) } catch { /* 忽略配额 */ }
      }
      return result
    } catch (e) {
      if (hit) return hit.data as T
      throw e
    } finally {
      inflight.delete(k)
    }
  })()
  inflight.set(k, task)
  return task
}
