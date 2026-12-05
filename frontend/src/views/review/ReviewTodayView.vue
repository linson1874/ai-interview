<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { answerReview, todayReview } from '@/api/review'
import { getReport, pageInterviews } from '@/api/interview'
import type { InterviewListItemVO, ReportVO, ReviewAnswerVO, ReviewItemVO } from '@/types/api'

type TaskFilter = 'all' | 'todo' | 'done'
type CardState = {
  answering: boolean
  draft: string
  receipt: ReviewAnswerVO | null
}
type LoadedReport = {
  interview: InterviewListItemVO
  report: ReportVO
}
type MistakeEntry = {
  key: string
  interviewId: number
  category: string
  question: string
  score: number
  date: string
  userAnswer: string | null
  scoreComment: string | null
  weakReason: string | null
  aiMarked: boolean
}
type WeakEntry = {
  key: string
  category: string
  reason: string
  score: number | null
  reportCount: number
  evidenceCount: number
}

const router = useRouter()
const items = ref<ReviewItemVO[]>([])
const reports = ref<LoadedReport[]>([])
const states = reactive<Record<number, CardState>>({})
const activeTaskId = ref<number | null>(null)
const taskFilter = ref<TaskFilter>('all')
const mistakeFilter = ref('全部')
const mistakeSearch = ref('')
const expandedMistake = ref<string | null>(null)
const taskLoading = ref(true)
const reportsLoading = ref(true)
const taskLoadError = ref(false)
const reportLoadError = ref(false)
const queueInitialized = ref(false)
const initialQueueCount = ref(0)

const todayLabel = new Intl.DateTimeFormat('zh-CN', {
  weekday: 'long',
  month: 'long',
  day: 'numeric',
}).format(new Date())

const SOURCE_LABELS: Record<ReviewItemVO['materialSource'], string> = {
  kb: '题库材料 · 已人工审核',
  llm: 'AI 材料 · 未经人工审核',
  none: '无参考材料 · 裸题干',
}

const RESULT_LABELS: Record<ReviewAnswerVO['result'], string> = {
  promote: '前进到',
  demote: '回退到',
  freeze: '保持在',
}

function stateOf(itemId: number): CardState {
  if (!states[itemId]) states[itemId] = { answering: false, draft: '', receipt: null }
  return states[itemId]
}

const taskDoneCount = computed(() => Object.values(states).filter((state) => state.receipt).length)
const taskTotal = computed(() => Math.max(initialQueueCount.value, items.value.length + taskDoneCount.value))
const taskProgress = computed(() => taskTotal.value ? Math.min(100, (taskDoneCount.value / taskTotal.value) * 100) : 0)
const remainingTaskCount = computed(() => items.value.filter((item) => !states[item.itemId]?.receipt).length)
const activeTask = computed(() => items.value.find((item) => item.itemId === activeTaskId.value) ?? null)

const visibleTasks = computed(() => items.value.filter((item) => {
  const done = Boolean(states[item.itemId]?.receipt)
  if (taskFilter.value === 'done') return done
  if (taskFilter.value === 'todo') return !done
  return true
}))

const mistakeEntries = computed<MistakeEntry[]>(() => {
  const entries: MistakeEntry[] = []
  for (const { interview, report } of reports.value) {
    if (report.reportStatus !== 2) continue
    const weakReasons = new Map<number, string>()
    for (const weakPoint of report.weakPoints ?? []) {
      for (const evidenceId of weakPoint.evidence ?? []) {
        weakReasons.set(evidenceId, `${weakPoint.category} · ${weakPoint.reason}`)
      }
    }
    for (const detail of report.details ?? []) {
      if (detail.score === null) continue
      const weakReason = weakReasons.get(detail.id) ?? null
      if (detail.score > 2 && !weakReason) continue
      entries.push({
        key: `${interview.id}-${detail.id}`,
        interviewId: interview.id,
        category: detail.category,
        question: detail.question,
        score: detail.score,
        date: interview.createTime,
        userAnswer: detail.userAnswer,
        scoreComment: detail.scoreComment,
        weakReason,
        aiMarked: Boolean(weakReason),
      })
    }
  }

  entries.sort((a, b) => a.score - b.score || b.date.localeCompare(a.date))
  const seenQuestions = new Set<string>()
  return entries.filter((entry) => {
    const normalized = normalizeQuestion(entry.question)
    if (seenQuestions.has(normalized)) return false
    seenQuestions.add(normalized)
    return true
  })
})

const filteredMistakes = computed(() => {
  const query = mistakeSearch.value.trim().toLocaleLowerCase()
  return mistakeEntries.value.filter((entry) => {
    if (mistakeFilter.value !== '全部' && entry.category !== mistakeFilter.value) return false
    if (!query) return true
    return [entry.question, entry.category, entry.weakReason, entry.scoreComment, entry.userAnswer]
      .filter(Boolean)
      .join(' ')
      .toLocaleLowerCase()
      .includes(query)
  })
})

const weakEntries = computed<WeakEntry[]>(() => {
  const grouped = new Map<string, { category: string; reason: string; reports: Set<number>; evidence: Set<number> }>()
  for (const { interview, report } of reports.value) {
    if (report.reportStatus !== 2) continue
    for (const weakPoint of report.weakPoints ?? []) {
      const reason = weakPoint.reason.trim()
      if (!reason) continue
      const key = `${weakPoint.category}-${reason}`
      const entry = grouped.get(key) ?? {
        category: weakPoint.category,
        reason,
        reports: new Set<number>(),
        evidence: new Set<number>(),
      }
      entry.reports.add(interview.id)
      for (const evidenceId of weakPoint.evidence ?? []) entry.evidence.add(evidenceId)
      grouped.set(key, entry)
    }
  }

  return [...grouped.entries()].map(([key, entry]) => {
    const scores = reports.value
      .filter(({ report }) => report.reportStatus === 2)
      .flatMap(({ report }) => (report.details ?? [])
        .filter((detail) => detail.category === entry.category && detail.score !== null)
        .map((detail) => detail.score as number))
    return {
      key,
      category: entry.category,
      reason: entry.reason,
      score: scores.length ? scores.reduce((sum, score) => sum + score, 0) / scores.length : null,
      reportCount: entry.reports.size,
      evidenceCount: entry.evidence.size,
    }
  }).sort((a, b) => (a.score ?? Number.POSITIVE_INFINITY) - (b.score ?? Number.POSITIVE_INFINITY)).slice(0, 4)
})

