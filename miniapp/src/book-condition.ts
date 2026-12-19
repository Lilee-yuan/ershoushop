/**
 * 二手图书品相自查清单（与后端 BookConditionRubric 保持同一套编码、扣分与评级阈值）。
 * 用户逐项选择可观察事实，系统自动算分定品相；到货质检用同一份清单复核。
 */
export type ConditionOption = { key: string; label: string; deduct: number; reject?: boolean }
export type ConditionQuestion = { key: string; label: string; hint: string; options: ConditionOption[] }

export const BOOK_CONDITION_RUBRIC: ConditionQuestion[] = [
  {
    key: 'cover', label: '封面封底', hint: '观察封面、封底与书角',
    options: [
      { key: 'AS_NEW', label: '完好如新', deduct: 0 },
      { key: 'LIGHT_WEAR', label: '轻微磨损 / 小折痕', deduct: 5 },
      { key: 'VISIBLE_WEAR', label: '明显磨损 / 折痕 / 小破损', deduct: 15 },
      { key: 'DAMAGED', label: '撕裂 / 脱落 / 严重污损', deduct: 40, reject: true }
    ]
  },
  {
    key: 'spine', label: '书脊', hint: '观察书脊是否开裂、压扁或褪色',
    options: [
      { key: 'INTACT', label: '完好，字迹清晰', deduct: 0 },
      { key: 'FADED', label: '轻微褪色 / 压痕', deduct: 5 },
      { key: 'CRACKED', label: '开裂 / 破损', deduct: 15 }
    ]
  },
  {
    key: 'inner', label: '内页与切口', hint: '翻看内页、切口与装订',
    options: [
      { key: 'CLEAN', label: '干净完整，无划线缺页', deduct: 0 },
      { key: 'LIGHT_MARKS', label: '轻微泛黄或少量划线笔记', deduct: 8 },
      { key: 'HEAVY_MARKS', label: '明显污渍水渍或大量划线', deduct: 22 },
      { key: 'MISSING', label: '缺页 / 撕页 / 脱胶 / 虫蛀', deduct: 45, reject: true }
    ]
  },
  {
    key: 'authenticity', label: '正版与完整性', hint: '核对版权页与印刷质量',
    options: [
      { key: 'GENUINE', label: '正版，正文完整', deduct: 0 },
      { key: 'LIBRARY', label: '正版，有馆藏章或签名', deduct: 5 },
      { key: 'SUSPECT', label: '疑似盗版 / 影印 / 拼凑', deduct: 0, reject: true }
    ]
  }
]

export const CLOTHING_CONDITION_RUBRIC: ConditionQuestion[] = [
  {
    key: 'fabric', label: '面料与表面', hint: '检查正面、袖口与下摆',
    options: [
      { key: 'PRISTINE', label: '干净平整，无起球污渍', deduct: 0 },
      { key: 'SLIGHT_PILLING', label: '轻微起球 / 浮毛 / 浅色痕迹', deduct: 8 },
      { key: 'VISIBLE_WEAR', label: '明显起球、褪色或污渍', deduct: 20 },
      { key: 'TORN', label: '破洞、撕裂或大面积污渍', deduct: 45, reject: true }
    ]
  },
  {
    key: 'shape', label: '版型与结构', hint: '检查领口、门襟、拉链、缝线',
    options: [
      { key: 'INTACT', label: '版型完好，拉链纽扣正常', deduct: 0 },
      { key: 'MINOR', label: '轻微变形 / 褶皱 / 线头', deduct: 5 },
      { key: 'VISIBLE', label: '明显变形、开线或五金损坏', deduct: 18 },
      { key: 'SEVERELY_DAMAGED', label: '严重破损、缺件或无法穿着', deduct: 45, reject: true }
    ]
  },
  {
    key: 'label', label: '配件与水洗标', hint: '检查吊牌、水洗标与备用扣',
    options: [
      { key: 'COMPLETE', label: '水洗标清晰，配件齐全', deduct: 0 },
      { key: 'PARTIAL', label: '缺吊牌 / 备用扣等小配件', deduct: 6 },
      { key: 'NO_LABEL', label: '水洗标或主标缺失，无法核对信息', deduct: 12 }
    ]
  },
  {
    key: 'authenticity', label: '正品与卫生', hint: '核对品牌标识、走线与气味',
    options: [
      { key: 'GENUINE', label: '正品，无异味霉变', deduct: 0 },
      { key: 'STORAGE_ODOR', label: '正品，有轻微存放气味', deduct: 5 },
      { key: 'SUSPECT', label: '疑似仿品 / 无法确认为正品', deduct: 0, reject: true },
      { key: 'UNHYGIENIC', label: '明显异味、霉变或虫蛀', deduct: 45, reject: true }
    ]
  }
]

