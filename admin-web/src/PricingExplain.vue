<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ explain: Record<string, any> | null | undefined }>()

const l1 = computed<Record<string, any>>(() => props.explain?.l1 ?? {})
const l2 = computed<Record<string, any>>(() => props.explain?.l2 ?? {})
const l3 = computed<Record<string, any>>(() => props.explain?.l3 ?? {})
const det = computed<Record<string, any>>(() => props.explain?.deterministic ?? {})
const sm = computed<Record<string, any>>(() => props.explain?.smoothing ?? {})
const flags = computed<string[]>(() => (props.explain?.flags as string[]) ?? [])
const reasons = computed<string[]>(() => (props.explain?.manualReasons as string[]) ?? [])
const manual = computed<boolean>(() => Boolean(props.explain?.manual))
const reasonCode = computed<string>(() => String(props.explain?.reasonCode ?? '-'))
const hasL1 = computed(() => Object.keys(l1.value).length > 0)

const percent = (v: unknown) => {
  if (v === null || v === undefined || v === '') return '-'
  const n = Number(v)
  return Number.isFinite(n) ? (n * 100).toFixed(2) + '%' : String(v)
}
const flagText = (f: string) => ({
  SLOW_MOVING: '库龄滞销', HOT_SALE: '热销', L2_COLD_START: '统计冷启动', DEVIATION_LIMIT: '偏差超限挂起',
  LOW_MARGIN: '最低毛利不足', LOW_MARGIN_FINAL: '限幅后毛利不足', AI_ANOMALY: 'AI 标记异常', AI_INVALID: 'AI 输出无效',
  MISSING_COST: '缺少成本', NON_POSITIVE_PRICE: '现价非正', L2_FLOOR_CONFLICT: '统计区间与底价冲突'
} as Record<string, string>)[f] ?? f
</script>