const mistakeCategories = ['全部', '八股', '项目', '场景', 'HR']
const hasCompletedReports = computed(() => reports.value.some(({ report }) => report.reportStatus === 2))

function normalizeQuestion(question: string): string {
  return question.trim().replace(/\s+/g, ' ').toLocaleLowerCase()
}

function formatTime(value: string | null): string {
  if (!value) return '—'
  const parsed = new Date(value.replace(' ', 'T'))
  if (Number.isNaN(parsed.getTime())) return value.replace('T', ' ').slice(0, 16)
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit',
  }).format(parsed)
}

function scoreTone(score: number | null): string {
  if (score === null) return 'neutral'
  if (score < 2.5) return 'low'
  if (score < 3.5) return 'mid'
  return 'high'
}

function scoreWidth(score: number | null): string {
  return score === null ? '0%' : `${Math.max(0, Math.min(100, (score / 5) * 100))}%`
}

async function loadTasks(): Promise<void> {
  taskLoading.value = true
  taskLoadError.value = false
  try {
    const nextItems = await todayReview()
    items.value = nextItems
    if (!queueInitialized.value || taskDoneCount.value === 0) initialQueueCount.value = nextItems.length
    queueInitialized.value = true
    if (activeTaskId.value !== null && !nextItems.some((item) => item.itemId === activeTaskId.value)) {
      activeTaskId.value = null
    }
  } catch {
    taskLoadError.value = true
  } finally {
    taskLoading.value = false
  }
}

async function loadReports(): Promise<void> {
  reportsLoading.value = true
  reportLoadError.value = false
  try {
    const page = await pageInterviews(1, 3, 2)
    const results = await Promise.allSettled(page.list.map(async (interview) => ({
      interview,
      report: await getReport(interview.id),
    })))
    reports.value = results.flatMap((result) => result.status === 'fulfilled' ? [result.value] : [])
    reportLoadError.value = results.some((result) => result.status === 'rejected')
  } catch {
    reports.value = []
    reportLoadError.value = true
  } finally {
    reportsLoading.value = false
  }
}

async function refreshAll(): Promise<void> {
  await Promise.allSettled([loadTasks(), loadReports()])
}

function scrollTo(id: string): void {
  nextTick(() => document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'center' }))
}

function openTask(itemId: number): void {
  activeTaskId.value = itemId
  stateOf(itemId)
  taskFilter.value = 'all'
  scrollTo('review-focus')
}

function startToday(): void {
  const nextTask = items.value.find((item) => !states[item.itemId]?.receipt && item.status === 'due')
  if (nextTask) {
    openTask(nextTask.itemId)
    return
  }
  if (remainingTaskCount.value > 0) {
    ElMessage.info('复习队列正在处理中，完成后即可继续')
    scrollTo('today-tasks')
    return
  }
  ElMessage.success('今日复习已完成')
}

async function onSubmit(item: ReviewItemVO): Promise<void> {
  const state = stateOf(item.itemId)
  const answer = state.draft.trim()
  if (!answer || state.answering || item.status === 'processing') return
  state.answering = true
  try {
    state.receipt = await answerReview({ itemId: item.itemId, answer })
    ElMessage.success(`判分完成：${state.receipt.score} / 5 分`)
  } catch {
    // Shared HTTP interceptor presents the backend error and recovery guidance.
  } finally {
    state.answering = false
  }
}

async function onContinue(): Promise<void> {
  await loadTasks()
  const nextTask = items.value.find((item) => !states[item.itemId]?.receipt && item.status === 'due')
  if (nextTask) {
    openTask(nextTask.itemId)
    return
  }
  activeTaskId.value = null
  if (remainingTaskCount.value === 0) ElMessage.success('今日到期复习项已处理完')
}

function matchingQueueItem(entry: MistakeEntry): ReviewItemVO | null {
  const question = normalizeQuestion(entry.question)
  return items.value.find((item) => item.status === 'due' && normalizeQuestion(item.question) === question) ?? null
}

function onMistakeAction(entry: MistakeEntry): void {
  const queueItem = matchingQueueItem(entry)
  if (queueItem) {
    openTask(queueItem.itemId)
    return
  }
  router.push(`/interviews/${entry.interviewId}/report`)
}

function filterWeakCategory(category: string): void {
  mistakeFilter.value = mistakeCategories.includes(category) ? category : '全部'
  mistakeSearch.value = ''
  scrollTo('mistake-book')
}

function onMountedLoad(): void {
  void refreshAll()
}

onMounted(onMountedLoad)
</script>

