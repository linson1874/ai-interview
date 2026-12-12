<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { createResumeAnalysis, getResume, getResumeAnalysis, getResumeAnalyses } from '@/api/resume'
import type { ResumeDetailVO } from '@/types/api'

type Priority = 'high' | 'medium' | 'low'
type AnalysisDimension = {
  id: string
  name: string
  score: number | null
  maxScore: number
  note: string
}
type AnalysisIssue = {
  id: string
  priority: Priority
  title: string
  sourceText: string | null
  sourceLocation: { page?: number | null; section?: string | null; paragraph?: number | null } | null
  reason: string
  suggestion: string
}
type AnalysisReportView = {
  score: number
  assessment: string
  headline: string
  summary: string
  highlights: string[]
  dimensions: AnalysisDimension[]
  issues: AnalysisIssue[]
  generatedAt?: string
}

const route = useRoute()
const router = useRouter()
const resume = ref<ResumeDetailVO | null>(null)
const resumeLoading = ref(true)
const resumeLoadError = ref(false)

const analysisId = ref<number | null>(null)
const analysisStatus = ref<string>('IDLE')
const analysisProgress = ref(0)
const analysisProgressPercent = computed(() => Math.min(100, Math.max(0, Number(analysisProgress.value) || 0)))
const analysisProgressMessage = computed(() => {
  const p = analysisProgressPercent.value
  if (analysisStatus.value === 'QUEUED') return '分析任务已排队，准备开始'
  if (analysisStatus.value === 'ANALYZING') {
    if (p < 30) return '正在解析简历文本结构'
    if (p < 60) return 'AI 正在提取关键经历与技能证据'
    if (p < 85) return '正在逐项比对岗位匹配度与证据完整度'
    return '正在整理四维评分与改进建议'
  }
  return '正在准备分析任务'
})
const analysisError = ref<string | null>(null)
const report = ref<AnalysisReportView | null>(null)
const analysisLoading = ref(false)

const resumeId = computed(() => Number(route.params.id))
let resumeRequestVersion = 0
let analysisRequestVersion = 0
let pollTimer: ReturnType<typeof setTimeout> | null = null

const reportView = computed<AnalysisReportView | null>(() => report.value)

const priorityGroups = computed(() => {
  const issues = reportView.value?.issues ?? []
  return [
    { key: 'high' as const, label: '高优先级', items: issues.filter((issue) => issue.priority === 'high') },
    { key: 'medium' as const, label: '中优先级', items: issues.filter((issue) => issue.priority === 'medium') },
    { key: 'low' as const, label: '低优先级', items: issues.filter((issue) => issue.priority === 'low') },
  ]
})

const overallTone = computed(() => scoreTone(reportView.value?.score ?? 0))
const radar = computed(() => {
  const dimensions = reportView.value?.dimensions ?? []
  const cx = 300
  const cy = 218
  const radius = 126
  const count = Math.max(dimensions.length, 1)
  const point = (index: number, amount: number) => {
    const angle = -Math.PI / 2 + (index * 2 * Math.PI) / count
    return { x: cx + radius * amount * Math.cos(angle), y: cy + radius * amount * Math.sin(angle) }
  }
  const points = (scale: number) => dimensions.map((_, index) => point(index, scale))
  const polygon = (coordinates: { x: number; y: number }[]) => coordinates.map(({ x, y }) => `${x.toFixed(1)},${y.toFixed(1)}`).join(' ')
  const axes = dimensions.map((_, index) => ({ ...point(index, 1), x1: cx, y1: cy }))
  const values = dimensions.map((dimension, index) => point(index, (dimension.score == null ? 0 : dimension.score) / Math.max(dimension.maxScore, 1)))
  const labels = dimensions.map((dimension, index) => {
    const label = point(index, 1.36)
    return {
      ...dimension,
      x: label.x,
      y: label.y,
      anchor: index === 1 ? 'start' : index === 3 ? 'end' : 'middle',
      labelY: index === 2 ? label.y - 3 : label.y - 6,
      valueY: index === 2 ? label.y + 17 : label.y + 16,
      tone: scoreTone(Math.round(((dimension.score == null ? 0 : dimension.score) / Math.max(dimension.maxScore, 1)) * 100)),
    }
  })
  return {
    rings: [0.25, 0.5, 0.75, 1].map((scale) => polygon(points(scale))),
    axes,
    area: polygon(values),
    values,
    labels,
  }
})

const radarView = computed(() => radar.value)
const showReport = computed(() => analysisStatus.value === 'SUCCEEDED' && !!reportView.value)
const showPending = computed(() => ['QUEUED', 'ANALYZING'].includes(analysisStatus.value) || analysisLoading.value)
const showFailed = computed(() => analysisStatus.value === 'FAILED')

function scoreTone(score: number): 'low' | 'mid' | 'high' {
  if (score < 60) return 'low'
  if (score <= 80) return 'mid'
  return 'high'
}

function formatCreatedAt(value: string): string {
  const normalized = value.replace('T', ' ')
  return normalized.length > 16 ? normalized.slice(0, 16) : normalized
}

