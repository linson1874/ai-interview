<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { getReport, rebuildReport } from '@/api/interview'
import { usePolling } from '@/composables/usePolling'
import type {
  ReportDimensionVO,
  ReportImprovementVO,
  ReportStrengthVO,
  ReportVO,
  ReportFollowupVO,
} from '@/types/api'

// —— 页面卡 D5-1：报告页（07 J3/S3/S4/S11 + F4 rebuild 确认；usePolling 第二次服役）——
type ReportPhase = 'generating' | 'failed' | 'ready'
type CategoryFilter = '全部' | '八股' | '项目' | '场景' | 'HR'
type ScoreOrder = 'default' | 'ascending' | 'descending'

const route = useRoute()
const router = useRouter()
const interviewId = computed(() => Number(route.params.id))
const resumeId = computed(() => {
  const raw = route.query.resumeId
  const value = Number(Array.isArray(raw) ? raw[0] : raw)
  return Number.isSafeInteger(value) && value > 0 ? value : null
})

const report = ref<ReportVO | null>(null)
const pageLoading = ref(true)
const phase = ref<ReportPhase>('generating')
const categoryFilter = ref<CategoryFilter>('全部')
const onlyLowScore = ref(false)
const onlyWeakPoints = ref(false)
const scoreOrder = ref<ScoreOrder>('default')
const expandedQuestionIds = ref<Set<number>>(new Set())
const highlightedQuestionId = ref<number | null>(null)
let loadVersion = 0
let highlightTimer: ReturnType<typeof setTimeout> | null = null

const sampleDimensions: ReportDimensionVO[] = [
  { id: 'technicalAccuracy', name: '技术准确度', score: 45, note: '基础机制题失分集中，结论正确但原理层缺失' },
  { id: 'logicStructure', name: '逻辑结构', score: 60, note: '项目题结构清楚，行为题缺少收尾' },
  { id: 'fluency', name: '表达流畅度', score: 70, note: '叙述流畅，答案长度偶有波动' },
]

const sampleStrengths: ReportStrengthVO[] = [
  {
    id: 'project-support',
    title: '项目回答有实际支撑',
    summary: '能说明负责的接口、事务边界和异常处理，回答不只停留在技术名词。订单查询的分层与并行方案也交代清楚。',
  },
  {
    id: 'diagnosis-structure',
    title: '排查思路比较完整',
    summary: '面对故障场景会先看调用链，再拆分应用、数据库和上下游依赖，步骤清楚且可执行。',
  },
]

const sampleImprovements: ReportImprovementVO[] = [
  {
    id: 'mechanism-depth',
    priority: 'high',
    title: '基础机制解释不够深入',
    evidenceSummary: '本场基础机制类回答大多能说出结论或使用方式，但解释原理和适用边界时，信息容易停在概念表面。',
    missing: '关键概念之间的因果关系、复杂度或代价，以及方案不适用的条件仍需要补齐。',
    exampleHeading: '按“结构、过程、代价、边界”展开',
    exampleAnswer: '先定义核心结构，再说明它如何工作；接着解释性能或资源代价，最后补充适用范围与例外情况。用这条顺序组织机制类回答，能让结论更容易被验证。',
  },
  {
    id: 'experience-evidence',
    priority: 'high',
    title: '经历描述缺少结果证据',
    evidenceSummary: '项目叙述能覆盖负责内容和技术动作，但说明决策影响时，结果证据和验证方式出现得较少。',
    missing: '面试官还难以判断改动解决了什么问题、为什么采用该方案，以及结果如何被确认。',
    exampleHeading: '把行动和结果连成因果链',
    exampleAnswer: '交代原先的问题和约束，说明你采取的动作及选择依据，再用实际观察到的结果收束。没有测量过的指标不要补写成确定数字。',
  },
  {
    id: 'clear-ending',
    priority: 'medium',
    title: '表达收尾可以更明确',
    evidenceSummary: '多轮回答的过程信息较充足，但有时在列完步骤后就结束，没有明确回答重点或阶段性结论。',
    missing: '听者需要自行归纳你的判断，答案的主次和最终落点不够鲜明。',
    exampleHeading: '用判断开头，再用结论收束',
    exampleAnswer: '先给出最关键的判断，再按优先级解释依据；最后重申结论，或说明仍待验证的部分和下一步动作。',
  },
]

const poller = usePolling<ReportVO>({
  url: () => `/interview/${interviewId.value}/report`,
  onData: (result) => {
    report.value = result.data
    if (result.data.reportStatus === 2) {
      poller.stop()
      phase.value = 'ready'
    } else if (result.data.reportStatus === 3) {
      poller.stop()
      phase.value = 'failed'
    }
  },
  onGiveUp: () => {
    // The page exposes a retry action when the polling circuit opens.
  },
})
const { isFailed: pollFailed, retry: pollRetry } = poller

async function initialLoad(): Promise<void> {
  const requestVersion = ++loadVersion
  const id = interviewId.value
  if (!Number.isSafeInteger(id) || id <= 0) {
    pageLoading.value = false
    phase.value = 'failed'
    return
  }

  pageLoading.value = true
  try {
    const result = await getReport(id)
    if (requestVersion !== loadVersion) return
    report.value = result
    if (result.reportStatus === 2) {
      phase.value = 'ready'
    } else if (result.reportStatus === 3) {
      phase.value = 'failed'
    } else {
      phase.value = 'generating'
      poller.start()
    }
  } catch {
    if (requestVersion === loadVersion) {
      await router.push(`/interviews/${id}/answer`)
    }
  } finally {
    if (requestVersion === loadVersion) pageLoading.value = false
  }
}

watch(interviewId, () => {
  poller.stop()
  report.value = null
  phase.value = 'generating'
  categoryFilter.value = '全部'
  onlyLowScore.value = false
  onlyWeakPoints.value = false
  scoreOrder.value = 'default'
  expandedQuestionIds.value = new Set()
  void initialLoad()
}, { immediate: true })