<template>
  <div v-if="explain" class="explain">
    <div class="summary">
      <span class="badge" :class="manual ? 'danger' : 'ok'">{{ manual ? '转人工复核' : '可执行' }}</span>
      <span class="badge neutral">决策原因 {{ reasonCode }}</span>
      <span v-for="f in flags" :key="f" class="badge warn">{{ flagText(f) }}</span>
    </div>
    <p v-for="(r, i) in reasons" :key="i" class="reason">· {{ r }}</p>

    <div v-if="hasL1" class="blocks">
      <section class="block">
        <h4>L1 规则层（确定性基准）</h4>
        <p class="formula">{{ l1.formula }}</p>
        <table class="mini">
          <tbody>
            <tr><td>回收成本（剩余批次加权）</td><td>¥{{ l1.unitCost ?? '-' }}</td></tr>
            <tr><td>单件履约成本</td><td>¥{{ l1.fulfillCost ?? '-' }}</td></tr>
            <tr><td>成本合计</td><td>¥{{ l1.costTotal ?? '-' }}</td></tr>
            <tr><td>目标毛利率（以售价为分母）</td><td>{{ percent(l1.targetMargin) }}</td></tr>
            <tr class="hl"><td>基准价 = 成本合计 ÷（1 − 目标毛利率）</td><td>¥{{ l1.basePrice ?? '-' }}</td></tr>
            <tr><td>品相系数 ×{{ l1.gradeFactor ?? '-' }}</td><td>品相 {{ explain.input?.grade ?? '-' }}</td></tr>
            <tr>
              <td>库龄系数 ×{{ l1.ageFactor ?? '-' }}</td>
              <td>库龄 {{ l1.ageDays ?? '-' }} 天（超 {{ l1.slowAfterDays ?? '-' }} 天后每满 {{ l1.slowStepDays ?? '-' }} 天 −5%，下限 0.6，共 {{ l1.ageSteps ?? 0 }} 档）</td>
            </tr>
            <tr><td>热销系数 ×{{ l1.hotFactor ?? '-' }}</td><td>档位 {{ l1.hotTier ?? 0 }}，上浮 {{ percent(l1.hotUplift) }}</td></tr>
            <tr class="hl"><td>L1 规则价</td><td>¥{{ l1.price ?? '-' }}</td></tr>
            <tr>
              <td>最低毛利率校验</td>
              <td>L1 毛利率 {{ percent(l1.marginAtL1) }}，底价 ¥{{ l1.floorPrice ?? '-' }}（最低 {{ percent(l1.minMargin) }}）→
                <b :class="l1.minMarginPassed ? 'good' : 'bad'">{{ l1.minMarginPassed ? '通过' : '不满足，转人工' }}</b></td>
            </tr>
          </tbody>
        </table>
      </section>

      <section class="block">
        <h4>L2 统计层（同款同品相近 90 天净成交分位）</h4>
        <p class="muted">
          {{ l2.applied ? '统计层已加权生效' : (l2.coldStart ? '样本不足，冷启动回退纯规则定价' : '统计层未生效') }}
          · 样本 {{ l2.sampleCount ?? 0 }} / 阈值 {{ l2.minSamples ?? '-' }}
        </p>
        <table v-if="l2.applied" class="mini">
          <tbody>
            <tr><td>P25 / P50 / P75</td><td>{{ l2.p25 ?? '-' }} / {{ l2.p50 ?? '-' }} / {{ l2.p75 ?? '-' }}</td></tr>
            <tr><td>加权权重（统计层 : 规则层）</td><td>{{ percent(l2.weight) }} : {{ percent(l2.l1Weight) }}</td></tr>
            <tr><td>L1 {{ l2.l1Price }} × {{ percent(l2.l1Weight) }} + P50 {{ l2.p50 }} × {{ percent(l2.weight) }}</td><td>¥{{ l2.blended ?? '-' }}</td></tr>
            <tr><td>与底价 ¥{{ l2.floorPrice ?? '-' }} 冲突校验</td><td><b :class="l2.floorConflict ? 'bad' : 'good'">{{ l2.floorConflict ? '冲突，转人工' : '无冲突' }}</b></td></tr>
            <tr class="hl"><td>统计层参与后的确定性价（{{ l2.source }}）</td><td>¥{{ l2.selectedPrice ?? '-' }}</td></tr>
          </tbody>
        </table>
        <p v-else-if="l2.reason" class="muted">{{ l2.reason }}</p>
        <p v-if="l2.rangeNote" class="muted">{{ l2.rangeNote }}</p>
      </section>

      <section class="block">
        <h4>确定性守卫与限幅（先校验，后限幅）</h4>
        <table class="mini">
          <tbody>
            <tr><td>确定性建议价（{{ det.source ?? '-' }}）</td><td>¥{{ det.price ?? '-' }}</td></tr>
            <tr>
              <td>相对现价 ¥{{ explain.input?.currentPrice ?? '-' }} 的绝对偏差</td>
              <td>{{ percent(det.deviationFromCurrent) }} / 上限 {{ percent(det.deviationLimit) }} →
                <b :class="det.deviationExceeded ? 'bad' : 'good'">{{ det.deviationExceeded ? '超过 30%，直接挂起转人工' : '未超限' }}</b></td>
            </tr>
            <tr><td>当日开盘价 / 允许区间</td><td>¥{{ sm.dayOpenPrice ?? '-' }} → [¥{{ sm.allowedLow ?? '-' }}, ¥{{ sm.allowedHigh ?? '-' }}]（日限幅 {{ percent(sm.dailyLimit) }}，热销上调上限 {{ percent(sm.upLimit) }}）</td></tr>
            <tr><td>限幅前建议 → 限幅后执行建议</td><td>¥{{ sm.proposed ?? '-' }} → <b>¥{{ sm.finalPrice ?? '-' }}</b>（{{ percent(sm.changeRate) }}）</td></tr>
            <tr><td>是否触发限幅</td><td><b :class="sm.limited ? 'bad' : 'good'">{{ sm.limited ? ('是 · ' + (sm.limitedBy ?? '')) : '否' }}</b></td></tr>
            <tr><td>限幅后最低毛利校验</td><td>毛利率 {{ percent(sm.marginAtFinal) }}（最低 {{ percent(sm.minMargin) }}）→ <b :class="sm.minMarginPassed ? 'good' : 'bad'">{{ sm.minMarginPassed ? '通过' : '不满足，转人工' }}</b></td></tr>
          </tbody>
        </table>
      </section>

      <section class="block">
        <h4>L3 大模型层（仅标记异常 / 生成报告，不参与定价计算）</h4>
        <table class="mini">
          <tbody>
            <tr><td>调用结果</td><td><b :class="l3.ok ? 'good' : 'bad'">{{ l3.ok ? '正常返回' : '输出无效/调用失败，暂停自动执行' }}</b>　模板 {{ l3.templateVersion ?? '-' }}</td></tr>
            <tr><td>异常标记</td><td><b :class="l3.anomaly ? 'bad' : 'good'">{{ l3.anomaly ? ('是 · ' + (l3.severity ?? '')) : '否' }}</b>　<span class="muted">{{ (l3.flags || []).join(', ') }}</span></td></tr>
            <tr><td>理由</td><td>{{ l3.reason ?? '-' }}</td></tr>
            <tr><td>分析</td><td>{{ l3.analysis ?? '-' }}</td></tr>
          </tbody>
        </table>
      </section>
    </div>
  </div>
</template>

<style scoped>
.explain { font-size: 13px; }
.summary { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 6px; }
.badge { padding: 2px 10px; border-radius: 12px; font-size: 12px; white-space: nowrap; }
.badge.ok { background: #e5f3e6; color: #176d48; }
.badge.danger { background: #fbe4dd; color: #a33322; }
.badge.warn { background: #fff4d9; color: #8a6414; }
.badge.neutral { background: #eef1ec; color: #44554c; }
.reason { margin: 4px 0; color: #a33322; }
.blocks { display: grid; grid-template-columns: repeat(auto-fit, minmax(320px, 1fr)); gap: 14px; margin-top: 10px; }
.block { background: #f4f7f2; border-radius: 12px; padding: 12px 14px; }
.block h4 { margin: 0 0 8px; font-size: 14px; }
.formula { margin: 0 0 8px; font-size: 12px; color: #44554c; }
table.mini { width: 100%; border-collapse: collapse; }
table.mini td { padding: 6px 4px; border-bottom: 1px solid #e3e9e0; vertical-align: top; font-size: 12.5px; }
table.mini td:first-child { color: #59695f; width: 44%; }
tr.hl td { font-weight: 600; background: #e9f0e7; }
.good { color: #176d48; }
.bad { color: #a33322; }
.muted { color: #68786f; font-size: 12.5px; margin: 4px 0; }
</style>