function formatSourceLocation(issue: AnalysisIssue): string {
  const loc = issue.sourceLocation
  if (!loc) return ''
  const parts: string[] = []
  if (loc.page != null) parts.push(`第 ${loc.page} 页`)
  if (loc.section) parts.push(loc.section)
  if (loc.paragraph != null) parts.push(`第 ${loc.paragraph} 段`)
  return parts.join(' · ')
}

function clearPollTimer(): void {
  if (pollTimer) {
    clearTimeout(pollTimer)
    pollTimer = null
  }
}

function mapReport(raw: any): AnalysisReportView {
  return {
    score: Number(raw?.totalScore ?? 0),
    assessment: String(raw?.assessment ?? ''),
    headline: String(raw?.headline ?? ''),
    summary: String(raw?.summary ?? ''),
    highlights: Array.isArray(raw?.highlights) ? raw.highlights.map((x: any) => String(x)) : [],
    dimensions: Array.isArray(raw?.dimensions)
      ? raw.dimensions.map((d: any) => ({
          id: String(d.id),
          name: String(d.name),
          score: d.score == null ? null : Number(d.score),
          maxScore: Number(d.maxScore ?? 0),
          note: String(d.note ?? ''),
        }))
      : [],
    issues: Array.isArray(raw?.issues)
      ? raw.issues.map((i: any) => ({
          id: String(i.id),
          priority: (i.priority ?? 'medium') as Priority,
          title: String(i.title ?? ''),
          sourceText: i.sourceText ? String(i.sourceText) : null,
          sourceLocation: i.sourceLocation ?? null,
          reason: String(i.reason ?? ''),
          suggestion: String(i.suggestion ?? ''),
        }))
      : [],
    generatedAt: raw?.generatedAt ? String(raw.generatedAt) : undefined,
  }
}

async function pollAnalysis(currentAnalysisId: number, requestVersion: number): Promise<void> {
  clearPollTimer()
  try {
    const task = await getResumeAnalysis(currentAnalysisId)
    if (requestVersion !== analysisRequestVersion) return
    analysisStatus.value = task.status
    analysisProgress.value = Number(task.progress ?? 0)
    if (task.status === 'SUCCEEDED' && task.report) {
      report.value = mapReport(task.report)
      analysisError.value = null
      analysisLoading.value = false
      return
    }
    if (task.status === 'FAILED') {
      analysisError.value = task.failureMessage || '分析失败，请重试'
      analysisLoading.value = false
      return
    }
    pollTimer = setTimeout(() => {
      void pollAnalysis(currentAnalysisId, requestVersion)
    }, 2000)
  } catch (e: any) {
    if (requestVersion !== analysisRequestVersion) return
    analysisStatus.value = 'FAILED'
    analysisError.value = e?.response?.data?.msg || '分析状态获取失败'
    analysisLoading.value = false
  }
}

async function startOrResumeAnalysis(forceCreate = false): Promise<void> {
  const requestedResumeId = resumeId.value
  if (!Number.isSafeInteger(requestedResumeId) || requestedResumeId <= 0) return

  const requestVersion = ++analysisRequestVersion
  clearPollTimer()
  analysisLoading.value = true
  analysisError.value = null
  report.value = null

  try {
    let id = forceCreate ? null : Number(route.query.analysisId)
    if (!Number.isSafeInteger(id) || !id || id <= 0) {
      // 优先复用已成功的分析任务
      const list = await getResumeAnalyses(requestedResumeId).catch(() => [])
      const succeeded = list.find((t: any) => t.status === 'SUCCEEDED')
      if (succeeded) {
        id = succeeded.analysisId
        await router.replace({ path: route.path, query: { ...route.query, analysisId: String(id) } })
      } else {
        const created = await createResumeAnalysis(requestedResumeId)
        id = created.analysisId
        if (requestVersion !== analysisRequestVersion) return
        await router.replace({ path: route.path, query: { ...route.query, analysisId: String(id) } })
      }
    }
    if (id == null || !Number.isSafeInteger(id) || id <= 0) {
      throw new Error('分析任务创建失败')
    }
    analysisId.value = id
    analysisStatus.value = 'QUEUED'
    analysisProgress.value = 0
    await pollAnalysis(id, requestVersion)
  } catch (e: any) {
    if (requestVersion !== analysisRequestVersion) return
    analysisStatus.value = 'FAILED'
    analysisError.value = e?.response?.data?.msg || '无法创建分析任务'
    analysisLoading.value = false
  }
}

async function loadResume(): Promise<void> {
  const requestVersion = ++resumeRequestVersion
  const requestedResumeId = resumeId.value
  resume.value = null
  if (!Number.isSafeInteger(requestedResumeId) || requestedResumeId <= 0) {
    resumeLoadError.value = true
    resumeLoading.value = false
    return
  }
  resumeLoading.value = true
  resumeLoadError.value = false
  try {
    const result = await getResume(requestedResumeId)
    if (requestVersion === resumeRequestVersion) {
      resume.value = result
      void startOrResumeAnalysis(false)
    }
  } catch {
    if (requestVersion === resumeRequestVersion) resumeLoadError.value = true
  } finally {
    if (requestVersion === resumeRequestVersion) resumeLoading.value = false
  }
}