const details = computed(() => report.value?.details ?? [])
const weakQuestionIds = computed(() => new Set((report.value?.weakPoints ?? []).flatMap((point) => point.evidence)))
const hasSampleDimensions = computed(() => report.value?.dimensions == null)
const hasSampleStrengths = computed(() => report.value?.strengths == null)
const hasSampleImprovements = computed(() => report.value?.improvements == null)
const hasDemoContent = computed(() => hasSampleDimensions.value || hasSampleStrengths.value || hasSampleImprovements.value || !report.value?.headline)
const dimensions = computed(() => report.value?.dimensions ?? sampleDimensions)
const strengths = computed(() => report.value?.strengths ?? sampleStrengths)
const improvements = computed(() => report.value?.improvements ?? sampleImprovements)
const overallScore = computed(() => report.value?.overallScore == null ? null : Math.round(report.value.overallScore))
const ringOffset = computed(() => 339.292 * (1 - Math.max(0, Math.min(100, overallScore.value ?? 0)) / 100))
const sampleHeadline = '项目经验较扎实，基础机制与经历证据仍需补强'
const reportHeadline = computed(() => report.value?.headline || sampleHeadline)
const targetJob = computed(() => report.value?.sessionMeta?.targetJob || asQueryString(route.query.targetJob))
const createdAt = computed(() => report.value?.sessionMeta?.createTime || asQueryString(route.query.createTime))
const sampleInsufficient = computed(() => report.value?.overallScore == null)
const filteredDetails = computed(() => {
  let rows = details.value.filter((detail) => {
    if (categoryFilter.value !== '全部' && detail.category !== categoryFilter.value) return false
    if (onlyLowScore.value && !(detail.score !== null && detail.score <= 2)) return false
    if (onlyWeakPoints.value && !weakQuestionIds.value.has(detail.id)) return false
    return true
  })
  if (scoreOrder.value === 'ascending') {
    rows = [...rows].sort((left, right) => (left.score ?? 6) - (right.score ?? 6))
  } else if (scoreOrder.value === 'descending') {
    rows = [...rows].sort((left, right) => (right.score ?? -1) - (left.score ?? -1))
  }
  return rows
})

function asQueryString(value: unknown): string {
  if (Array.isArray(value)) return String(value[0] ?? '')
  return typeof value === 'string' ? value : ''
}

function dimensionTone(score: number): 'low' | 'mid' | 'high' {
  if (score < 50) return 'low'
  if (score <= 65) return 'mid'
  return 'high'
}

function scoreTone(score: number | null): 'low' | 'mid' | 'high' | 'none' {
  if (score === null) return 'none'
  if (score <= 2) return 'low'
  if (score === 3) return 'mid'
  return 'high'
}

function questionIndex(id: number): string {
  const index = details.value.findIndex((detail) => detail.id === id)
  return String(index + 1).padStart(2, '0')
}

function toggleQuestion(id: number): void {
  const next = new Set(expandedQuestionIds.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expandedQuestionIds.value = next
}

function flattenFollowups(nodes: ReportFollowupVO[], depth = 1): (ReportFollowupVO & { displayDepth: number })[] {
  return nodes.flatMap((node) => [
    { ...node, displayDepth: depth },
    ...flattenFollowups(node.followups ?? [], depth + 1),
  ])
}

function scrollToDetail(questionId: number): void {
  /** S3 evidence 溯源：滚动定位到逐题明细对应行 */
  const element = document.getElementById(`detail-${questionId}`)
  if (!element) return
  element.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'center' })
  highlightedQuestionId.value = questionId
  if (highlightTimer) clearTimeout(highlightTimer)
  highlightTimer = setTimeout(() => { highlightedQuestionId.value = null }, 1500)
}

function openReview(): void {
  void router.push('/review')
}

function repeatInterview(): void {
  void router.push({ path: '/interviews/new', query: resumeId.value ? { resumeId: String(resumeId.value) } : {} })
}

async function onRebuild(): Promise<void> {
  const id = interviewId.value
  const action = await ElMessageBox.confirm(
    '重新生成报告将再次调用大模型，确定吗？',
    '重新生成确认',
    {
      confirmButtonText: '重新生成',
      cancelButtonText: '取消',
      type: 'warning',
    },
  ).catch(() => null)
  if (action !== 'confirm' || interviewId.value !== id) return
  try {
    await rebuildReport(id)
    report.value = null
    phase.value = 'generating'
    poller.start()
  } catch {
    // The shared interceptor owns rebuild errors.
  }
}

function formatTime(value: string | null | undefined): string {
  return value ? value.replace('T', ' ').slice(0, 16) : '—'
}
</script>