<template>
  <div class="review-workspace">
    <header class="review-topbar">
      <div class="review-wrap review-topbar__inner">
        <div class="review-title">
          <h1>复习中心</h1>
          <p>把面试中的薄弱环节，练成稳定发挥。</p>
        </div>
        <div class="review-date" aria-label="今天的日期">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <rect x="3" y="5" width="18" height="16" rx="2" /><path d="M16 3v4M8 3v4M3 10h18" />
          </svg>
          {{ todayLabel }}
        </div>
      </div>
    </header>

    <main class="review-wrap review-content" aria-labelledby="review-heading">
      <section class="review-hero" aria-label="今日复习进度">
        <div class="review-hero__copy">
          <h2 id="review-heading">把薄弱项练成稳定发挥</h2>
          <p>从最近几场面试的反馈和今日到期队列开始。</p>
        </div>
        <div class="review-hero__progress">
          <div class="review-progress__labels">
            <span>本次复习</span>
            <strong>{{ taskDoneCount }} <small>/ {{ taskTotal }} 项</small></strong>
          </div>
          <div class="review-progress__track" role="progressbar" :aria-valuenow="taskDoneCount" :aria-valuemax="taskTotal || 1" aria-label="本次复习进度">
            <span :style="{ width: `${taskProgress}%` }"></span>
          </div>
          <small>{{ remainingTaskCount }} 项今日到期</small>
        </div>
        <div class="review-hero__action">
          <button class="review-primary" type="button" :disabled="taskLoading || remainingTaskCount === 0" @click="startToday">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 5v14l11-7z" /></svg>
            {{ remainingTaskCount ? '开始今日复习' : '今日已完成' }}
          </button>
          <span>{{ taskLoading ? '正在读取今日队列' : taskLoadError ? '队列读取失败，可刷新重试' : '先回忆作答，再查看 AI 反馈' }}</span>
        </div>
      </section>

      <div class="review-columns">
        <div class="review-left-column">
          <section id="today-tasks" class="review-section" aria-labelledby="today-title">
            <div class="review-section__head">
              <div>
                <h2 id="today-title">今日任务</h2>
                <p>{{ items.length ? `按到期队列完成 ${items.length} 项复习` : '复习完的内容会按间隔再次出现' }}</p>
              </div>
              <div class="review-head__tools">
                <div class="review-segment" role="group" aria-label="筛选今日任务">
                  <button v-for="option in ([['all', '全部'], ['todo', '待开始'], ['done', '已完成']] as const)" :key="option[0]" type="button" :class="{ 'is-active': taskFilter === option[0] }" :aria-pressed="taskFilter === option[0]" @click="taskFilter = option[0]">
                    {{ option[1] }}
                  </button>
                </div>
                <button class="review-icon-button" type="button" :disabled="taskLoading" aria-label="刷新复习数据" title="刷新复习数据" @click="refreshAll">
                  <svg :class="{ 'is-spinning': taskLoading || reportsLoading }" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 7v5h-5M4 17v-5h5" /><path d="M5.8 9A7 7 0 0 1 18 6l2 2M4 16l2 2a7 7 0 0 0 12.2-3" /></svg>
                </button>
              </div>
            </div>

            <div v-loading="taskLoading" class="review-task-list">
              <div v-if="!taskLoading && taskLoadError" class="review-empty">
                <strong>暂时无法读取复习队列</strong>
                <span>请检查连接后重新加载。</span>
                <button type="button" class="review-link-button" @click="loadTasks">重新加载</button>
              </div>
              <div v-else-if="!taskLoading && visibleTasks.length === 0" class="review-empty">
                <strong>{{ taskFilter === 'done' ? '本次还没有完成的任务' : items.length ? '没有符合筛选条件的任务' : '今日没有到期的复习项' }}</strong>
                <span>{{ items.length ? '切换任务筛选，或稍后刷新队列。' : '复习完成后，题目会按间隔再次进入队列。' }}</span>
                <button v-if="!items.length" type="button" class="review-link-button" @click="router.push('/interviews/new')">去模拟面试</button>
              </div>
              <article v-for="(item, index) in visibleTasks" :key="item.itemId" class="review-task" :class="{ 'is-done': states[item.itemId]?.receipt, 'is-active': activeTaskId === item.itemId }">
                <span class="review-task__index">{{ String(index + 1).padStart(2, '0') }}</span>
                <div class="review-task__main">
                  <div class="review-task__title-row">
                    <h3>{{ item.question }}</h3>
                    <span class="review-badge" :class="`source-${item.materialSource}`" :title="SOURCE_LABELS[item.materialSource]">{{ item.materialSource === 'kb' ? '已审核题库' : item.materialSource === 'llm' ? 'AI 材料' : '裸题干' }}</span>
                  </div>
                  <div class="review-task__meta">
                    <span>复习盒 {{ item.boxNo }}</span>
                    <span v-if="item.lastScore !== null">上次 {{ item.lastScore }} / 5 分</span>
                    <span v-else>首次进入复习</span>
                    <span>下次 {{ formatTime(item.nextReviewAt) }}</span>
                  </div>
                </div>
                <div class="review-task__actions">
                  <span v-if="item.status === 'processing'" class="task-state is-processing">判分处理中</span>
                  <span v-else-if="states[item.itemId]?.receipt" class="task-state is-complete">本次已完成</span>
                  <span v-else class="task-state">已到期</span>
                  <button class="review-task__button" type="button" :disabled="item.status === 'processing'" @click="openTask(item.itemId)">
                    {{ states[item.itemId]?.receipt ? '查看结果' : activeTaskId === item.itemId ? '继续作答' : '开始练习' }}
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
                  </button>
                </div>
              </article>
            </div>
          </section>

          <section v-if="activeTask" id="review-focus" class="review-focus" aria-labelledby="focus-title">
            <div class="review-focus__head">
              <div>
                <p class="review-eyebrow">复习盒 {{ activeTask.boxNo }} · {{ SOURCE_LABELS[activeTask.materialSource] }}</p>
                <h2 id="focus-title">回忆这道题</h2>
              </div>
              <button class="review-text-button" type="button" @click="activeTaskId = null">收起</button>
            </div>
            <p class="review-focus__question">{{ activeTask.question }}</p>
            <div v-if="activeTask.material" class="review-material">
              <div class="review-material__label">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 3h9l5 5v13H6z" /><path d="M14 3v6h6M9 13h8M9 17h6" /></svg>
                复习材料
              </div>
              <p>{{ activeTask.material }}</p>
            </div>

            <div v-if="states[activeTask.itemId]?.receipt" class="review-receipt">
              <div class="review-receipt__score">
                <strong>{{ states[activeTask.itemId]?.receipt?.score }}</strong>
                <span>/ 5 分</span>
              </div>
              <div class="review-receipt__copy">
                <h3>AI 复习反馈</h3>
                <p>{{ states[activeTask.itemId]?.receipt?.comment }}</p>
                <p class="review-receipt__move">{{ RESULT_LABELS[states[activeTask.itemId]!.receipt!.result] }}复习盒 {{ states[activeTask.itemId]?.receipt?.boxNo }} · 下次复习 {{ formatTime(states[activeTask.itemId]?.receipt?.nextReviewAt ?? null) }}</p>
                <details v-if="states[activeTask.itemId]?.receipt?.refAnswer" class="review-reference">
                  <summary>查看参考答案</summary>
                  <p>{{ states[activeTask.itemId]?.receipt?.refAnswer }}</p>
                </details>
                <button class="review-primary review-primary--compact" type="button" @click="onContinue">继续复习</button>
              </div>
            </div>

            <template v-else>
              <label class="review-answer-label" :for="`answer-${activeTask.itemId}`">你的回忆</label>
              <textarea
                :id="`answer-${activeTask.itemId}`"
                v-model="stateOf(activeTask.itemId).draft"
                class="review-answer-input"
                maxlength="1000"
                rows="5"
                :disabled="activeTask.status === 'processing' || states[activeTask.itemId]?.answering"
                placeholder="先不看材料，尽量复述你记得的关键思路…"
              />
              <div class="review-answer-footer">
                <span>{{ stateOf(activeTask.itemId).draft.length }} / 1000</span>
                <button class="review-primary review-primary--compact" type="button" :disabled="!stateOf(activeTask.itemId).draft.trim() || activeTask.status === 'processing'" :aria-busy="states[activeTask.itemId]?.answering" @click="onSubmit(activeTask)">
                  <span v-if="states[activeTask.itemId]?.answering" class="review-spinner" aria-hidden="true"></span>
                  提交并查看评价
                  <svg v-if="!states[activeTask.itemId]?.answering" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m5 12 4 4L19 6" /></svg>
                </button>
              </div>
            </template>
          </section>

          <section id="mistake-book" class="review-section review-mistakes" aria-labelledby="mistake-title">
            <div class="review-section__head review-section__head--stacked">
              <div>
                <h2 id="mistake-title">面试错题本</h2>
                <p>收录最近三场报告中的低分题和 AI 标记薄弱题。</p>
              </div>
              <div class="mistake-tools">
                <label class="review-search">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><circle cx="10.8" cy="10.8" r="6.8" /><path d="m16 16 5 5" /></svg>
                  <input v-model="mistakeSearch" type="search" placeholder="搜索题目或点评" aria-label="搜索错题" />
                </label>
                <div class="review-segment review-segment--wrap" role="group" aria-label="按面试题类型筛选错题">
                  <button v-for="category in mistakeCategories" :key="category" type="button" :class="{ 'is-active': mistakeFilter === category }" :aria-pressed="mistakeFilter === category" @click="mistakeFilter = category">{{ category }}</button>
                </div>
              </div>
            </div>

            <div v-if="reportsLoading" class="review-data-note">正在整理最近的面试报告…</div>
            <div v-else-if="reportLoadError && !hasCompletedReports" class="review-data-note review-data-note--error">
              <span>暂时无法读取面试报告。</span>
              <button class="review-link-button" type="button" @click="loadReports">重新加载</button>
              <button class="review-link-button" type="button" @click="router.push('/interviews')">查看面试记录</button>
            </div>
            <div v-else-if="filteredMistakes.length === 0" class="review-empty review-empty--inline">
              <strong>{{ mistakeEntries.length ? '没有符合条件的错题' : hasCompletedReports ? '最近三场没有低分或薄弱标记题' : '还没有可复盘的错题' }}</strong>
              <span>{{ hasCompletedReports ? '可以换个分类或搜索词继续查找。' : '完成面试并生成报告后，低分和薄弱题会出现在这里。' }}</span>
              <button v-if="!hasCompletedReports" type="button" class="review-link-button" @click="router.push('/interviews/new')">开始模拟面试</button>
            </div>
            <div v-else class="review-mistake-list">
              <article v-for="entry in filteredMistakes" :key="entry.key" class="review-mistake">
                <div class="review-mistake__main">
                  <h3>{{ entry.question }}</h3>
                  <div class="review-mistake__meta">
                    <span>{{ entry.category }}</span>
                    <span>{{ formatTime(entry.date) }}</span>
                    <span class="mistake-flag" :class="entry.aiMarked ? 'is-ai' : 'is-low'">{{ entry.aiMarked ? 'AI 标记薄弱' : '低分' }}</span>
                  </div>
                  <button class="review-text-button review-mistake__expand" type="button" :aria-expanded="expandedMistake === entry.key" @click="expandedMistake = expandedMistake === entry.key ? null : entry.key">
                    {{ expandedMistake === entry.key ? '收起作答与点评' : '查看作答与点评' }}
                  </button>
                  <div v-if="expandedMistake === entry.key" class="review-mistake__detail">
                    <p v-if="entry.weakReason"><strong>薄弱方向</strong>{{ entry.weakReason }}</p>
                    <p><strong>你的回答</strong>{{ entry.userAnswer || '本题没有保存作答内容。' }}</p>
                    <p><strong>AI 点评</strong>{{ entry.scoreComment || '报告没有提供本题点评。' }}</p>
                  </div>
                </div>
                <div class="review-mistake__score" :class="`score-${scoreTone(entry.score)}`">
                  <strong>{{ entry.score }}</strong><span>/ 5</span>
                  <i aria-hidden="true"><b :style="{ width: scoreWidth(entry.score) }"></b></i>
                </div>
                <button class="review-outline-button" type="button" @click="onMistakeAction(entry)">
                  <svg v-if="matchingQueueItem(entry)" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 11a8 8 0 1 1 2.2 5.5M4 5v6h6" /></svg>
                  <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M14 3h7v7M10 14 21 3M19 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2h6" /></svg>
                  {{ matchingQueueItem(entry) ? '去复习' : '查看本场报告' }}
                </button>
              </article>
            </div>
            <div class="review-mistakes__foot">
              <span>复习队列与面试报告分开管理</span>
              <button class="review-link-button" type="button" @click="router.push('/interviews')">查看面试记录 <span aria-hidden="true">→</span></button>
            </div>
          </section>
        </div>

        <aside class="review-right-column">
          <section class="review-side-panel review-weak-panel" aria-labelledby="weak-title">
            <div class="review-side-panel__head">
              <div>
                <h2 id="weak-title">薄弱知识点</h2>
                <p>{{ reportsLoading ? '正在读取面试评估' : `来自最近 ${reports.filter(({ report }) => report.reportStatus === 2).length} 场已生成报告` }}</p>
              </div>
              <svg class="review-side-panel__mark" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 19V5M4 19h17M8 15l3-4 3 2 5-7" /></svg>
            </div>

            <div v-if="reportsLoading" class="review-weak-skeleton" aria-label="正在加载薄弱知识点"><i></i><i></i><i></i></div>
            <div v-else-if="weakEntries.length" class="review-weak-list">
              <article v-for="entry in weakEntries" :key="entry.key" class="review-weak">
                <button class="review-weak__open" type="button" :aria-label="`查看${entry.category}相关错题`" @click="filterWeakCategory(entry.category)">
                  <span class="review-weak__top">
                    <strong>{{ entry.category }}</strong>
                    <span v-if="entry.score !== null" class="review-weak__score" :class="`score-${scoreTone(entry.score)}`">{{ entry.score.toFixed(1) }} / 5</span>
                    <span v-else class="review-weak__score">AI 标记</span>
                  </span>
                  <span v-if="entry.score !== null" class="review-weak__track" :class="`tone-${scoreTone(entry.score)}`"><i :style="{ width: scoreWidth(entry.score) }"></i></span>
                  <span class="review-weak__reason">{{ entry.reason }}</span>
                  <span class="review-weak__source">{{ entry.reportCount }} 场报告 · {{ entry.evidenceCount }} 道关联题 <span aria-hidden="true">→</span></span>
                </button>
              </article>
            </div>
            <div v-else class="review-side-empty">
              <span v-if="reportLoadError">报告读取不完整，可刷新后重试。</span>
              <span v-else-if="hasCompletedReports">最近的报告没有标记薄弱知识点。</span>
              <span v-else>完成面试并生成报告后，这里会整理需要加强的方向。</span>
              <button v-if="!hasCompletedReports" type="button" class="review-link-button" @click="router.push('/interviews/new')">去模拟面试</button>
            </div>
          </section>

          <section class="review-side-panel review-tips-panel" aria-labelledby="tips-title">
            <div class="review-side-panel__head">
              <div>
                <h2 id="tips-title">面试表达练习</h2>
                <p>把复习结果带回下一场面试</p>
              </div>
              <svg class="review-side-panel__mark" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 4h14v16H5zM8 8h8M8 12h8M8 16h5" /></svg>
            </div>
            <ol class="review-tip-list">
              <li>
                <span>01</span>
                <div><strong>先给结论</strong><p>第一句话说明核心判断，再补充原因与边界。</p></div>
              </li>
              <li>
                <span>02</span>
                <div><strong>用经历支撑观点</strong><p>说清你负责的动作、遇到的约束和结果。</p></div>
              </li>
              <li>
                <span>03</span>
                <div><strong>把不确定说完整</strong><p>说明已知条件、推理过程，以及还需要验证什么。</p></div>
              </li>
            </ol>
            <button class="review-tips-cta" type="button" @click="router.push('/interviews/new')">
              开始一场模拟面试
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6" /></svg>
            </button>
          </section>
        </aside>
      </div>
    </main>
  </div>