function returnToResumes(): void {
  void router.push('/resumes')
}

function startInterview(): void {
  if (!resume.value) return
  void router.push({ path: '/interviews/new', query: { resumeId: String(resume.value.id) } })
}

function retryAnalysis(): void {
  void startOrResumeAnalysis(true)
}

watch(resumeId, () => void loadResume(), { immediate: true })
onBeforeUnmount(() => {
  analysisRequestVersion += 1
  clearPollTimer()
})
</script>

<template>
  <section class="analysis-workspace" aria-labelledby="analysis-title">
    <header class="analysis-topbar">
      <div class="analysis-topbar__inner">
        <div class="analysis-topbar__copy">
          <h1 id="analysis-title">简历分析</h1>
          <p>基于岗位目标，看看这份简历哪里站得住、哪里还需要补证据。</p>
        </div>
        <div class="analysis-topbar__actions">
          <button class="analysis-button analysis-button--quiet" type="button" @click="returnToResumes">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M19 12H5M12 19l-7-7 7-7" /></svg>
            返回简历列表
          </button>
          <button class="analysis-button analysis-button--primary" type="button" :disabled="!resume" @click="startInterview">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" aria-hidden="true"><path d="m6 4 14 8-14 8V4Z" /></svg>
            去模拟面试
          </button>
        </div>
      </div>
    </header>

    <main class="analysis-content">
      <div v-if="resumeLoading" class="analysis-content__inner" aria-busy="true" aria-label="正在读取简历档案">
        <div class="analysis-skeleton analysis-skeleton--file"></div>
        <div class="analysis-skeleton analysis-skeleton--verdict"></div>
        <div class="analysis-skeleton analysis-skeleton--chart"></div>
      </div>

      <div v-else-if="resumeLoadError || !resume" class="analysis-content__inner">
        <section class="analysis-state" role="alert">
          <span class="analysis-state__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 8v5M12 17h.01" /><circle cx="12" cy="12" r="9" /></svg>
          </span>
          <h2>没有找到这份简历</h2>
          <p>简历可能已删除，或当前账号没有访问权限。</p>
          <button class="analysis-button analysis-button--primary" type="button" @click="returnToResumes">返回简历列表</button>
        </section>
      </div>

      <div v-else class="analysis-content__inner">
        <section class="analysis-resume-bar" aria-label="当前简历">
          <span class="analysis-resume-bar__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" /><path d="M14 2v6h6" /></svg>
          </span>
          <div class="analysis-resume-bar__copy">
            <strong>{{ resume.originalFilename || resume.realName || '文档简历' }}</strong>
            <span>{{ resume.targetJob || '未识别求职意向' }} <i aria-hidden="true">·</i> {{ resume.documentFormat || resume.sourceType || 'DOCUMENT' }}</span>
          </div>
          <span class="analysis-resume-bar__date">创建于 {{ formatCreatedAt(resume.createTime) }}</span>
        </section>

        <section v-if="showPending" class="analysis-state analysis-state--pending" aria-live="polite" aria-busy="true">
          <span class="analysis-state__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 2v4M12 18v4M4.9 4.9l2.8 2.8M16.3 16.3l2.8 2.8M2 12h4M18 12h4M4.9 19.1l2.8-2.8M16.3 7.7l2.8-2.8" /></svg>
          </span>
          <h2>正在分析简历</h2>
          <p class="analysis-state__message">{{ analysisProgressMessage }}</p>
          <div class="analysis-progress">
            <div class="analysis-progress__labels">
              <span>分析进度</span>
              <strong>{{ analysisProgressPercent }}%</strong>
            </div>
            <div
              class="analysis-progress__track"
              role="progressbar"
              :aria-valuenow="analysisProgressPercent"
              aria-valuemin="0"
              aria-valuemax="100"
              :aria-label="`简历分析进度 ${analysisProgressPercent}%`"
            >
              <span :style="{ width: `${analysisProgressPercent}%` }"></span>
            </div>
          </div>
        </section>

        <section v-else-if="showFailed" class="analysis-state" role="alert">
          <span class="analysis-state__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 8v5M12 17h.01" /><circle cx="12" cy="12" r="9" /></svg>
          </span>
          <h2>分析失败</h2>
          <p>{{ analysisError || '请稍后重试' }}</p>
          <button class="analysis-button analysis-button--primary" type="button" @click="retryAnalysis">重新分析</button>
        </section>

        <template v-else-if="showReport && reportView">
        <section class="analysis-verdict" aria-label="核心评价">
          <div class="analysis-verdict__top">
            <div class="analysis-score" role="img" :aria-label="`综合评分 ${reportView.score} 分，满分 100 分`">
              <div class="analysis-score__row">
                <span class="analysis-score__label">综合评分</span>
                <strong class="analysis-score__number" :class="`tone-${overallTone}`">{{ reportView.score }}</strong>
                <span class="analysis-score__denominator">/ 100</span>
              </div>
              <span class="analysis-score__track"><i :style="{ '--score-fill': `${reportView.score}%` }"></i></span>
            </div>
            <span class="analysis-assessment">{{ reportView.assessment }}</span>
          </div>

          <h2>{{ reportView.headline }}</h2>
          <p class="analysis-verdict__summary">{{ reportView.summary }}</p>
          <p class="analysis-verdict__meta">{{ reportView.generatedAt ? `生成于 ${reportView.generatedAt}` : '分析已完成' }} · 评分评价简历材料的呈现与证据完整度，不代表候选人真实能力</p>

          <div class="analysis-highlights">
            <h3>优势亮点</h3>
            <div class="analysis-highlight-list">
              <span v-for="highlight in reportView.highlights" :key="highlight">{{ highlight }}</span>
            </div>
          </div>
        </section>

        <section class="analysis-dimensions" aria-labelledby="dimensions-title">
          <header class="analysis-section-head">
            <h2 id="dimensions-title">多维度评分</h2>
            <span>四维评分 · 各维度按对应满分计算</span>
          </header>

          <div class="analysis-radar-wrap">
            <svg class="analysis-radar" viewBox="0 0 600 440" role="img" aria-label="四维度评分雷达图">
              <polygon v-for="(ring, index) in radarView.rings" :key="`ring-${index}`" class="analysis-radar__grid" :points="ring" />
              <line v-for="(axis, index) in radarView.axes" :key="`axis-${index}`" class="analysis-radar__axis" :x1="axis.x1" :y1="axis.y1" :x2="axis.x" :y2="axis.y" />
              <polygon class="analysis-radar__area" :points="radarView.area" />
              <circle v-for="(point, index) in radarView.values" :key="`point-${index}`" class="analysis-radar__point" :cx="point.x" :cy="point.y" r="6">
                <title>{{ reportView.dimensions[index]?.name }} {{ reportView.dimensions[index]?.score }} / {{ reportView.dimensions[index]?.maxScore }}</title>
              </circle>
              <g v-for="label in radarView.labels" :key="label.id" class="analysis-radar__label" :class="`tone-${label.tone}`">
                <text class="analysis-radar__name" :x="label.x" :y="label.labelY" :text-anchor="label.anchor">{{ label.name }}</text>
                <text class="analysis-radar__value" :x="label.x" :y="label.valueY" :text-anchor="label.anchor">{{ label.score }}/{{ label.maxScore }}</text>
              </g>
            </svg>
          </div>

          <div class="analysis-dimension-grid">
            <article v-for="dimension in reportView.dimensions" :key="dimension.id" class="analysis-dimension" :class="`tone-${scoreTone(Math.round(((dimension.score ?? 0) / Math.max(dimension.maxScore, 1)) * 100))}`">
              <div class="analysis-dimension__top">
                <strong>{{ dimension.name }}</strong>
                <span v-if="dimension.score == null">暂不评分 <small>/ {{ dimension.maxScore }}</small></span>
                <span v-else>{{ dimension.score }} <small>/ {{ dimension.maxScore }}</small></span>
              </div>
              <p>{{ dimension.note }}</p>
              <span class="analysis-dimension__track"><i :style="{ '--score-fill': `${dimension.score == null ? 0 : (dimension.score / Math.max(dimension.maxScore, 1)) * 100}%` }"></i></span>
            </article>
          </div>
        </section>

        <section class="analysis-improvements" aria-labelledby="improvements-title">
          <header class="analysis-section-head">
            <h2 id="improvements-title">改进建议</h2>
            <span>按影响程度排列 · {{ reportView.issues.length }} 条建议</span>
          </header>

          <div class="analysis-priority-groups">
            <section v-for="group in priorityGroups" :key="group.key" class="analysis-priority-group" :aria-labelledby="`priority-${group.key}`">
              <header class="analysis-priority-head">
                <h3 :id="`priority-${group.key}`" :class="`priority-${group.key}`">{{ group.label }}</h3>
                <span>{{ group.items.length }} 条</span>
              </header>

              <div class="analysis-issue-list">
                <article v-for="issue in group.items" :key="issue.id" class="analysis-issue" :class="`issue-${issue.priority}`">
                  <div class="analysis-issue__head">
                    <span class="analysis-issue__priority">{{ group.label }}</span>
                    <h4>{{ issue.title }}</h4>
                  </div>
                  <div class="analysis-issue__body">
                    <p v-if="formatSourceLocation(issue)"><strong>来源位置</strong>{{ formatSourceLocation(issue) }}</p>
                    <p><strong>原文摘录</strong>{{ issue.sourceText || '简历未提供相关证据' }}</p>
                    <p><strong>问题说明</strong>{{ issue.reason }}</p>
                    <p><strong>修改建议</strong>{{ issue.suggestion }}</p>
                  </div>
                </article>
              </div>
            </section>
          </div>

          <footer class="analysis-bottom-cta">
            <div>
              <h2>把简历准备带进真实问答</h2>
              <p>使用这份简历进入面试配置，选择本场岗位方向和轮次。</p>
            </div>
            <button class="analysis-button analysis-button--primary" type="button" @click="startInterview">
              去模拟面试
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6" /></svg>
            </button>
          </footer>
        </section>
        </template>
      </div>
    </main>
  </section>