<template>
  <div class="report-page">
    <header class="report-toolbar">
      <div class="report-toolbar__inner">
        <nav class="report-breadcrumb" aria-label="面包屑">
          <button type="button" @click="router.push('/interviews')">面试记录</button>
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
          <span>面试评估</span>
        </nav>
        <div class="report-toolbar__actions">
          <span v-if="hasDemoContent && phase === 'ready'" class="report-demo-mark"><i aria-hidden="true"></i>示例报告 · 演示数据</span>
          <button class="report-button report-button--quiet" type="button" @click="repeatInterview">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 12a9 9 0 1 0 3-6.7M3 4v5h5" /></svg>
            再面一次
          </button>
          <button class="report-button report-button--primary" type="button" @click="openReview">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
            去复习中心
          </button>
        </div>
      </div>
    </header>

    <main class="report-content">
      <div v-if="pageLoading" class="report-loading" aria-busy="true" aria-label="正在读取面试报告">
        <div class="report-skeleton report-skeleton--heading"></div>
        <div class="report-skeleton report-skeleton--assessment"></div>
        <div class="report-skeleton report-skeleton--section"></div>
      </div>

      <section v-else-if="phase === 'generating'" class="report-state" aria-live="polite">
        <span class="report-state__icon report-state__icon--loading" aria-hidden="true"><i></i><i></i><i></i></span>
        <h1>面试官正在整理本场评估</h1>
        <p>逐题评分已保存，整体评价与薄弱点还在生成中。</p>
        <div class="report-state__track"><i></i></div>
        <button v-if="pollFailed" class="report-button report-button--quiet" type="button" @click="pollRetry">重新连接</button>
      </section>

      <section v-else-if="phase === 'failed'" class="report-state report-state--failed" role="alert">
        <span class="report-state__icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 8v5M12 17h.01" /><circle cx="12" cy="12" r="9" /></svg>
        </span>
        <h1>本场报告未能生成</h1>
        <p>已保存的逐题评分不会丢失。你可以重新发起报告整理。</p>
        <button class="report-button report-button--primary" type="button" @click="onRebuild">重新生成报告</button>
      </section>

      <template v-else-if="phase === 'ready' && report">
        <header class="report-heading">
          <div>
            <h1>面试评估</h1>
            <p class="report-heading__meta">
              <span>{{ targetJob || `面试场次 ${interviewId}` }}</span>
              <i aria-hidden="true"></i>
              <span>本场 {{ report.totalCount ?? details.length }} 题</span>
              <i aria-hidden="true"></i>
              <span>{{ formatTime(createdAt) }}</span>
            </p>
          </div>
        </header>

        <aside v-if="hasDemoContent" class="report-demo-note" role="note">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9" /><path d="M12 11v5M12 8h.01" /></svg>
          <p><strong>当前接口已提供真实总分、整体评价、薄弱点与逐题点评。</strong> 多维评分、表现优势和改进示范中未由接口返回的部分使用演示数据，接入合同扩展后会自动替换。</p>
        </aside>

        <section class="report-assessment" aria-labelledby="assessment-title">
          <div class="report-assessment__top">
            <div class="report-assessment__copy">
              <p class="report-kicker"><i aria-hidden="true"></i>本场评估 <span v-if="!report.headline" class="report-sample-label">标题样例</span></p>
              <h2 id="assessment-title">{{ reportHeadline }}</h2>
              <p class="report-assessment__summary">{{ report.summary || '本场暂未生成整体评价。' }}</p>
            </div>
            <div class="report-score" :class="{ 'report-score--empty': overallScore === null }">
              <div class="report-score__ring" role="img" :aria-label="overallScore === null ? '本场样本不足，仅提供定性评价' : `本场得分 ${overallScore} 分`" :style="{ '--ring-offset': ringOffset }">
                <svg viewBox="0 0 128 128" aria-hidden="true">
                  <circle class="report-score__track" cx="64" cy="64" r="54" />
                  <circle class="report-score__progress" cx="64" cy="64" r="54" />
                </svg>
                <div class="report-score__center">
                  <strong>{{ overallScore ?? '—' }}</strong>
                  <span>{{ sampleInsufficient ? '仅定性评价' : '本场得分' }}</span>
                </div>
              </div>
              <span v-if="sampleInsufficient" class="report-score__caption">已评 {{ report.scoredCount ?? 0 }} / 共 {{ report.totalCount ?? details.length }} 题</span>
              <span v-else class="report-score__caption">综合表现</span>
            </div>
          </div>

          <div v-if="report.scoredCount !== null && report.totalCount !== null && report.scoredCount < report.totalCount" class="report-score-note">
            已评 {{ report.scoredCount }} / 共 {{ report.totalCount }} 题，未评分题已从总分计算中剔除。
          </div>

          <div class="report-dimensions">
            <div class="report-section-head report-section-head--compact">
              <h3>多维度评分</h3>
              <span>{{ hasSampleDimensions ? '示例维度 · 本场面试表现' : `本场 ${report.scoredCount ?? details.length} 题综合` }}</span>
            </div>
            <div v-if="dimensions.length" class="report-dimension-grid">
              <article v-for="dimension in dimensions" :key="dimension.id" class="report-dimension" :class="`tone-${dimensionTone(dimension.score)}`">
                <div class="report-dimension__top">
                  <strong>{{ dimension.name }}</strong>
                  <span>{{ dimension.score }}%</span>
                </div>
                <span class="report-dimension__track" aria-hidden="true"><i :style="{ width: `${Math.max(0, Math.min(100, dimension.score))}%` }"></i></span>
                <p>{{ dimension.note }}</p>
              </article>
            </div>
            <p v-else class="report-empty-inline">当前报告暂未提供多维评分。</p>
          </div>
        </section>

        <section class="report-panel report-strengths" aria-labelledby="strengths-title">
          <header class="report-section-head">
            <div class="report-section-head__title">
              <span class="report-section-icon report-section-icon--good" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"><path d="m5 12 4 4L19 6" /></svg>
              </span>
              <h2 id="strengths-title">表现优势</h2>
              <span v-if="hasSampleStrengths" class="report-sample-label">示例</span>
            </div>
            <span class="report-section-head__aside">{{ strengths.length }} 项稳定发挥</span>
          </header>
          <div v-if="strengths.length" class="report-strength-grid">
            <article v-for="strength in strengths" :key="strength.id" class="report-strength">
              <h3><i aria-hidden="true"></i>{{ strength.title }}</h3>
              <p>{{ strength.summary }}</p>
            </article>
          </div>
          <p v-else class="report-empty-inline">本次没有提炼出稳定发挥项。</p>
        </section>

        <section class="report-panel report-improvements" aria-labelledby="improvements-title">
          <header class="report-section-head">
            <div class="report-section-head__title">
              <span class="report-section-icon report-section-icon--warn" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="9" /><path d="M12 8v5M12 16h.01" /></svg>
              </span>
              <h2 id="improvements-title">改进建议</h2>
              <span v-if="hasSampleImprovements" class="report-sample-label">示例</span>
            </div>
            <span class="report-section-head__aside">本场改进重点 {{ improvements.length }} 项</span>
          </header>

          <div v-if="report.weakPoints?.length" class="report-weakpoints" aria-label="本场薄弱点">
            <span class="report-weakpoints__label">本场薄弱点</span>
            <span v-for="(point, index) in report.weakPoints" :key="`${point.category}-${index}`" class="report-weakpoint">
              <span>{{ point.category }}</span>{{ point.reason }}
            </span>
          </div>

          <div v-if="improvements.length" class="report-improvement-list">
            <article v-for="(item, index) in improvements" :key="item.id" class="report-improvement">
              <span class="report-improvement__number">{{ String(index + 1).padStart(2, '0') }}</span>
              <div class="report-improvement__body">
                <div class="report-improvement__title-row">
                  <h3>{{ item.title }}</h3>
                  <span class="report-priority" :class="`priority-${item.priority}`">{{ item.priority === 'high' ? '优先改进' : item.priority === 'medium' ? '继续加强' : '表达优化' }}</span>
                </div>
                <div class="report-improvement__segment report-improvement__segment--evidence">
                  <h4>本场表现依据</h4>
                  <blockquote>{{ item.evidenceSummary }}<span class="report-improvement__missing">需加强：{{ item.missing }}</span></blockquote>
                </div>
                <div class="report-improvement__segment report-improvement__segment--example">
                  <h4>AI 改进示范</h4>
                  <div><strong>{{ item.exampleHeading }}</strong><p>{{ item.exampleAnswer }}</p></div>
                </div>
                <button class="report-text-link" type="button" @click="openReview">
                  去复习中心练习
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6" /></svg>
                </button>
              </div>
            </article>
          </div>
          <p v-else class="report-empty-inline">本场没有需要优先处理的改进项。</p>
        </section>

        <section class="report-panel report-question-review" aria-labelledby="question-review-title">
          <header class="report-section-head report-question-review__heading">
            <div>
              <h2 id="question-review-title">逐题复盘</h2>
              <p>每题先看 AI 点评，展开查看回答、评分和追问记录。</p>
            </div>
            <span class="report-section-head__aside">{{ filteredDetails.length }} / {{ details.length }} 题</span>
          </header>

          <div class="report-filters" aria-label="筛选题目">
            <div class="report-category-filters" role="group" aria-label="按题型筛选">
              <button v-for="filter in (['全部', '八股', '项目', '场景', 'HR'] as CategoryFilter[])" :key="filter" type="button" :class="{ 'is-active': categoryFilter === filter }" :aria-pressed="categoryFilter === filter" @click="categoryFilter = filter">{{ filter }}</button>
            </div>
            <div class="report-question-filter-toggles" role="group" aria-label="附加筛选">
              <button type="button" :class="{ 'is-active': onlyLowScore }" :aria-pressed="onlyLowScore" @click="onlyLowScore = !onlyLowScore">只看低分</button>
              <button type="button" :class="{ 'is-active': onlyWeakPoints }" :aria-pressed="onlyWeakPoints" @click="onlyWeakPoints = !onlyWeakPoints">只看未掌握</button>
            </div>
            <label class="report-sort">
              <span>排序</span>
              <select v-model="scoreOrder" aria-label="逐题排序">
                <option value="default">默认顺序</option>
                <option value="ascending">分数从低到高</option>
                <option value="descending">分数从高到低</option>
              </select>
            </label>
          </div>

          <div v-if="filteredDetails.length" class="report-question-list">
            <article
              v-for="detail in filteredDetails"
              :id="`detail-${detail.id}`"
              :key="detail.id"
              class="report-question"
              :class="[{ 'is-expanded': expandedQuestionIds.has(detail.id), 'is-highlighted': highlightedQuestionId === detail.id }, `tone-${scoreTone(detail.score)}`]"
            >
              <button class="report-question__trigger" type="button" :aria-expanded="expandedQuestionIds.has(detail.id)" @click="toggleQuestion(detail.id)">
                <span class="report-question__index">{{ questionIndex(detail.id) }}</span>
                <span class="report-question__content">
                  <span class="report-question__tags">
                    <span class="report-question__tag">{{ detail.category }}</span>
                    <span v-for="tag in (detail.tags ?? [])" :key="tag" class="report-question__tag report-question__tag--topic">{{ tag }}</span>
                    <span class="report-question__tag report-question__tag--muted">难度 {{ detail.difficulty }}</span>
                    <span v-if="weakQuestionIds.has(detail.id)" class="report-question__tag report-question__tag--weak">需加强</span>
                  </span>
                  <strong class="report-question__title">{{ detail.question }}</strong>
                  <span class="report-question__gist"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 18h6M10 22h4M12 2a7 7 0 0 0-4 12.7V17h8v-2.3A7 7 0 0 0 12 2Z" /></svg><span><b>AI 点评</b>{{ detail.scoreComment || '本题暂无 AI 点评。' }}</span></span>
                </span>
                <span class="report-question__score" :class="`score-${scoreTone(detail.score)}`">
                  <strong>{{ detail.score === null ? '未评分' : `${detail.score.toFixed(1)} / 5.0` }}</strong>
                  <span v-if="detail.score !== null" class="report-question__score-track"><i :style="{ width: `${(detail.score / 5) * 100}%` }"></i></span>
                </span>
                <svg class="report-question__chevron" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m6 9 6 6 6-6" /></svg>
              </button>

              <div v-if="expandedQuestionIds.has(detail.id)" class="report-question__detail">
                <div class="report-question__answer-block">
                  <h4>你的回答</h4>
                  <p>{{ detail.userAnswer || '本题未作答。' }}</p>
                </div>
                <div class="report-question__answer-block report-question__answer-block--feedback">
                  <h4>AI 评价</h4>
                  <p>{{ detail.scoreComment || '本题暂无 AI 评价。' }}</p>
                </div>

                <div v-if="flattenFollowups(detail.followups ?? []).length" class="report-followups">
                  <h4>追问记录</h4>
                  <article v-for="followup in flattenFollowups(detail.followups ?? [])" :key="followup.id" class="report-followup" :style="{ '--depth': Math.min(followup.displayDepth, 3) }">
                    <div class="report-followup__heading">
                      <span>AI 追问 · 第 {{ followup.displayDepth }} 轮</span>
                      <span v-if="followup.score !== null">{{ followup.score }} / 5</span>
                    </div>
                    <p class="report-followup__question">{{ followup.question }}</p>
                    <p class="report-followup__answer"><strong>你的回答</strong>{{ followup.userAnswer || '未作答' }}</p>
                    <p class="report-followup__comment"><strong>AI 评价</strong>{{ followup.scoreComment || '暂无点评' }}</p>
                  </article>
                </div>

                <div v-if="detail.score !== null && detail.score <= 2" class="report-question__review-action">
                  <span><i aria-hidden="true"></i>低分题已自动纳入复习计划</span>
                  <button type="button" @click="openReview">去复习中心</button>
                </div>
              </div>
            </article>
          </div>
          <div v-else class="report-question-empty">
            <h3>{{ details.length ? '没有符合条件的题目' : '本场暂无逐题明细' }}</h3>
            <p>{{ details.length ? '调整筛选条件后再试。' : '逐题结果会在本场报告中展示。' }}</p>
            <button v-if="details.length" type="button" @click="categoryFilter = '全部'; onlyLowScore = false; onlyWeakPoints = false; scoreOrder = 'default'">清除筛选</button>
          </div>
        </section>

        <footer class="report-foot">
          已评 {{ report.scoredCount ?? 0 }} / 共 {{ report.totalCount ?? details.length }} 题 · 总分由系统本地算分，整体评价由 AI 生成
        </footer>
      </template>
    </main>
  </div>
