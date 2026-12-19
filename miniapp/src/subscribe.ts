/**
 * 小程序订阅消息：模板 ID 在微信小程序后台（mp.weixin.qq.com → 订阅消息）申请后，
 * 通过环境变量注入（开发环境 .env.* 的 VITE_TMPL_*）。
 * 为空表示未配置，订阅调用静默跳过；同一模板一次授权只发一条，须在用户点击行为中调用。
 */
const TEMPLATES = {
  /** 订单发货通知 */
  orderShipped: String(import.meta.env.VITE_TMPL_ORDER_SHIPPED || ''),
  /** 退款结果通知 */
  refundResult: String(import.meta.env.VITE_TMPL_REFUND_RESULT || ''),
  /** 回收报价完成通知 */
  recycleQuoted: String(import.meta.env.VITE_TMPL_RECYCLE_QUOTED || '')
} as const

export type SubscribeKey = keyof typeof TEMPLATES

/** 在用户点击行为中调用：申请订阅权限。失败/未配置静默跳过，不阻塞主流程。 */
export function subscribe(keys: SubscribeKey[]) {
  const ids = keys.map(k => TEMPLATES[k]).filter(Boolean)
  if (!ids.length) return
  try {
    uni.requestSubscribeMessage({ tmplIds: ids.slice(0, 3), fail: () => { /* 用户拒绝或环境不支持时忽略 */ } } as any)
  } catch { /* 低版本基础库忽略 */ }
}