</template>

<style scoped>
.analysis-workspace {
  min-height: 100%;
  color: #0f172a;
  font-family: var(--ai-font-sans);
}

.analysis-topbar {
  border-bottom: 1px solid #dfe7f2;
  background: #fff;
}

.analysis-topbar__inner,
.analysis-content__inner {
  width: 100%;
  max-width: 1184px;
  margin: 0 auto;
  padding-right: clamp(22px, 3.2vw, 48px);
  padding-left: clamp(22px, 3.2vw, 48px);
}

.analysis-topbar__inner {
  display: flex;
  min-height: 90px;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}

.analysis-topbar__copy h1 {
  margin: 0;
  color: #0b1830;
  font-size: 25px;
  font-weight: 700;
  line-height: 1.25;
}

.analysis-topbar__copy p {
  margin: 6px 0 0;
  color: #526987;
  font-size: 13px;
  line-height: 1.55;
}

.analysis-topbar__actions { display: flex; align-items: center; gap: 10px; }

.analysis-button {
  display: inline-flex;
  min-height: 40px;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 0 15px;
  border: 1px solid transparent;
  border-radius: 9px;
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: background 160ms ease, border-color 160ms ease, box-shadow 160ms ease, transform 160ms ease;
}

.analysis-button svg { width: 16px; height: 16px; flex: 0 0 auto; }
.analysis-button:focus-visible,
.analysis-issue__action:focus-visible { outline: 3px solid rgb(37 99 235 / 35%); outline-offset: 3px; }