</template>

<style scoped>
.report-page {
  min-height: 100%;
  background: #f8fafc;
  color: #17233b;
  font-family: var(--ai-font-sans);
}

.report-toolbar {
  position: sticky;
  z-index: 5;
  top: 0;
  border-bottom: 1px solid #e1e8f1;
  background: rgb(255 255 255 / 96%);
}

.report-toolbar__inner,
.report-content {
  width: 100%;
  max-width: 1160px;
  margin: 0 auto;
  padding-right: 32px;
  padding-left: 32px;
}

.report-toolbar__inner {
  display: flex;
  min-height: 68px;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
}

.report-breadcrumb,
.report-toolbar__actions,
.report-button {
  display: flex;
  align-items: center;
}

.report-breadcrumb { gap: 8px; color: #71819b; font-size: 12px; white-space: nowrap; }
.report-breadcrumb button { padding: 6px 0; border: 0; background: transparent; color: inherit; font: inherit; cursor: pointer; }
.report-breadcrumb button:hover { color: #2563eb; }
.report-breadcrumb svg { width: 14px; height: 14px; color: #9aa8bc; }
.report-breadcrumb span { color: #263650; font-weight: 600; }

.report-toolbar__actions { justify-content: flex-end; gap: 9px; }
.report-demo-mark { display: inline-flex; align-items: center; gap: 7px; margin-right: 7px; color: #60738f; font-size: 11px; white-space: nowrap; }
.report-demo-mark i { width: 6px; height: 6px; border-radius: 50%; background: #2563eb; }

.report-button {
  min-height: 38px;
  justify-content: center;
  gap: 7px;
  padding: 0 14px;
  border: 1px solid transparent;
  border-radius: 9px;
  font: inherit;
  font-size: 12px;
  font-weight: 650;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 160ms ease, border-color 160ms ease, color 160ms ease, transform 160ms ease;
}

.report-button svg { width: 15px; height: 15px; flex: 0 0 auto; }
.report-button:active { transform: translateY(1px); }
.report-button:focus-visible,
.report-breadcrumb button:focus-visible,
.report-text-link:focus-visible,
.report-category-filters button:focus-visible,
.report-question-filter-toggles button:focus-visible,
.report-sort select:focus-visible,
.report-question__trigger:focus-visible,
.report-question__review-action button:focus-visible { outline: 2px solid #2563eb; outline-offset: 3px; }

.report-button--quiet { border-color: #d9e2ef; background: #fff; color: #4c607d; }
.report-button--quiet:hover { border-color: #aac4ef; background: #f5f9ff; color: #1d4ed8; }
.report-button--primary { background: #2563eb; color: #fff; box-shadow: 0 3px 8px rgb(37 99 235 / 18%); }
.report-button--primary:hover { background: #1d4ed8; box-shadow: 0 5px 12px rgb(37 99 235 / 22%); }

.report-content { padding-top: 34px; padding-bottom: 70px; }
.report-heading { display: flex; align-items: flex-end; justify-content: space-between; gap: 24px; margin-bottom: 24px; }
.report-heading h1 { margin: 0; color: #17233b; font-size: 27px; font-weight: 730; line-height: 1.25; }
.report-heading__meta { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin: 8px 0 0; color: #637691; font-size: 12px; line-height: 1.5; }
.report-heading__meta i { width: 3px; height: 3px; border-radius: 50%; background: #a5b2c3; }

.report-demo-note { display: flex; align-items: flex-start; gap: 10px; padding: 12px 15px; margin: -7px 0 18px; border: 1px solid #cfe0ff; border-radius: 10px; background: #eff6ff; color: #3d5d88; }
.report-demo-note svg { width: 17px; height: 17px; flex: 0 0 auto; margin-top: 1px; color: #2563eb; }
.report-demo-note p { margin: 0; font-size: 12px; line-height: 1.65; }
.report-demo-note strong { color: #244b86; }

.report-assessment,
.report-panel {
  border: 1px solid #e0e8f2;
  border-radius: 15px;
  background: #fff;
  box-shadow: 0 8px 28px rgb(24 44 77 / 4%);
}

.report-assessment {
  position: relative;
  overflow: hidden;
  padding: 27px 28px 23px;
  background:
    radial-gradient(ellipse 55% 75% at 8% 0%, rgb(217 244 232 / 52%), transparent 76%),
    #fff;
  animation: report-arrive 440ms cubic-bezier(.2, .7, .25, 1) both;
}

.report-assessment__top { display: grid; grid-template-columns: minmax(0, 1fr) 150px; align-items: start; gap: 28px; }
.report-assessment__copy { max-width: 74ch; }
.report-kicker { display: flex; align-items: center; gap: 8px; margin: 0 0 11px; color: #138765; font-size: 12px; font-weight: 700; }
.report-kicker > i { width: 7px; height: 7px; border-radius: 50%; background: #12a47b; box-shadow: 0 0 0 3px rgb(18 164 123 / 12%); }
.report-assessment h2 { margin: 0; color: #17233b; font-size: 22px; font-weight: 730; line-height: 1.45; }
.report-assessment__summary { max-width: 74ch; margin: 10px 0 0; color: #647894; font-size: 13px; line-height: 1.9; white-space: pre-wrap; }
.report-sample-label { padding: 3px 7px; border-radius: 5px; background: #eff6ff; color: #486da5; font-size: 10px; font-weight: 600; }

.report-score { display: grid; justify-items: center; gap: 9px; padding-top: 2px; }
.report-score__ring { position: relative; width: 128px; aspect-ratio: 1; }
.report-score__ring svg { display: block; width: 100%; height: 100%; transform: rotate(-90deg); }
.report-score__track,
.report-score__progress { fill: none; stroke-width: 6; }
.report-score__track { stroke: #e5ebf4; }
.report-score__progress { stroke: #2563eb; stroke-linecap: round; stroke-dasharray: 339.292; stroke-dashoffset: var(--ring-offset); animation: report-ring-in 800ms cubic-bezier(.18, .72, .22, 1) both; }
.report-score--empty .report-score__progress { stroke: #b8c6d9; }
.report-score__center { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 2px; }
.report-score__center strong { color: #2563eb; font-size: 39px; font-weight: 750; line-height: 1; font-variant-numeric: tabular-nums; }
.report-score--empty .report-score__center strong { color: #7d8da5; }
.report-score__center span { color: #71819a; font-size: 10px; }
.report-score__caption { color: #667a96; font-size: 11px; white-space: nowrap; }
.report-score-note { margin-top: 7px; color: #71829a; font-size: 11px; }

.report-dimensions { padding-top: 21px; margin-top: 30px; border-top: 1px solid #e9eef5; }
.report-section-head { display: flex; align-items: center; justify-content: space-between; gap: 18px; }
.report-section-head h2,
.report-section-head h3 { margin: 0; color: #1b2a43; font-size: 16px; font-weight: 700; line-height: 1.4; }
.report-section-head--compact h3 { font-size: 14px; }
.report-section-head__title { display: flex; min-width: 0; align-items: center; gap: 10px; }
.report-section-head__aside { color: #8a9bb3; font-size: 11px; white-space: nowrap; }
.report-dimension-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 24px; margin-top: 19px; }
.report-dimension { min-width: 0; }
.report-dimension__top { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; }
.report-dimension__top strong { color: #273650; font-size: 12px; font-weight: 650; }
.report-dimension__top span { color: #138765; font-size: 13px; font-weight: 750; font-variant-numeric: tabular-nums; }
.report-dimension.tone-low .report-dimension__top span { color: #e65a36; }
.report-dimension.tone-mid .report-dimension__top span { color: #b96517; }
.report-dimension__track { display: block; height: 5px; overflow: hidden; margin-top: 9px; border-radius: 999px; background: #e8edf5; }
.report-dimension__track i { display: block; height: 100%; border-radius: inherit; background: #2863dd; animation: report-bar-in 720ms cubic-bezier(.2, .7, .25, 1) both; }
.report-dimension p { margin: 8px 0 0; color: #697c97; font-size: 11px; line-height: 1.5; }
.report-empty-inline { margin: 18px 0 2px; color: #7b8ca3; font-size: 12px; }

.report-panel { padding: 22px 25px 25px; margin-top: 22px; }
.report-section-icon { display: grid; width: 24px; height: 24px; flex: 0 0 auto; place-items: center; border-radius: 7px; }
.report-section-icon svg { width: 14px; height: 14px; }
.report-section-icon--good { background: #dcfce8; color: #15803d; }
.report-section-icon--warn { background: #fff4df; color: #c56c0d; }
.report-strength-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 30px; margin-top: 20px; }
.report-strength { min-width: 0; }
.report-strength h3 { display: flex; align-items: center; gap: 9px; margin: 0; color: #263650; font-size: 13px; font-weight: 700; }
.report-strength h3 i { width: 6px; height: 6px; border-radius: 50%; background: #10a278; }
.report-strength p { max-width: 68ch; margin: 9px 0 0; color: #687c97; font-size: 12px; line-height: 1.8; }
.report-improvements { padding-bottom: 29px; }
.report-weakpoints { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; padding: 13px 0 2px; margin-top: 14px; border-top: 1px solid #edf1f6; }
.report-weakpoints__label { color: #7c8da4; font-size: 11px; }
.report-weakpoint { display: inline-flex; align-items: center; gap: 6px; max-width: 100%; padding: 5px 9px; border: 0; border-radius: 5px; background: #fff2eb; color: #a54926; font: inherit; font-size: 11px; text-align: left; }
.report-weakpoint span { color: #7c8da4; font-size: 10px; white-space: nowrap; }

.report-improvement-list { position: relative; display: grid; gap: 27px; margin-top: 25px; }
.report-improvement-list::before { position: absolute; top: 18px; bottom: 25px; left: 14px; width: 1px; background: #e2e8f1; content: ''; }
.report-improvement { position: relative; display: grid; grid-template-columns: 30px minmax(0, 1fr); gap: 12px; }
.report-improvement__number { z-index: 1; display: grid; width: 24px; height: 24px; place-items: center; border: 1px solid #d8e1ed; border-radius: 50%; background: #fff; color: #71839c; font-size: 9px; font-weight: 700; font-variant-numeric: tabular-nums; }
.report-improvement__body { min-width: 0; padding-bottom: 1px; }
.report-improvement__title-row { display: flex; align-items: baseline; flex-wrap: wrap; gap: 9px; }
.report-improvement__title-row h3 { margin: 2px 0 0; color: #1f2d45; font-size: 14px; font-weight: 700; line-height: 1.5; }
.report-priority { padding: 3px 7px; border-radius: 5px; font-size: 10px; font-weight: 650; }
.priority-high { background: #fff0e9; color: #b54e2b; }
.priority-medium { background: #fff6e4; color: #966315; }
.priority-low { background: #edf5ff; color: #3b67a8; }
.report-improvement__segment { max-width: 76ch; margin-top: 14px; }
.report-improvement__segment h4 { margin: 0 0 7px; color: #71819a; font-size: 11px; font-weight: 700; }
.report-improvement__segment h4 span { color: #8e9cb0; font-weight: 500; }
.report-improvement__segment--evidence blockquote { margin: 0; padding: 8px 0 8px 13px; border-left: 3px solid #cbd6e5; color: #667992; font-size: 12px; font-style: italic; line-height: 1.8; white-space: pre-wrap; }
.report-improvement__missing { display: block; margin-top: 5px; color: #74849a; font-style: normal; }
.report-improvement__segment--example > div { padding: 10px 13px; border-left: 3px solid #80a9ed; background: #f3f7ff; color: #4f6484; font-size: 12px; line-height: 1.8; }
.report-improvement__segment--example strong { color: #375881; font-weight: 700; }
.report-improvement__segment--example p { margin: 3px 0 0; white-space: pre-wrap; }
.report-text-link { display: inline-flex; align-items: center; gap: 6px; padding: 0; margin-top: 10px; border: 0; background: transparent; color: #2563eb; font: inherit; font-size: 11px; font-weight: 650; cursor: pointer; }
.report-text-link svg { width: 14px; height: 14px; transition: transform 150ms ease; }
.report-text-link:hover { color: #174fca; }
.report-text-link:hover svg { transform: translateX(3px); }

.report-question-review { padding: 22px 25px 10px; }
.report-question-review__heading { align-items: flex-end; }
.report-question-review__heading p { margin: 5px 0 0; color: #798aa1; font-size: 11px; line-height: 1.5; }
.report-filters { display: flex; flex-wrap: wrap; align-items: center; gap: 12px 18px; padding: 16px 0; margin-top: 13px; border-bottom: 1px solid #e9eef5; }
.report-category-filters,
.report-question-filter-toggles { display: flex; flex-wrap: wrap; gap: 5px; }
.report-category-filters button,
.report-question-filter-toggles button { min-height: 30px; padding: 0 10px; border: 0; border-radius: 6px; background: transparent; color: #677b96; font: inherit; font-size: 11px; cursor: pointer; transition: background-color 140ms ease, color 140ms ease; }
.report-category-filters button:hover,
.report-question-filter-toggles button:hover { background: #f0f5fb; color: #2d4f80; }
.report-category-filters button.is-active { background: #eaf2ff; color: #2058b1; font-weight: 650; }
.report-question-filter-toggles button { border: 1px solid #e2e8f1; background: #fff; }
.report-question-filter-toggles button.is-active { border-color: #b6cdf3; background: #eef5ff; color: #2058b1; }
.report-sort { display: inline-flex; align-items: center; gap: 7px; margin-left: auto; color: #798aa1; font-size: 11px; }
.report-sort select { min-height: 30px; padding: 0 25px 0 8px; border: 1px solid #e2e8f1; border-radius: 6px; background: #fff; color: #445975; font: inherit; font-size: 11px; }
.report-question-list { display: grid; }
.report-question { scroll-margin-top: 84px; border-bottom: 1px solid #edf1f6; transition: background-color 220ms ease; }
.report-question:last-child { border-bottom: 0; }
.report-question.is-highlighted { background: #eef5ff; animation: report-highlight 1.5s ease both; }
.report-question__trigger { display: grid; width: 100%; grid-template-columns: 28px minmax(0, 1fr) 96px 20px; align-items: center; gap: 12px; padding: 14px 2px; border: 0; background: transparent; color: inherit; text-align: left; cursor: pointer; }
.report-question__trigger:hover .report-question__title { color: #1d4ed8; }
.report-question__index { align-self: start; padding-top: 4px; color: #b7c2d1; font-size: 11px; font-weight: 650; font-variant-numeric: tabular-nums; }
.report-question__content { display: grid; min-width: 0; gap: 6px; }
.report-question__tags { display: flex; flex-wrap: wrap; gap: 5px; }
.report-question__tag { padding: 3px 7px; border-radius: 4px; background: #edf4ff; color: #315f9f; font-size: 10px; line-height: 1.2; }
.report-question__tag--muted { background: #f3f5f8; color: #73829a; }
.report-question__tag--topic { background: #e9f6f1; color: #287359; }
.report-question__tag--weak { background: #fff0e9; color: #b54e2b; }
.report-question__title { color: #263650; font-size: 13px; font-weight: 700; line-height: 1.55; transition: color 140ms ease; }
.report-question__gist { display: flex; align-items: flex-start; gap: 6px; color: #74849a; font-size: 11px; line-height: 1.6; }
.report-question__gist svg { width: 14px; height: 14px; flex: 0 0 auto; margin-top: 1px; color: #d08b29; }
.report-question__gist b { margin-right: 5px; color: #60738e; font-weight: 700; }
.report-question__score { display: grid; justify-items: end; gap: 6px; color: #425876; font-size: 12px; font-variant-numeric: tabular-nums; white-space: nowrap; }
.report-question__score strong { font-weight: 700; }
.report-question__score.score-low { color: #d3523b; }
.report-question__score.score-mid { color: #b8751b; }
.report-question__score.score-high { color: #168264; }
.report-question__score.score-none { color: #8090a5; font-size: 11px; }
.report-question__score-track { display: block; width: 64px; height: 3px; overflow: hidden; border-radius: 999px; background: #edf0f4; }
.report-question__score-track i { display: block; height: 100%; border-radius: inherit; background: #9aa8bb; }
.report-question__chevron { width: 17px; height: 17px; color: #8c9bb0; transition: transform 160ms ease; }
.report-question.is-expanded .report-question__chevron { transform: rotate(180deg); }
.report-question__detail { display: grid; gap: 14px; padding: 0 34px 18px 42px; animation: report-detail-in 180ms ease both; }
.report-question__answer-block h4,
.report-followups > h4 { margin: 0 0 5px; color: #77879c; font-size: 10px; font-weight: 700; }
.report-question__answer-block p { max-width: 78ch; margin: 0; color: #435875; font-size: 12px; line-height: 1.8; white-space: pre-wrap; }
.report-question__answer-block--feedback p { color: #546b88; }
.report-followups { display: grid; gap: 10px; padding-top: 12px; border-top: 1px solid #edf1f6; }
.report-followup { min-width: 0; padding: 10px 13px; margin-left: calc((var(--depth) - 1) * 18px); border-radius: 7px; background: #f7f9fc; }
.report-followup__heading { display: flex; justify-content: space-between; gap: 10px; color: #3e6ba7; font-size: 10px; font-weight: 650; }
.report-followup__question { margin: 6px 0 0; color: #30435f; font-size: 12px; font-weight: 650; line-height: 1.6; }
.report-followup__answer,
.report-followup__comment { margin: 7px 0 0; color: #637792; font-size: 11px; line-height: 1.7; white-space: pre-wrap; }
.report-followup__answer strong,
.report-followup__comment strong { display: inline-block; margin-right: 8px; color: #8492a5; font-size: 10px; }
.report-question__review-action { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; padding: 10px 12px; border-radius: 7px; background: #f0faf5; color: #347554; font-size: 11px; }
.report-question__review-action span { display: inline-flex; align-items: center; gap: 7px; }
.report-question__review-action span i { width: 6px; height: 6px; border-radius: 50%; background: #2b9b69; }
.report-question__review-action button { padding: 3px 0; border: 0; background: transparent; color: #2368bd; font: inherit; font-size: 11px; font-weight: 650; cursor: pointer; }
.report-question-empty { display: grid; justify-items: center; padding: 38px 20px; text-align: center; }
.report-question-empty h3 { margin: 0; color: #374a65; font-size: 14px; }
.report-question-empty p { margin: 6px 0 14px; color: #8391a5; font-size: 11px; }
.report-question-empty button { padding: 5px 10px; border: 1px solid #d7e2f0; border-radius: 6px; background: #fff; color: #3867a8; font: inherit; font-size: 11px; cursor: pointer; }
.report-foot { margin-top: 17px; color: #8b98aa; font-size: 10px; line-height: 1.6; text-align: center; }

.report-state { display: grid; justify-items: center; max-width: 540px; padding: 64px 28px; margin: 50px auto; border: 1px solid #e0e8f2; border-radius: 14px; background: #fff; text-align: center; box-shadow: 0 8px 28px rgb(24 44 77 / 4%); }
.report-state__icon { display: grid; width: 46px; height: 46px; place-items: center; border-radius: 13px; background: #fff2e9; color: #c56722; }
.report-state__icon svg { width: 23px; height: 23px; }
.report-state h1 { margin: 15px 0 0; color: #1e2d44; font-size: 18px; }
.report-state > p { margin: 7px 0 0; color: #71829a; font-size: 12px; line-height: 1.7; }
.report-state > .report-button { margin-top: 18px; }
.report-state__icon--loading { display: flex; gap: 4px; align-items: center; justify-content: center; background: #edf4ff; }
.report-state__icon--loading i { width: 5px; height: 5px; border-radius: 50%; background: #3475dc; animation: report-pulse 900ms ease-in-out infinite alternate; }
.report-state__icon--loading i:nth-child(2) { animation-delay: 160ms; }
.report-state__icon--loading i:nth-child(3) { animation-delay: 320ms; }
.report-state__track { width: min(100%, 260px); height: 4px; overflow: hidden; margin-top: 22px; border-radius: 999px; background: #e7edf6; }
.report-state__track i { display: block; width: 34%; height: 100%; border-radius: inherit; background: #3779e2; animation: report-indeterminate 1.5s ease-in-out infinite; }

.report-loading { display: grid; gap: 18px; }
.report-skeleton { border-radius: 12px; background: linear-gradient(100deg, #fff 20%, #edf3fa 42%, #fff 60%); background-size: 220% 100%; animation: report-shimmer 1.4s ease-in-out infinite; }
.report-skeleton--heading { height: 76px; }
.report-skeleton--assessment { height: 420px; }
.report-skeleton--section { height: 240px; }

.report-page ::selection { background: #cfe0ff; color: #17233b; }

@keyframes report-arrive { from { opacity: 0; transform: translateY(7px); } to { opacity: 1; transform: translateY(0); } }
@keyframes report-ring-in { from { stroke-dashoffset: 339.292; } to { stroke-dashoffset: var(--ring-offset); } }
@keyframes report-bar-in { from { transform: scaleX(0); transform-origin: left; } to { transform: scaleX(1); transform-origin: left; } }
@keyframes report-detail-in { from { opacity: 0; transform: translateY(-4px); } to { opacity: 1; transform: translateY(0); } }
@keyframes report-highlight { 0%, 100% { background-color: transparent; } 25%, 65% { background-color: #eef5ff; } }
@keyframes report-pulse { to { opacity: .3; transform: scale(.82); } }
@keyframes report-indeterminate { from { transform: translateX(-130%); } to { transform: translateX(330%); } }
@keyframes report-shimmer { to { background-position: -220% 0; } }

@media (max-width: 940px) {
  .report-toolbar__inner,
  .report-content { padding-right: 24px; padding-left: 24px; }
  .report-demo-mark { display: none; }
  .report-dimension-grid { gap: 17px; }
}

@media (max-width: 700px) {
  .report-toolbar__inner { min-height: 62px; gap: 10px; }
  .report-breadcrumb { gap: 4px; font-size: 11px; }
  .report-toolbar__actions { gap: 6px; }
  .report-button { min-height: 35px; gap: 5px; padding: 0 9px; font-size: 11px; }
  .report-button svg { width: 13px; height: 13px; }
  .report-content { padding-top: 25px; }
  .report-heading { align-items: flex-start; flex-direction: column; gap: 5px; margin-bottom: 18px; }
  .report-heading h1 { font-size: 23px; }
  .report-assessment { padding: 21px 19px 20px; }
  .report-assessment__top { grid-template-columns: minmax(0, 1fr) 112px; gap: 12px; }
  .report-assessment h2 { font-size: 18px; }
  .report-assessment__summary { font-size: 12px; line-height: 1.8; }
  .report-score__ring { width: 104px; }
  .report-score__center strong { font-size: 32px; }
  .report-score__center span { font-size: 9px; }
  .report-score__caption { font-size: 9px; }
  .report-dimensions { margin-top: 22px; }
  .report-dimension-grid { grid-template-columns: minmax(0, 1fr); gap: 14px; margin-top: 15px; }
  .report-panel { padding: 19px 18px 20px; margin-top: 17px; }
  .report-strength-grid { grid-template-columns: minmax(0, 1fr); gap: 18px; }
  .report-improvement-list { gap: 24px; }
  .report-filters { align-items: flex-start; gap: 9px; }
  .report-category-filters { width: 100%; }
  .report-question-filter-toggles { flex: 1; }
  .report-sort { margin-left: auto; }
  .report-question-review { padding-right: 16px; padding-left: 16px; }
  .report-question__trigger { grid-template-columns: 22px minmax(0, 1fr) 72px 16px; gap: 7px; padding: 13px 0; }
  .report-question__title { font-size: 12px; }
  .report-question__score { font-size: 10px; }
  .report-question__score-track { width: 48px; }
  .report-question__detail { padding-right: 8px; padding-left: 28px; }
  .report-followup { margin-left: calc((var(--depth) - 1) * 10px); }
}

@media (max-width: 440px) {
  .report-toolbar__inner,
  .report-content { padding-right: 16px; padding-left: 16px; }
  .report-toolbar__inner { align-items: flex-start; flex-direction: column; padding-top: 10px; padding-bottom: 10px; }
  .report-toolbar__actions { width: 100%; justify-content: flex-end; }
  .report-assessment__top { grid-template-columns: minmax(0, 1fr); }
  .report-score { grid-template-columns: 70px 1fr; justify-items: start; align-items: center; gap: 10px; margin-top: 7px; }
  .report-score__ring { width: 70px; }
  .report-score__center strong { font-size: 23px; }
  .report-score__center span { font-size: 7px; }
  .report-score__caption { align-self: center; font-size: 11px; }
  .report-question__trigger { grid-template-columns: 20px minmax(0, 1fr) 60px 14px; gap: 5px; }
  .report-question__score { font-size: 9px; }
  .report-question__score-track { width: 40px; }
  .report-question__tags { gap: 4px; }
  .report-question__tag { padding: 3px 5px; font-size: 9px; }
}

@media (prefers-reduced-motion: reduce) {
  .report-page *,
  .report-page *::before,
  .report-page *::after { animation-duration: .01ms !important; animation-iteration-count: 1 !important; scroll-behavior: auto !important; transition-duration: .01ms !important; }
}
</style>