export type ConditionState = {
  complete: boolean
  remaining: number
  score: number
  grade: string
  gradeLabel: string
  valid: boolean
  note: string
  defects: string[]
}

function evaluateWithRubric(rubric: ConditionQuestion[], cond?: Record<string, string> | null): ConditionState {
  let score = 100
  let remaining = 0
  let rejectReason = ''
  const defects: string[] = []
  for (const q of rubric) {
    const opt = q.options.find(o => o.key === cond?.[q.key])
    if (!opt) { remaining++; continue }
    if (opt.reject) {
      if (!rejectReason) rejectReason = `${q.label}：${opt.label}`
      continue
    }
    score -= opt.deduct
    if (opt.deduct > 0) defects.push(`${q.label}：${opt.label}`)
  }
  if (remaining > 0) {
    return {
      complete: false, remaining, score: 0, grade: '', gradeLabel: '', valid: false,
      note: `还差 ${remaining} 项待选`, defects
    }
  }
  if (rejectReason) {
    return {
      complete: true, remaining: 0, score: 0, grade: '', gradeLabel: '不回收', valid: false,
      note: `暂不回收（${rejectReason}）`, defects
    }
  }
  if (score < 50) {
    return {
      complete: true, remaining: 0, score, grade: '', gradeLabel: '低于回收标准', valid: false,
      note: `品相评分 ${score} 分，低于回收标准（50 分）`, defects
    }
  }
  let grade = 'ACCEPTABLE'
  let gradeLabel = '可接受'
  if (score >= 90) { grade = 'LIKE_NEW'; gradeLabel = '几乎全新' }
  else if (score >= 70) { grade = 'GOOD'; gradeLabel = '品相良好' }
  return {
    complete: true, remaining: 0, score, grade, gradeLabel, valid: true,
    note: defects.length ? `主要使用痕迹：${defects.join('；')}` : '各维度均接近全新，按品相系数上限估价。',
    defects
  }
}

export function evaluateCondition(cond?: Record<string, string> | null): ConditionState {
  return evaluateWithRubric(BOOK_CONDITION_RUBRIC, cond)
}

export function evaluateClothingCondition(cond?: Record<string, string> | null): ConditionState {
  return evaluateWithRubric(CLOTHING_CONDITION_RUBRIC, cond)
}

/** 解析后端返回的清单 JSON（可能是字符串或对象）。 */
export function conditionFromJson(raw: unknown, rubric: ConditionQuestion[] = BOOK_CONDITION_RUBRIC): Record<string, string> {
  let data: any = raw
  if (typeof raw === 'string') {
    try { data = JSON.parse(raw) } catch { return {} }
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) return {}
  const out: Record<string, string> = {}
  for (const q of rubric) {
    if (typeof data[q.key] === 'string') out[q.key] = data[q.key]
  }
  return out
}

/** 将清单转成可读文本：封面封底：轻微磨损；书脊：完好… */
export function conditionText(raw: unknown, rubric: ConditionQuestion[] = BOOK_CONDITION_RUBRIC): string {
  const cond = conditionFromJson(raw, rubric)
  const parts: string[] = []
  for (const q of rubric) {
    const opt = q.options.find(o => o.key === cond[q.key])
    if (opt) parts.push(`${q.label}：${opt.label}`)
  }
  return parts.join('；')
}

export function conditionTextByType(itemType: string, raw: unknown): string {
  return conditionText(raw, itemType === 'BOOK' ? BOOK_CONDITION_RUBRIC : CLOTHING_CONDITION_RUBRIC)
}