</template>

<style scoped>
.review-workspace {
  min-height: 100%;
  color: #0f172a;
  background: #f8fafc;
}

.review-wrap {
  width: min(100%, 1280px);
  margin: 0 auto;
  padding-right: clamp(22px, 3.2vw, 48px);
  padding-left: clamp(22px, 3.2vw, 48px);
}

.review-topbar {
  background: #fff;
  border-bottom: 1px solid #dfe7f2;
}

.review-topbar__inner {
  min-height: 94px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}

.review-title h1 {
  margin: 0;
  color: #0b1830;
  font-size: 26px;
  line-height: 1.25;
  font-weight: 700;
}

.review-title p {
  margin: 7px 0 0;
  color: #526987;
  font-size: 14px;
  line-height: 1.5;
}

.review-date {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  padding: 9px 14px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #526987;
  font-size: 13px;
  white-space: nowrap;
}

.review-date svg { width: 16px; height: 16px; color: #2563eb; }

.review-content { padding-top: 44px; padding-bottom: 72px; }

.review-hero {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(220px, 260px) auto;
  align-items: center;
  gap: clamp(24px, 3vw, 42px);
  padding: 30px 34px;
  border: 1px solid #dfe7f2;
  border-radius: 18px;
  background: #fff;
  box-shadow: 0 4px 20px rgb(15 23 42 / 3%);
  animation: review-arrive 440ms cubic-bezier(.2, .7, .25, 1) both;
}

.review-hero__copy h2 {
  margin: 0;
  color: #111c32;
  font-size: 22px;
  line-height: 1.35;
  font-weight: 700;
}

.review-hero__copy p {
  margin: 9px 0 0;
  color: #526987;
  font-size: 14px;
  line-height: 1.6;
}

.review-hero__progress { min-width: 0; }

.review-progress__labels {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
  color: #526987;
  font-size: 13px;
}

.review-progress__labels strong {
  color: #2563eb;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 15px;
}

.review-progress__labels small { color: #8a9ab0; font: inherit; font-size: 12px; }

.review-progress__track {
  display: block;
  height: 8px;
  overflow: hidden;
  border-radius: 99px;
  background: #e8edf5;
}

.review-progress__track span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, #60a5fa, #2563eb);
  transition: width 420ms cubic-bezier(.2, .8, .25, 1);
}

.review-hero__progress > small {
  display: block;
  margin-top: 8px;
  color: #6b7f9b;
  font-size: 12px;
}

.review-hero__action { display: grid; justify-items: end; gap: 8px; }

.review-primary {
  min-height: 46px;
  display: inline-flex;
  justify-content: center;
  align-items: center;
  gap: 9px;
  padding: 0 21px;
  border: 1px solid #2563eb;
  border-radius: 10px;
  background: #2563eb;
  color: #fff;
  box-shadow: 0 3px 10px rgb(37 99 235 / 20%);
  font: inherit;
  font-size: 14px;
  font-weight: 650;
  cursor: pointer;
  transition: background 160ms ease, box-shadow 160ms ease, transform 160ms ease;
}

.review-primary svg { width: 16px; height: 16px; }
.review-primary:hover:not(:disabled) { background: #1d4ed8; box-shadow: 0 6px 15px rgb(37 99 235 / 24%); transform: translateY(-1px); }
.review-primary:disabled { border-color: #cbd5e1; background: #cbd5e1; box-shadow: none; cursor: not-allowed; }
.review-hero__action > span { color: #7789a2; font-size: 12px; text-align: right; }
.review-primary--compact { min-height: 40px; padding: 0 17px; font-size: 13px; }

.review-columns {
  display: grid;
  grid-template-columns: minmax(0, 7fr) minmax(290px, 3fr);
  align-items: start;
  gap: 40px;
  margin-top: 48px;
}

.review-left-column { display: grid; gap: 52px; min-width: 0; }
.review-right-column { display: grid; gap: 30px; min-width: 0; }
.review-section { min-width: 0; }

.review-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  margin-bottom: 18px;
}

.review-section__head h2,
.review-side-panel__head h2 {
  margin: 0;
  color: #111c32;
  font-size: 19px;
  line-height: 1.35;
  font-weight: 700;
}

.review-section__head p,
.review-side-panel__head p {
  margin: 6px 0 0;
  color: #647991;
  font-size: 13px;
  line-height: 1.5;
}

.review-head__tools { display: flex; align-items: center; gap: 8px; }

.review-segment {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px;
  border: 1px solid #dfe7f2;
  border-radius: 999px;
  background: #fff;
}

.review-segment button {
  min-height: 30px;
  padding: 0 12px;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: #667b98;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  transition: color 150ms ease, background 150ms ease;
}

.review-segment button:hover { background: #eff6ff; color: #1d4ed8; }
.review-segment button.is-active { background: #2563eb; color: #fff; font-weight: 600; }

.review-icon-button {
  width: 36px;
  height: 36px;
  display: grid;
  place-items: center;
  border: 1px solid #dfe7f2;
  border-radius: 10px;
  background: #fff;
  color: #526987;
  cursor: pointer;
  transition: border-color 150ms ease, color 150ms ease, background 150ms ease;
}

.review-icon-button:hover:not(:disabled) { border-color: #93c5fd; background: #eff6ff; color: #2563eb; }
.review-icon-button:disabled { opacity: .55; cursor: wait; }
.review-icon-button svg { width: 17px; height: 17px; }
.is-spinning { animation: review-spin 1s linear infinite; }

.review-task-list,
.review-mistake-list {
  overflow: hidden;
  padding: 6px 12px;
  border: 1px solid #dfe7f2;
  border-radius: 16px;
  background: #fff;
  box-shadow: 0 4px 20px rgb(15 23 42 / 3%);
}

.review-task {
  display: flex;
  align-items: center;
  gap: 18px;
  padding: 21px 12px;
  transition: background 180ms ease, opacity 180ms ease;
}

.review-task + .review-task,
.review-mistake + .review-mistake { border-top: 1px solid #edf1f6; }
.review-task:hover { background: #f8fbff; }
.review-task.is-done { opacity: .72; }
.review-task.is-active { background: #f5f9ff; }

.review-task__index {
  flex: 0 0 28px;
  color: #8ea0b8;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 12px;
  text-align: center;
}

.review-task__main { flex: 1 1 auto; min-width: 0; }
.review-task__title-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.review-task__title-row h3 { margin: 0; color: #15223a; font-size: 15px; line-height: 1.55; font-weight: 650; }

.review-badge {
  padding: 4px 9px;
  border-radius: 999px;
  background: #eff6ff;
  color: #2855a8;
  font-size: 11px;
  line-height: 1.3;
  font-weight: 600;
  white-space: nowrap;
}

.review-badge.source-llm { background: #f1f5f9; color: #475569; }
.review-badge.source-none { background: #fff7ed; color: #9a3412; }

.review-task__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 5px 14px;
  margin-top: 10px;
  color: #526987;
  font-size: 13px;
  line-height: 1.5;
}

.review-task__meta span + span::before { content: '·'; margin-right: 14px; color: #b7c4d4; }
.review-task__actions { display: flex; flex: 0 0 auto; align-items: center; gap: 12px; }
.task-state { color: #71849e; font-size: 12px; white-space: nowrap; }
.task-state.is-processing { color: #c2410c; }
.task-state.is-complete { color: #059669; }

.review-task__button,
.review-outline-button {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 12px;
  border: 1px solid #dbeafe;
  border-radius: 9px;
  background: #eff6ff;
  color: #2563eb;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: background 150ms ease, border-color 150ms ease, transform 150ms ease;
}

.review-task__button svg,
.review-outline-button svg { width: 15px; height: 15px; }
.review-task__button:hover:not(:disabled), .review-outline-button:hover { background: #dbeafe; border-color: #bfdbfe; transform: translateY(-1px); }
.review-task__button:disabled { opacity: .5; cursor: not-allowed; }

.review-empty {
  min-height: 188px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  gap: 8px;
  padding: 28px;
  color: #71849e;
  text-align: center;
}

.review-empty strong { color: #263752; font-size: 15px; font-weight: 650; }
.review-empty span { font-size: 13px; line-height: 1.6; }
.review-empty--inline { min-height: 160px; }
.review-link-button { padding: 0; border: 0; background: none; color: #2563eb; font: inherit; font-size: 13px; font-weight: 600; cursor: pointer; }
.review-link-button:hover { color: #1d4ed8; text-decoration: underline; text-underline-offset: 3px; }

.review-focus {
  padding: 26px 28px;
  border: 1px solid #bfdbfe;
  border-radius: 16px;
  background: linear-gradient(145deg, #fff 0%, #f5f9ff 100%);
  box-shadow: 0 8px 24px rgb(37 99 235 / 7%);
  animation: review-expand 240ms cubic-bezier(.2, .7, .25, 1) both;
}

.review-focus__head { display: flex; align-items: flex-start; justify-content: space-between; gap: 18px; }
.review-eyebrow { margin: 0 0 5px; color: #526987; font-size: 12px; line-height: 1.4; }
.review-focus__head h2 { margin: 0; color: #12203b; font-size: 19px; line-height: 1.4; }
.review-text-button { padding: 2px 0; border: 0; background: none; color: #526987; font: inherit; font-size: 12px; cursor: pointer; }
.review-text-button:hover { color: #2563eb; }
.review-focus__question { margin: 20px 0 18px; color: #15223a; font-size: 18px; line-height: 1.7; font-weight: 650; }

.review-material {
  padding: 16px 18px;
  margin-bottom: 20px;
  border: 1px solid #e4ebf4;
  border-radius: 12px;
  background: #fff;
}

.review-material__label { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; color: #526987; font-size: 12px; font-weight: 650; }
.review-material__label svg { width: 16px; height: 16px; color: #2563eb; }
.review-material p { margin: 0; color: #344761; font-size: 14px; line-height: 1.7; white-space: pre-wrap; }
.review-answer-label { display: block; margin: 18px 0 8px; color: #30445e; font-size: 13px; font-weight: 650; }

.review-answer-input {
  width: 100%;
  min-height: 132px;
  padding: 13px 15px;
  resize: vertical;
  border: 1px solid #cdd8e7;
  border-radius: 10px;
  outline: 0;
  background: #fff;
  color: #15223a;
  font: inherit;
  font-size: 14px;
  line-height: 1.65;
  transition: border-color 160ms ease, box-shadow 160ms ease;
}

.review-answer-input::placeholder { color: #8394aa; }
.review-answer-input:focus { border-color: #60a5fa; box-shadow: 0 0 0 3px rgb(37 99 235 / 12%); }
.review-answer-input:disabled { background: #f1f5f9; color: #64748b; cursor: not-allowed; }
.review-answer-footer { display: flex; align-items: center; justify-content: space-between; gap: 15px; margin-top: 12px; }
.review-answer-footer > span { color: #8292a8; font-size: 12px; }

.review-receipt {
  display: grid;
  grid-template-columns: 78px minmax(0, 1fr);
  gap: 18px;
  padding: 18px;
  border: 1px solid #cfe3ff;
  border-radius: 12px;
  background: #fff;
  animation: review-expand 240ms ease both;
}

.review-receipt__score { color: #2563eb; text-align: center; }
.review-receipt__score strong { display: block; font-size: 34px; line-height: 1.15; font-weight: 700; }
.review-receipt__score span { color: #71849e; font-size: 11px; }
.review-receipt__copy h3 { margin: 0 0 6px; color: #172640; font-size: 15px; }
.review-receipt__copy > p { margin: 0; color: #344761; font-size: 14px; line-height: 1.7; white-space: pre-wrap; }
.review-receipt__copy > .review-receipt__move { margin-top: 10px; color: #526987; font-size: 12px; }
.review-reference { margin-top: 11px; color: #405570; font-size: 13px; }
.review-reference summary { color: #2563eb; cursor: pointer; }
.review-reference p { margin: 8px 0 0; line-height: 1.7; white-space: pre-wrap; }
.review-receipt__copy > .review-primary { margin-top: 16px; }

.review-section__head--stacked { align-items: flex-start; flex-direction: column; gap: 14px; }
.mistake-tools { width: 100%; display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }

.review-search {
  min-width: 220px;
  width: min(100%, 260px);
  height: 38px;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 0 11px;
  border: 1px solid #d7e0eb;
  border-radius: 9px;
  background: #fff;
  color: #7286a0;
  transition: border-color 150ms ease, box-shadow 150ms ease;
}

.review-search:focus-within { border-color: #60a5fa; box-shadow: 0 0 0 3px rgb(37 99 235 / 10%); }
.review-search svg { flex: 0 0 auto; width: 16px; height: 16px; }
.review-search input { width: 100%; min-width: 0; border: 0; outline: 0; background: transparent; color: #15223a; font: inherit; font-size: 13px; }
.review-search input::placeholder { color: #8292a8; }
.review-segment--wrap { flex-wrap: wrap; }

.review-mistake { display: flex; align-items: center; gap: 18px; padding: 20px 12px; }
.review-mistake__main { flex: 1 1 auto; min-width: 0; }
.review-mistake__main h3 { margin: 0; color: #182640; font-size: 15px; line-height: 1.55; font-weight: 650; }
.review-mistake__meta { display: flex; align-items: center; flex-wrap: wrap; gap: 7px 13px; margin-top: 8px; color: #60748e; font-size: 12px; }
.review-mistake__meta > span + span::before { content: '·'; margin-right: 13px; color: #bac6d5; }
.mistake-flag { font-weight: 600; }
.mistake-flag.is-low { color: #b9382f; }
.mistake-flag.is-ai { color: #a4510b; }
.review-mistake__expand { display: block; margin-top: 8px; }

.review-mistake__detail {
  display: grid;
  gap: 9px;
  padding: 13px 15px;
  margin-top: 12px;
  border-radius: 10px;
  background: #f5f8fc;
  animation: review-expand 180ms ease both;
}

.review-mistake__detail p { display: grid; grid-template-columns: 78px minmax(0, 1fr); gap: 10px; margin: 0; color: #405570; font-size: 13px; line-height: 1.65; white-space: pre-wrap; }
.review-mistake__detail strong { color: #243852; font-size: 12px; }

.review-mistake__score { flex: 0 0 56px; display: grid; grid-template-columns: auto auto; justify-content: center; align-items: baseline; column-gap: 3px; }
.review-mistake__score strong { font-size: 18px; line-height: 1.1; }
.review-mistake__score span { color: #8a9ab0; font-size: 10px; }
.review-mistake__score i { grid-column: 1 / -1; width: 48px; height: 4px; overflow: hidden; margin-top: 6px; border-radius: 99px; background: #e8edf5; }
.review-mistake__score i b { display: block; height: 100%; border-radius: inherit; background: currentColor; }
.score-low { color: #c24136; }
.score-mid { color: #c15b0a; }
.score-high { color: #059669; }
.score-neutral { color: #64748b; }

.review-outline-button { flex: 0 0 auto; border-color: #d7e0eb; background: #fff; color: #3e5878; }
.review-outline-button:hover { color: #2563eb; }
.review-mistakes__foot { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 13px 12px 5px; color: #7b8da5; font-size: 12px; }
.review-mistakes__foot .review-link-button { font-size: 12px; }
.review-data-note { display: flex; align-items: center; justify-content: center; gap: 14px; min-height: 110px; padding: 20px; color: #60748e; font-size: 13px; }
.review-data-note--error { flex-wrap: wrap; color: #9a3412; }

.review-side-panel {
  padding: 25px 26px;
  border: 1px solid #dfe7f2;
  border-radius: 16px;
  background: #fff;
  box-shadow: 0 4px 20px rgb(15 23 42 / 3%);
  animation: review-arrive 480ms cubic-bezier(.2, .7, .25, 1) both;
}

.review-side-panel__head { display: flex; align-items: flex-start; justify-content: space-between; gap: 18px; }
.review-side-panel__head h2 { font-size: 17px; }
.review-side-panel__head p { color: #71849e; font-size: 12px; }
.review-side-panel__mark { flex: 0 0 auto; width: 22px; height: 22px; color: #2563eb; }
.review-weak-list { margin-top: 12px; }
.review-weak + .review-weak { border-top: 1px solid #edf1f6; }

.review-weak__open {
  width: 100%;
  display: grid;
  gap: 10px;
  padding: 19px 0;
  border: 0;
  background: transparent;
  color: inherit;
  text-align: left;
  cursor: pointer;
}

.review-weak__top { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
.review-weak__top strong { color: #1b2a44; font-size: 14px; font-weight: 650; }
.review-weak__score { color: #60748e; font-size: 12px; font-weight: 650; white-space: nowrap; }
.review-weak__score.score-low { color: #c24136; }
.review-weak__score.score-mid { color: #c15b0a; }
.review-weak__score.score-high { color: #059669; }
.review-weak__track { display: block; height: 6px; overflow: hidden; border-radius: 99px; background: #e8edf5; }
.review-weak__track i { display: block; height: 100%; border-radius: inherit; background: #2563eb; transition: width 500ms cubic-bezier(.2, .8, .25, 1); }
.review-weak__track.tone-low i { background: #dc2626; }
.review-weak__track.tone-mid i { background: #ea580c; }
.review-weak__track.tone-high i { background: #059669; }
.review-weak__reason { color: #526987; font-size: 13px; line-height: 1.55; }
.review-weak__source { display: flex; justify-content: space-between; color: #8596ab; font-size: 11px; }
.review-weak__open:hover .review-weak__source { color: #2563eb; }
.review-side-empty { display: grid; gap: 10px; margin-top: 22px; color: #60748e; font-size: 13px; line-height: 1.6; }

.review-weak-skeleton { display: grid; gap: 20px; padding-top: 28px; }
.review-weak-skeleton i { display: block; height: 48px; border-radius: 8px; background: linear-gradient(90deg, #f1f5f9 25%, #e7edf5 45%, #f1f5f9 65%); background-size: 200% 100%; animation: review-shimmer 1.6s ease-in-out infinite; }

.review-tip-list { display: grid; gap: 0; padding: 0; margin: 15px 0 0; list-style: none; }
.review-tip-list li { display: grid; grid-template-columns: 30px minmax(0, 1fr); gap: 12px; padding: 18px 0; border-bottom: 1px dashed #dfe7f2; }
.review-tip-list li > span { width: 24px; height: 24px; display: grid; place-items: center; border-radius: 7px; background: #dbeafe; color: #1d4ed8; font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace; font-size: 10px; }
.review-tip-list strong { color: #22334e; font-size: 13px; font-weight: 650; }
.review-tip-list p { margin: 5px 0 0; color: #60748e; font-size: 12px; line-height: 1.65; }
.review-tips-cta { width: 100%; display: flex; align-items: center; justify-content: space-between; padding: 13px 0 0; margin-top: 12px; border: 0; background: transparent; color: #2563eb; font: inherit; font-size: 13px; font-weight: 650; cursor: pointer; }
.review-tips-cta svg { width: 16px; height: 16px; transition: transform 150ms ease; }
.review-tips-cta:hover svg { transform: translateX(4px); }

.review-workspace :is(button, input, textarea, summary):focus-visible { outline: 3px solid rgb(37 99 235 / 34%); outline-offset: 2px; }
.review-workspace ::selection { background: #bfdbfe; color: #0f172a; }

@keyframes review-arrive {
  from { opacity: 0; transform: translateY(9px); }
  to { opacity: 1; transform: translateY(0); }
}

@keyframes review-expand {
  from { opacity: 0; transform: translateY(-5px); }
  to { opacity: 1; transform: translateY(0); }
}

@keyframes review-spin { to { transform: rotate(360deg); } }

@keyframes review-shimmer {
  to { background-position: -200% 0; }
}

@media (max-width: 1120px) {
  .review-columns { grid-template-columns: minmax(0, 1.8fr) minmax(270px, 1fr); gap: 28px; }
  .review-task { gap: 12px; }
  .review-task__actions { align-items: flex-end; flex-direction: column; gap: 6px; }
}

@media (max-width: 980px) {
  .review-columns { grid-template-columns: minmax(0, 1fr); gap: 48px; }
  .review-right-column { grid-template-columns: repeat(2, minmax(0, 1fr)); align-items: start; gap: 20px; }
}

@media (max-width: 720px) {
  .review-wrap { padding-right: 22px; padding-left: 22px; }
  .review-topbar__inner { min-height: 90px; }
  .review-date { display: none; }
  .review-title h1 { font-size: 24px; }
  .review-content { padding-top: 26px; padding-bottom: 48px; }
  .review-hero { grid-template-columns: minmax(0, 1fr); gap: 18px; padding: 24px; }
  .review-hero__copy h2 { font-size: 20px; }
  .review-hero__action { justify-items: start; }
  .review-hero__action > span { text-align: left; }
  .review-columns { margin-top: 38px; }
  .review-section__head:not(.review-section__head--stacked) { align-items: flex-start; flex-direction: column; }
  .review-head__tools { width: 100%; justify-content: space-between; }
  .review-task { flex-wrap: wrap; padding: 18px 10px; }
  .review-task__index { width: 26px; }
  .review-task__main { flex-basis: calc(100% - 48px); }
  .review-task__actions { flex-direction: row; align-items: center; justify-content: flex-end; width: 100%; margin-left: 44px; }
  .review-task__meta { gap: 4px 8px; font-size: 12px; }
  .review-task__meta span + span::before { margin-right: 8px; }
  .review-focus { padding: 21px; }
  .review-focus__question { font-size: 16px; }
  .review-receipt { grid-template-columns: 56px minmax(0, 1fr); gap: 12px; padding: 14px; }
  .review-receipt__score strong { font-size: 28px; }
  .mistake-tools { align-items: stretch; }
  .review-search { width: 100%; }
  .review-segment--wrap { width: 100%; justify-content: flex-start; overflow-x: auto; }
  .review-segment--wrap button { flex: 0 0 auto; }
  .review-mistake { flex-wrap: wrap; gap: 12px; padding: 18px 10px; }
  .review-mistake__main { flex-basis: calc(100% - 70px); }
  .review-mistake__score { margin-left: auto; }
  .review-outline-button { margin-left: 43px; }
  .review-mistakes__foot { align-items: flex-start; flex-direction: column; }
  .review-right-column { grid-template-columns: minmax(0, 1fr); gap: 18px; }
}

@media (prefers-reduced-motion: reduce) {
  .review-workspace *, .review-workspace *::before, .review-workspace *::after {
    animation-duration: .01ms !important;
    animation-iteration-count: 1 !important;
    scroll-behavior: auto !important;
    transition-duration: .01ms !important;
  }
}
</style>