.analysis-button--quiet {
  border-color: #dbe4ef;
  background: #fff;
  color: #526987;
}

.analysis-button--quiet:hover { border-color: #93c5fd; color: #2563eb; }

.analysis-button--primary {
  border-color: #2563eb;
  background: #2563eb;
  color: #fff;
  box-shadow: 0 2px 8px rgb(15 23 42 / 10%);
}

.analysis-button--primary:hover:not(:disabled) { transform: translateY(-1px); background: #1d4ed8; box-shadow: 0 5px 12px rgb(37 99 235 / 22%); }
.analysis-button--primary:disabled { border-color: #cbd5e1; background: #cbd5e1; box-shadow: none; cursor: not-allowed; }

.analysis-content { padding: 30px 0 76px; background: #f8fafc; }

.analysis-resume-bar {
  display: flex;
  align-items: center;
  gap: 14px;
  min-height: 74px;
  padding: 13px 20px;
  border: 1px solid #dfe7f2;
  border-radius: 14px;
  background: #fff;
  box-shadow: 0 4px 18px rgb(15 23 42 / 3%);
  animation: analysis-arrive 430ms cubic-bezier(.2, .7, .25, 1) both;
}

.analysis-resume-bar__icon {
  width: 40px;
  height: 40px;
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  border-radius: 10px;
  background: #dbeafe;
  color: #2563eb;
}

.analysis-resume-bar__icon svg { width: 19px; height: 19px; }
.analysis-resume-bar__copy { display: grid; min-width: 0; gap: 4px; }
.analysis-resume-bar__copy strong { overflow: hidden; color: #172640; font-size: 14px; font-weight: 650; text-overflow: ellipsis; white-space: nowrap; }
.analysis-resume-bar__copy span { color: #526987; font-size: 12px; line-height: 1.45; }
.analysis-resume-bar__copy i { padding: 0 5px; color: #b7c4d4; font-style: normal; }
.analysis-resume-bar__date { margin-left: auto; color: #70839d; font-size: 12px; white-space: nowrap; }

.analysis-sample-notice {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 13px 15px;
  margin-top: 14px;
  border: 1px solid #bfdbfe;
  border-radius: 10px;
  background: #eff6ff;
  color: #365577;
  font-size: 13px;
  line-height: 1.6;
}

.analysis-sample-notice svg { width: 17px; height: 17px; flex: 0 0 auto; margin-top: 1px; color: #2563eb; }
.analysis-sample-notice strong { margin-right: 5px; color: #1d4ed8; font-weight: 700; }

.analysis-verdict {
  padding: 25px 26px 23px;
  margin-top: 16px;
  border: 1px solid #bbf7d0;
  border-radius: 16px;
  background: #f0fdf4;
  animation: analysis-arrive 500ms 60ms cubic-bezier(.2, .7, .25, 1) both;
}

.analysis-verdict__top { display: flex; align-items: flex-start; justify-content: space-between; gap: 20px; }
.analysis-score { display: grid; justify-items: start; }
.analysis-score__row { display: flex; align-items: baseline; gap: 9px; }
.analysis-score__label { color: #166534; font-size: 12px; font-weight: 600; }
.analysis-score__number { color: #2563eb; font-size: 56px; font-weight: 750; line-height: .98; font-variant-numeric: tabular-nums; }
.analysis-score__number.tone-low { color: #c24136; }
.analysis-score__number.tone-mid { color: #2563eb; }
.analysis-score__number.tone-high { color: #059669; }
.analysis-score__denominator { color: #39714e; font-size: 13px; }

.analysis-score__track {
  width: 126px;
  height: 5px;
  overflow: hidden;
  margin-top: 7px;
  border-radius: 999px;
  background: rgb(22 101 52 / 14%);
}

.analysis-score__track i {
  display: block;
  width: var(--score-fill);
  height: 100%;
  transform-origin: left center;
  border-radius: inherit;
  background: #2563eb;
  animation: analysis-score-fill 850ms 180ms cubic-bezier(.2, .7, .25, 1) both;
}

.analysis-assessment { padding: 6px 11px; border-radius: 999px; background: #dcfce7; color: #166534; font-size: 12px; font-weight: 650; white-space: nowrap; }
.analysis-verdict > h2 { margin: 24px 0 0; color: #101d31; font-size: 22px; font-weight: 700; line-height: 1.4; }
.analysis-verdict__summary { max-width: 92ch; margin: 9px 0 0; color: #33533f; font-size: 14px; line-height: 1.85; }
.analysis-verdict__meta { margin: 10px 0 0; color: #5f7e67; font-size: 12px; }

.analysis-highlights { padding-top: 15px; margin-top: 19px; border-top: 1px solid rgb(22 101 52 / 14%); }
.analysis-highlights h3 { margin: 0 0 10px; color: #166534; font-size: 13px; font-weight: 700; }
.analysis-highlight-list { display: flex; flex-wrap: wrap; gap: 8px; }
.analysis-highlight-list span { display: inline-flex; align-items: center; gap: 7px; padding: 6px 11px; border-radius: 999px; background: #dcfce7; color: #166534; font-size: 12px; font-weight: 600; }
.analysis-highlight-list span::before { width: 5px; height: 5px; border-radius: 50%; background: #22c55e; content: ''; }

.analysis-dimensions {
  padding: 25px 28px 28px;
  margin-top: 28px;
  border: 1px solid #dfe7f2;
  border-radius: 16px;
  background: #fff;
  box-shadow: 0 4px 20px rgb(15 23 42 / 3%);
  animation: analysis-arrive 520ms 100ms cubic-bezier(.2, .7, .25, 1) both;
}

.analysis-section-head { display: flex; align-items: baseline; justify-content: space-between; gap: 16px; }
.analysis-section-head h2 { margin: 0; color: #15223a; font-size: 19px; line-height: 1.4; font-weight: 700; }
.analysis-section-head > span { color: #71849e; font-size: 12px; }

.analysis-radar-wrap { display: flex; justify-content: center; margin: 8px auto 0; }
.analysis-radar { display: block; width: min(100%, 520px); overflow: visible; }
.analysis-radar__grid { fill: none; stroke: #e8eef6; stroke-width: 1; }
.analysis-radar__axis { stroke: #e6edf5; stroke-width: 1; }
.analysis-radar__area { fill: rgb(37 99 235 / 11%); stroke: #2563eb; stroke-width: 2.5; stroke-linejoin: round; transform-box: fill-box; transform-origin: center; animation: radar-reveal 720ms 220ms cubic-bezier(.2, .7, .25, 1) both; }
.analysis-radar__point { fill: #fff; stroke: #2563eb; stroke-width: 2.5; transition: r 150ms ease, fill 150ms ease; }
.analysis-radar__point:hover { r: 8; fill: #dbeafe; }
.analysis-radar__label { font-family: var(--ai-font-sans); }
.analysis-radar__name { fill: #24354f; font-size: 14px; font-weight: 650; }
.analysis-radar__value { font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace; font-size: 13px; font-weight: 700; }
.analysis-radar__label.tone-low .analysis-radar__value { fill: #c24136; }
.analysis-radar__label.tone-mid .analysis-radar__value { fill: #2563eb; }
.analysis-radar__label.tone-high .analysis-radar__value { fill: #059669; }

.analysis-dimension-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 13px; margin-top: 12px; }
.analysis-dimension { min-width: 0; padding: 16px 17px; border: 1px solid #e3eaf3; border-radius: 11px; background: #f8fafc; }
.analysis-dimension__top { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
.analysis-dimension__top strong { color: #172640; font-size: 14px; font-weight: 650; }
.analysis-dimension__top > span { color: #2563eb; font-size: 17px; font-weight: 700; font-variant-numeric: tabular-nums; }
.analysis-dimension.tone-low .analysis-dimension__top > span { color: #c24136; }
.analysis-dimension.tone-high .analysis-dimension__top > span { color: #059669; }
.analysis-dimension__top small { color: #8393a8; font-size: 12px; font-weight: 500; }
.analysis-dimension p { margin: 8px 0 0; color: #526987; font-size: 12px; line-height: 1.55; }
.analysis-dimension__track { display: block; height: 7px; overflow: hidden; margin-top: 12px; border-radius: 999px; background: #e5ebf3; }
.analysis-dimension__track i { display: block; width: var(--score-fill); height: 100%; transform-origin: left center; border-radius: inherit; background: #2563eb; animation: analysis-score-fill 800ms 260ms cubic-bezier(.2, .7, .25, 1) both; }
.analysis-dimension.tone-low .analysis-dimension__track i { background: #dc2626; }
.analysis-dimension.tone-mid .analysis-dimension__track i { background: #ea580c; }
.analysis-dimension.tone-high .analysis-dimension__track i { background: #059669; }

.analysis-improvements { margin-top: 34px; }
.analysis-improvements > .analysis-section-head { margin-bottom: 19px; }
.analysis-priority-groups { display: grid; gap: 25px; }
.analysis-priority-head { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; }
.analysis-priority-head h3 { margin: 0; padding: 5px 11px; border-radius: 999px; font-size: 12px; line-height: 1.35; font-weight: 700; }
.analysis-priority-head > span { color: #71849e; font-size: 12px; }
.analysis-priority-head .priority-high { background: #fee2e2; color: #b91c1c; }
.analysis-priority-head .priority-medium { background: #fef3c7; color: #a4510b; }
.analysis-priority-head .priority-low { background: #dbeafe; color: #1d4ed8; }
.analysis-issue-list { display: grid; gap: 12px; }

.analysis-issue { padding: 18px 20px; border: 1px solid; border-radius: 12px; transition: box-shadow 170ms ease, transform 170ms ease; }
.analysis-issue:hover { transform: translateY(-1px); box-shadow: 0 6px 17px rgb(15 23 42 / 6%); }
.analysis-issue.issue-high { border-color: #fecaca; background: #fef2f2; }
.analysis-issue.issue-medium { border-color: #fde68a; background: #fffbeb; }
.analysis-issue.issue-low { border-color: #bfdbfe; background: #eff6ff; }
.analysis-issue__head { display: flex; align-items: flex-start; gap: 11px; }
.analysis-issue__priority { flex: 0 0 auto; padding: 4px 8px; border-radius: 6px; font-size: 11px; font-weight: 700; white-space: nowrap; }
.issue-high .analysis-issue__priority { background: #fee2e2; color: #b91c1c; }
.issue-medium .analysis-issue__priority { background: #fde68a; color: #92400e; }
.issue-low .analysis-issue__priority { background: #dbeafe; color: #1d4ed8; }
.analysis-issue__head h4 { margin: 1px 0 0; color: #172640; font-size: 15px; font-weight: 700; line-height: 1.55; }
.analysis-issue__body { display: grid; gap: 8px; margin-top: 13px; }
.analysis-issue__body p { display: grid; grid-template-columns: 75px minmax(0, 1fr); gap: 9px; margin: 0; color: #435770; font-size: 13px; line-height: 1.7; }
.analysis-issue__body strong { color: #263b57; font-size: 12px; font-weight: 700; }
.issue-high .analysis-issue__body p:first-child { color: #60748e; }
.analysis-issue__action { display: inline-flex; align-items: center; gap: 5px; padding: 0; margin-top: 12px; border: 0; background: transparent; color: #2563eb; font: inherit; font-size: 12px; font-weight: 650; cursor: pointer; }
.analysis-issue__action svg { width: 14px; height: 14px; transition: transform 150ms ease; }
.analysis-issue__action:hover { color: #1d4ed8; }
.analysis-issue__action:hover svg { transform: translateX(3px); }

.analysis-bottom-cta { display: flex; align-items: center; justify-content: space-between; gap: 24px; padding: 24px 26px; margin-top: 30px; border: 1px solid #bfdbfe; border-radius: 14px; background: #eff6ff; }
.analysis-bottom-cta h2 { margin: 0; color: #172640; font-size: 17px; line-height: 1.45; }
.analysis-bottom-cta p { margin: 5px 0 0; color: #526987; font-size: 13px; line-height: 1.5; }

.analysis-state { display: grid; justify-items: center; padding: 76px 24px; border: 1px solid #dfe7f2; border-radius: 14px; background: #fff; text-align: center; }
.analysis-state__icon { display: grid; width: 48px; height: 48px; place-items: center; border-radius: 13px; background: #eff6ff; color: #2563eb; }
.analysis-state__icon svg { width: 23px; height: 23px; }
.analysis-state h2 { margin: 15px 0 0; color: #172640; font-size: 18px; }
.analysis-state p { margin: 7px 0 18px; color: #647991; font-size: 13px; }
.analysis-state--pending { padding-top: 65px; padding-bottom: 62px; }
.analysis-state--pending .analysis-state__icon svg { animation: analysis-pending-spin 3.2s linear infinite; transform-box: fill-box; transform-origin: center; }
.analysis-state--pending h2 { margin-top: 18px; }
.analysis-state--pending .analysis-state__message { margin: 8px 0 0; }
.analysis-progress { width: min(100%, 360px); margin-top: 22px; }
.analysis-progress__labels { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; color: #526987; font-size: 12px; }
.analysis-progress__labels strong { color: #2563eb; font-size: 13px; font-variant-numeric: tabular-nums; }
.analysis-progress__track { height: 8px; overflow: hidden; border-radius: 999px; background: #e5edf7; }
.analysis-progress__track span { display: block; height: 100%; min-width: 0; border-radius: inherit; background: #2563eb; transition: width 520ms cubic-bezier(.2, .7, .25, 1); }

.analysis-skeleton { overflow: hidden; border: 1px solid #e3eaf3; border-radius: 14px; background: linear-gradient(100deg, #fff 22%, #eff4f9 40%, #fff 58%); background-size: 220% 100%; animation: analysis-shimmer 1.5s ease-in-out infinite; }
.analysis-skeleton--file { height: 74px; }
.analysis-skeleton--verdict { height: 330px; margin-top: 16px; }
.analysis-skeleton--chart { height: 590px; margin-top: 28px; }

.analysis-workspace ::selection { background: #bfdbfe; color: #0f172a; }

@keyframes analysis-arrive {
  from { opacity: 0; transform: translateY(9px); }
  to { opacity: 1; transform: translateY(0); }
}

@keyframes analysis-score-fill {
  from { transform: scaleX(0); }
  to { transform: scaleX(1); }
}

@keyframes radar-reveal {
  from { opacity: .15; transform: scale(.88); }
  to { opacity: 1; transform: scale(1); }
}

@keyframes analysis-shimmer {
  to { background-position: -220% 0; }
}

@keyframes analysis-pending-spin {
  to { transform: rotate(360deg); }
}

@media (max-width: 820px) {
  .analysis-topbar__inner { align-items: flex-start; flex-direction: column; justify-content: center; gap: 13px; padding-top: 20px; padding-bottom: 19px; }
  .analysis-topbar__actions { width: 100%; }
  .analysis-topbar__actions .analysis-button { flex: 1 1 0; }
  .analysis-content { padding-top: 24px; }
}

@media (max-width: 620px) {
  .analysis-topbar__inner,
  .analysis-content__inner { padding-right: 18px; padding-left: 18px; }
  .analysis-topbar__copy h1 { font-size: 23px; }
  .analysis-topbar__copy p { max-width: 38ch; }
  .analysis-button { min-height: 39px; padding: 0 11px; font-size: 12px; }
  .analysis-resume-bar { align-items: flex-start; gap: 11px; padding: 13px; }
  .analysis-resume-bar__icon { width: 36px; height: 36px; }
  .analysis-resume-bar__copy { flex: 1 1 auto; }
  .analysis-resume-bar__copy strong { white-space: normal; }
  .analysis-resume-bar__date { align-self: center; max-width: 85px; font-size: 11px; text-align: right; white-space: normal; }
  .analysis-sample-notice { font-size: 12px; }
  .analysis-verdict { padding: 21px 18px 19px; }
  .analysis-score__number { font-size: 49px; }
  .analysis-assessment { padding: 5px 9px; font-size: 11px; }
  .analysis-verdict > h2 { margin-top: 20px; font-size: 19px; }
  .analysis-verdict__summary { font-size: 13px; line-height: 1.8; }
  .analysis-highlight-list span { padding: 6px 9px; font-size: 11px; }
  .analysis-dimensions { padding: 21px 17px 20px; }
  .analysis-section-head { align-items: flex-start; flex-direction: column; gap: 5px; }
  .analysis-section-head h2 { font-size: 18px; }
  .analysis-radar-wrap { margin-top: 12px; }
  .analysis-radar__label { display: none; }
  .analysis-dimension-grid { grid-template-columns: minmax(0, 1fr); gap: 9px; margin-top: 5px; }
  .analysis-dimension { padding: 14px; }
  .analysis-improvements > .analysis-section-head { margin-bottom: 16px; }
  .analysis-issue { padding: 16px 14px; }
  .analysis-issue__head { gap: 8px; }
  .analysis-issue__priority { padding: 4px 7px; font-size: 10px; }
  .analysis-issue__head h4 { font-size: 14px; }
  .analysis-issue__body p { grid-template-columns: 67px minmax(0, 1fr); gap: 7px; font-size: 12px; }
  .analysis-issue__body strong { font-size: 11px; }
  .analysis-bottom-cta { align-items: flex-start; flex-direction: column; padding: 20px; }
  .analysis-bottom-cta .analysis-button { width: 100%; }
}

@media (prefers-reduced-motion: reduce) {
  .analysis-workspace *, .analysis-workspace *::before, .analysis-workspace *::after {
    animation-duration: .01ms !important;
    animation-iteration-count: 1 !important;
    scroll-behavior: auto !important;
    transition-duration: .01ms !important;
  }
}
</style>
