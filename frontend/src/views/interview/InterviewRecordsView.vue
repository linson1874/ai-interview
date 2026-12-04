<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { getReport, pageInterviews, retryInterview } from '@/api/interview'
import { getResume, pageResumes } from '@/api/resume'
import { todayReview } from '@/api/review'
import type { InterviewListItemVO, ReportVO, ResumeListItemVO, ReviewItemVO } from '@/types/api'
type RecordFilter = 'all' | 'done' | 'active'
type SortOrder = 'recent' | 'highest' | 'lowest'

const router = useRouter()
const LIST_PAGE_SIZE = 50
const VIEW_PAGE_SIZE = 10

const records = ref<InterviewListItemVO[]>([])
const statRecords = ref<InterviewListItemVO[]>([])
const resumeById = ref<Record<number, ResumeListItemVO>>({})
const reviewItems = ref<ReviewItemVO[] | null>(null)
const reportById = ref<Record<number, ReportVO>>({})
const totalRecords = ref<number | null>(null)
const sourceTotal = ref(0)
const sourcePage = ref(1)
const localPage = ref(1)
const listLoading = ref(true)
const listError = ref(false)
const initialLoading = ref(true)
const statusFilter = ref<RecordFilter>('all')
const search = ref('')
const sortOrder = ref<SortOrder>('recent')
const expandedId = ref<number | null>(null)
const loadingReportId = ref<number | null>(null)
const retryingRecordId = ref<number | null>(null)
const latestReportLoading = ref(false)

const latestCompleted = computed(() => statRecords.value.find((record) => record.status === 2) ?? null)
const latestReport = computed(() => latestCompleted.value ? reportById.value[latestCompleted.value.id] ?? null : null)

const scoredRecent = computed(() =>
  statRecords.value.filter((record) => record.status === 2 && record.overallScore !== null),
)

const averageScore = computed(() => {
  if (!scoredRecent.value.length) return null
  const total = scoredRecent.value.reduce((sum, record) => sum + (record.overallScore ?? 0), 0)
  return Math.round(total / scoredRecent.value.length)
})

const weekPracticeCount = computed(() => {
  const now = new Date()
  const weekStart = new Date(now)
  weekStart.setHours(0, 0, 0, 0)
  weekStart.setDate(weekStart.getDate() - ((weekStart.getDay() + 6) % 7))
  return statRecords.value.filter((record) => {
    const createdAt = parseTime(record.createTime)
    return createdAt !== null && createdAt >= weekStart
  }).length
})

const searchValue = computed(() => search.value.trim().toLocaleLowerCase())
const hasNoInterviews = computed(() => totalRecords.value === 0 && statusFilter.value === 'all' && !searchValue.value)
const filteredRecords = computed(() => {
  let result = records.value.filter((record) => {
    if (statusFilter.value === 'done' && record.status !== 2) return false
    if (statusFilter.value === 'active' && record.status !== 0 && record.status !== 1) return false
    if (!searchValue.value) return true
    const resume = record.resumeId === null ? undefined : resumeById.value[record.resumeId]
    const haystack = [
      record.targetRole,
      resume?.targetJob,
      resume?.realName,
      `#${record.id}`,
      statusLabel(record.status),
    ].filter(Boolean).join(' ').toLocaleLowerCase()
    return haystack.includes(searchValue.value)
  })

  if (sortOrder.value === 'highest') {
    result = [...result].sort((a, b) => (b.overallScore ?? -1) - (a.overallScore ?? -1))
  } else if (sortOrder.value === 'lowest') {
    result = [...result].sort((a, b) => {
      const scoreA = a.overallScore ?? Number.POSITIVE_INFINITY
      const scoreB = b.overallScore ?? Number.POSITIVE_INFINITY
      return scoreA - scoreB
    })
  }
  return result
})

const localPageCount = computed(() => Math.max(1, Math.ceil(filteredRecords.value.length / VIEW_PAGE_SIZE)))
const visibleRecords = computed(() => {
  const start = (localPage.value - 1) * VIEW_PAGE_SIZE
  return filteredRecords.value.slice(start, start + VIEW_PAGE_SIZE)
})
const canGoPrevious = computed(() => localPage.value > 1 || sourcePage.value > 1)
const canGoNext = computed(() =>
  localPage.value < localPageCount.value || sourcePage.value * LIST_PAGE_SIZE < sourceTotal.value,
)

const trendScores = computed(() =>
  scoredRecent.value.slice(0, 5).reverse().map((record) => ({
    id: record.id,
    score: record.overallScore ?? 0,
    date: formatDate(record.createTime),
  })),
)
const trendPoints = computed(() => {
  const count = trendScores.value.length
  if (count < 2) return []
  return trendScores.value.map((item, index) => ({
    ...item,
    x: 18 + (264 * index) / (count - 1),
    y: 108 - (Math.max(0, Math.min(100, item.score)) / 100) * 82,
  }))
})
const trendLine = computed(() => trendPoints.value.map((point) => `${point.x},${point.y}`).join(' '))
const trendUnlocked = computed(() => scoredRecent.value.length >= 3)
const trendProgress = computed(() => Math.min(100, (scoredRecent.value.length / 3) * 100))
const trendRemaining = computed(() => Math.max(0, 3 - scoredRecent.value.length))

const insightWeakPoints = computed(() => latestReport.value?.reportStatus === 2
  ? (latestReport.value.weakPoints ?? []).slice(0, 2)
  : [])

watch(search, () => { localPage.value = 1 })
watch(sortOrder, () => { localPage.value = 1 })

function statusFilterParam(): 1 | 2 | undefined {
  if (statusFilter.value === 'done') return 2
  if (statusFilter.value === 'active') return 1
  return undefined
}

async function loadRecordPage(): Promise<void> {
  listLoading.value = true
  listError.value = false
  try {
    const pageVO = await pageInterviews(sourcePage.value, LIST_PAGE_SIZE, statusFilterParam())
    records.value = pageVO.list
    sourceTotal.value = pageVO.total
    await loadMissingResumes(pageVO.list)
  } catch {
    listError.value = true
  } finally {
    listLoading.value = false
  }
}

async function loadMissingResumes(rows: InterviewListItemVO[]): Promise<void> {
  const missingIds = [...new Set(rows.map((record) => record.resumeId))]
    .filter((id): id is number => id !== null && id > 0)
  const missing = missingIds.filter((id) => !resumeById.value[id])
  if (!missing.length) return
  const results = await Promise.allSettled(missing.map((id) => getResume(id)))
  const next = { ...resumeById.value }
  results.forEach((result, index) => {
    const resumeId = missing[index]
    if (result.status === 'fulfilled' && resumeId !== undefined) next[resumeId] = result.value
  })
  resumeById.value = next
}

async function loadReport(id: number, forLatestInsight = false): Promise<void> {
  if (reportById.value[id]) return
  if (forLatestInsight) latestReportLoading.value = true
  loadingReportId.value = id
  try {
    const report = await getReport(id)
    reportById.value = { ...reportById.value, [id]: report }
  } catch {
    // The shared interceptor owns request errors; the rest of the records page remains usable.
  } finally {
    loadingReportId.value = null
    if (forLatestInsight) latestReportLoading.value = false
  }
}

async function loadInitial(): Promise<void> {
  initialLoading.value = true
  listLoading.value = true
  listError.value = false
  const [interviewResult, resumeResult, reviewResult] = await Promise.allSettled([
    pageInterviews(1, LIST_PAGE_SIZE),
    pageResumes(1, 50),
    todayReview(),
  ])

  if (interviewResult.status === 'fulfilled') {
    records.value = interviewResult.value.list
    statRecords.value = interviewResult.value.list
    totalRecords.value = interviewResult.value.total
    sourceTotal.value = interviewResult.value.total
  } else {
    listError.value = true
  }
  if (resumeResult.status === 'fulfilled') {
    resumeById.value = Object.fromEntries(resumeResult.value.list.map((resume) => [resume.id, resume]))
  }
  if (reviewResult.status === 'fulfilled') reviewItems.value = reviewResult.value

  if (interviewResult.status === 'fulfilled') await loadMissingResumes(interviewResult.value.list)
  listLoading.value = false
  initialLoading.value = false

  const latest = latestCompleted.value
  if (latest) void loadReport(latest.id, true)
}

function setFilter(filter: RecordFilter): void {
  if (statusFilter.value === filter) return
  statusFilter.value = filter
  sourcePage.value = 1
  localPage.value = 1
  expandedId.value = null
  void loadRecordPage()
}

async function nextPage(): Promise<void> {
  if (localPage.value < localPageCount.value) {
    localPage.value += 1
    return
  }
  if (sourcePage.value * LIST_PAGE_SIZE >= sourceTotal.value) return
  sourcePage.value += 1
  localPage.value = 1
  expandedId.value = null
  await loadRecordPage()
}

async function previousPage(): Promise<void> {
  if (localPage.value > 1) {
    localPage.value -= 1
    return
  }
  if (sourcePage.value <= 1) return
  sourcePage.value -= 1
  expandedId.value = null
  await loadRecordPage()
  localPage.value = localPageCount.value
}

function openRecord(record: InterviewListItemVO): void {
  if (record.status === 2) {
    openReport(record)
  } else if (record.status === 1) {
    openAnswer(record)
  } else {
    void toggleExpanded(record)
  }
}

function openReport(record: InterviewListItemVO): void {
  const query: Record<string, string> = {
    createTime: record.createTime,
  }
  if (record.resumeId != null) {
    query.resumeId = String(record.resumeId)
    const targetJob = resumeById.value[record.resumeId]?.targetJob
    if (targetJob) query.targetJob = targetJob
  }
  if (record.targetRole) query.targetRole = record.targetRole
  void router.push({ path: `/interviews/${record.id}/report`, query })
}

function openAnswer(record: InterviewListItemVO): void {
  const query: Record<string, string> = {}
  if (record.resumeId != null) {
    query.resumeId = String(record.resumeId)
    const resume = resumeById.value[record.resumeId]
    if (resume?.realName) query.resumeName = resume.realName
    if (resume?.targetJob) query.targetRole = resume.targetJob
  }
  if (record.targetRole) query.targetRole = record.targetRole
  void router.push({ path: `/interviews/${record.id}/answer`, query })
}

async function toggleExpanded(record: InterviewListItemVO): Promise<void> {
  if (expandedId.value === record.id) {
    expandedId.value = null
    return
  }
  expandedId.value = record.id
  if (record.status === 2) await loadReport(record.id)
}

async function retryGeneration(record: InterviewListItemVO): Promise<void> {
  retryingRecordId.value = record.id
  try {
    await retryInterview(record.id)
    await loadRecordPage()
  } catch {
    // The shared interceptor reports retry failures.
  } finally {
    retryingRecordId.value = null
  }
}

function repeatInterview(record: InterviewListItemVO): void {
  const query: Record<string, string> = {}
  if (record.resumeId != null) {
    query.resumeId = String(record.resumeId)
  }
  if (record.targetRole) {
    query.targetRole = record.targetRole
  }
  void router.push({ path: '/interviews/new', query })
}

function statusLabel(status: InterviewListItemVO['status']): string {
  if (status === 0) return '排队中'
  if (status === 1) return '练习中'
  if (status === 2) return '已完成'
  if (status === 3) return '生成失败'
  return '已取消'
}

function statusClass(status: InterviewListItemVO['status']): string {
  if (status === 2) return 'is-complete'
  if (status === 1) return 'is-active'
  if (status === 3) return 'is-failed'
  if (status === 5) return 'is-cancelled'
  return 'is-waiting'
}

function recordTitle(record: InterviewListItemVO): string {
  if (record.targetRole) return record.targetRole
  const resume = record.resumeId === null ? undefined : resumeById.value[record.resumeId]
  return resume?.targetJob || resume?.realName || `面试场次 #${record.id}`
}

function resumeDescription(record: InterviewListItemVO): string {
  const resume = record.resumeId === null ? undefined : resumeById.value[record.resumeId]
  return resume?.targetJob && resume.realName ? resume.realName : `${record.questionCount} 道题`
}

function parseTime(value: string): Date | null {
  const date = new Date(value.replace(' ', 'T'))
  return Number.isNaN(date.getTime()) ? null : date
}

function formatDate(value: string): string {
  return value.replace('T', ' ').slice(0, 16)
}

function categoryMetrics(report: ReportVO | null): { name: string; score: number | null }[] {
  const categories = ['八股', '项目', '场景', 'HR']
  return categories.map((name) => {
    const values = (report?.details ?? [])
      .filter((detail) => detail.category === name && detail.score !== null)
      .map((detail) => detail.score as number)
    return {
      name,
      score: values.length ? values.reduce((sum, value) => sum + value, 0) / values.length : null,
    }
  })
}

function dimensionClass(score: number | null): string {
  if (score === null) return ''
  if (score < 3) return 'is-low'
  if (score < 4) return 'is-mid'
  return 'is-high'
}

function dimensionWidth(score: number | null): string {
  return score === null ? '0%' : `${Math.max(0, Math.min(100, (score / 5) * 100))}%`
}

onMounted(loadInitial)
</script>

<template>
  <section class="records-workspace" aria-labelledby="records-title">
    <header class="records-topbar">
      <div class="records-topbar__inner">
        <div class="records-topbar__copy">
          <h1 id="records-title">面试记录</h1>
          <p>查看每场练习的过程与分析结果，找到下一次该练什么。</p>
        </div>
        <button class="primary-button" type="button" @click="router.push('/interviews/new')">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>
          开始新面试
        </button>
      </div>
    </header>

    <main class="records-content">
      <div class="records-content__inner">
        <section class="stats" aria-label="练习统计" :aria-busy="initialLoading">
          <div class="stat">
            <span class="stat__label">累计场次</span>
            <strong class="stat__value">{{ totalRecords ?? '—' }}<small v-if="totalRecords !== null">场</small></strong>
          </div>
          <div class="stat">
            <span class="stat__label">最近 50 场均分</span>
            <strong class="stat__value stat__value--accent">{{ averageScore ?? '—' }}<small v-if="averageScore !== null">分</small></strong>
          </div>
          <div class="stat">
            <span class="stat__label">今日待复习</span>
            <strong class="stat__value">{{ reviewItems?.length ?? '—' }}<small v-if="reviewItems !== null">项</small></strong>
          </div>
          <div class="stat">
            <span class="stat__label">近 50 场本周练习</span>
            <strong class="stat__value">{{ weekPracticeCount }}<small>场</small></strong>
          </div>
        </section>
        <p class="stats-note">均分与本周练习按最近 50 场记录计算</p>

        <div class="toolbar" aria-label="记录筛选和搜索">
          <div class="filters" role="group" aria-label="记录筛选">
            <button type="button" class="filter-button" :class="{ 'filter-button--active': statusFilter === 'all' }" :aria-pressed="statusFilter === 'all'" @click="setFilter('all')">全部</button>
            <button type="button" class="filter-button" :class="{ 'filter-button--active': statusFilter === 'done' }" :aria-pressed="statusFilter === 'done'" @click="setFilter('done')">已完成</button>
            <button type="button" class="filter-button" :class="{ 'filter-button--active': statusFilter === 'active' }" :aria-pressed="statusFilter === 'active'" @click="setFilter('active')">练习中</button>
          </div>
          <span class="toolbar__spacer"></span>
          <label class="search-box">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><circle cx="11" cy="11" r="7" /><path d="m16 16 4 4" /></svg>
            <input v-model="search" type="search" placeholder="搜索岗位 / 简历名称" aria-label="搜索岗位或简历名称" />
          </label>
          <select v-model="sortOrder" class="sort-select" aria-label="排序方式">
            <option value="recent">最近练习</option>
            <option value="highest">分数最高</option>
            <option value="lowest">分数最低</option>
          </select>
        </div>

        <section class="record-list" aria-label="面试记录列表" :aria-busy="listLoading">
          <div v-if="listLoading" class="loading-list" aria-label="正在加载面试记录">
            <div v-for="n in 3" :key="n" class="record-skeleton"><i></i><span><b></b><em></em></span><small></small></div>
          </div>
          <div v-else-if="listError" class="list-message">
            <strong>面试记录暂时无法读取</strong>
            <button type="button" @click="loadInitial">重新加载</button>
          </div>
          <div v-else-if="filteredRecords.length === 0" class="list-message list-message--empty">
            <strong>{{ hasNoInterviews ? '还没有面试记录' : '没有匹配的记录' }}</strong>
            <p>{{ hasNoInterviews ? '开始一场模拟面试，完成后记录会出现在这里。' : '试试更短的关键词，或切换记录筛选。' }}</p>
            <button v-if="hasNoInterviews" type="button" class="primary-button" @click="router.push('/interviews/new')">开始新面试</button>
            <button v-else type="button" class="text-action" @click="search = ''; setFilter('all')">清除筛选</button>
          </div>

          <article v-for="record in visibleRecords" v-else :key="record.id" class="record-item" :class="{ 'record-item--expanded': expandedId === record.id }">
            <div class="record-row">
              <button class="record-main" type="button" :aria-label="`${recordTitle(record)}，${statusLabel(record.status)}，${record.status === 2 ? '查看面试评估' : record.status === 1 ? '继续面试' : '打开详情'}`" @click="openRecord(record)">
                <span class="record-icon" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" /><path d="M14 2v6h6" /></svg>
                </span>
                <span class="record-copy">
                  <strong class="record-title">{{ recordTitle(record) }}</strong>
                  <span class="record-meta">
                    {{ resumeDescription(record) }}<i aria-hidden="true">·</i>{{ record.questionCount }} 道题<i aria-hidden="true">·</i>{{ formatDate(record.createTime) }}
                  </span>
                </span>
              </button>
              <div class="record-score">
                <strong :class="{ 'record-score__num--empty': record.overallScore === null }">{{ record.overallScore ?? '—' }}</strong>
                <small>综合分</small>
              </div>
              <span class="status-pill" :class="statusClass(record.status)"><i aria-hidden="true"></i>{{ statusLabel(record.status) }}</span>
              <button class="expand-button" type="button" :aria-label="`${expandedId === record.id ? '收起' : '展开'}${recordTitle(record)}摘要`" :aria-expanded="expandedId === record.id" @click="toggleExpanded(record)">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
              </button>
            </div>

            <div v-if="expandedId === record.id" class="record-details">
              <div v-if="record.status === 2 && loadingReportId === record.id" class="detail-loading">正在读取本场报告…</div>
              <template v-else-if="record.status === 2 && reportById[record.id]?.reportStatus === 2">
                <div class="detail-grid">
                  <div class="detail-column">
                    <h2>题型表现</h2>
                    <div class="dimensions">
                      <div v-for="metric in categoryMetrics(reportById[record.id] ?? null)" :key="metric.name" class="dimension" :class="dimensionClass(metric.score)">
                        <span class="dimension__name">{{ metric.name }}</span>
                        <span class="dimension__track"><i :style="{ width: dimensionWidth(metric.score) }"></i></span>
                        <strong>{{ metric.score === null ? '—' : `${metric.score.toFixed(1)} / 5` }}</strong>
                      </div>
                    </div>
                  </div>
                  <div class="detail-column">
                    <h2>本场评估</h2>
                    <p class="report-summary">{{ reportById[record.id]?.summary || '报告暂无整体评估。' }}</p>
                    <div v-if="reportById[record.id]?.weakPoints?.length" class="weak-tags">
                      <span v-for="(weakPoint, index) in (reportById[record.id]?.weakPoints ?? [])" :key="`${weakPoint.category}-${index}`">{{ weakPoint.category }} · {{ weakPoint.reason }}</span>
                    </div>
                  </div>
                  <div class="detail-actions">
                    <button class="solid-button" type="button" @click="openReport(record)">查看完整报告</button>
                    <button class="outline-button" type="button" @click="repeatInterview(record)">再练一次这个岗位</button>
                  </div>
                </div>
              </template>
              <div v-else-if="record.status === 2" class="detail-message">
                {{ reportById[record.id]?.reportStatus === 3 ? '报告生成失败，可进入报告页重新生成。' : '本场报告正在生成，稍后进入报告页查看结果。' }}
                <button class="text-action" type="button" @click="openReport(record)">打开报告页</button>
              </div>
              <div v-else-if="record.status === 3" class="detail-message">
                本场题目生成失败，可以重试同一场次。
                <button class="text-action" type="button" :disabled="retryingRecordId === record.id" @click="retryGeneration(record)">{{ retryingRecordId === record.id ? '正在重试…' : '重试生成' }}</button>
              </div>
              <div v-else-if="record.status === 0" class="detail-message">题目正在后台准备，完成后可从这里继续作答。</div>
              <div v-else-if="record.status === 1" class="detail-message">
                本场面试仍在进行中。
                <button class="text-action" type="button" @click="openAnswer(record)">继续面试</button>
              </div>
              <div v-else class="detail-message">这场面试已取消。</div>
            </div>
          </article>
        </section>

        <footer v-if="!listLoading && !listError && sourceTotal > 0" class="list-footer">
          <span>{{ filteredRecords.length ? `当前批次 ${filteredRecords.length} 条匹配 · 第 ${localPage} / ${localPageCount} 页` : '当前批次没有匹配记录' }}<template v-if="sourceTotal > LIST_PAGE_SIZE"> · 数据第 {{ sourcePage }} / {{ Math.ceil(sourceTotal / LIST_PAGE_SIZE) }} 批</template></span>
          <div class="pager-controls">
            <button type="button" :disabled="!canGoPrevious" @click="previousPage">上一页</button>
            <button type="button" :disabled="!canGoNext" @click="nextPage">下一页</button>
          </div>
        </footer>

        <section class="insights" aria-label="练习洞察">
          <article class="insight-card trend-card">
            <h2>分数趋势</h2>
            <p class="insight-sub">最近已评面试的综合得分</p>
            <div class="trend-chart" :class="{ 'trend-chart--locked': !trendUnlocked }">
              <svg v-if="trendUnlocked" viewBox="0 0 300 126" preserveAspectRatio="none" role="img" aria-label="最近五场综合分趋势">
                <line x1="14" y1="108" x2="286" y2="108" stroke="#e2e8f0" stroke-width="1" />
                <polyline :points="trendLine" fill="none" stroke="#2563eb" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" />
                <circle v-for="point in trendPoints" :key="point.id" :cx="point.x" :cy="point.y" r="4" fill="#fff" stroke="#2563eb" stroke-width="2.5" />
              </svg>
              <template v-else>
                <svg viewBox="0 0 300 60" preserveAspectRatio="none" aria-hidden="true">
                  <path d="M4 49 65 39 124 43 181 24 240 31 296 10" fill="none" stroke="#dfe7f2" stroke-width="2" stroke-dasharray="5 5" stroke-linecap="round" stroke-linejoin="round" />
                  <circle cx="65" cy="39" r="3" fill="#dfe7f2" /><circle cx="124" cy="43" r="3" fill="#dfe7f2" /><circle cx="181" cy="24" r="3" fill="#dfe7f2" /><circle cx="240" cy="31" r="3" fill="#dfe7f2" />
                </svg>
                <span>{{ trendRemaining ? `再完成 ${trendRemaining} 场已评分面试，解锁成长曲线` : '继续积累面试评分' }}</span>
              </template>
            </div>
            <div class="unlock-progress">
              <div><span>趋势解锁进度</span><b>{{ Math.min(scoredRecent.length, 3) }} / 3 场</b></div>
              <span class="unlock-progress__track"><i :style="{ width: `${trendProgress}%` }"></i></span>
            </div>
            <small class="sample-note">统计范围：最近 50 场</small>
          </article>

          <article class="insight-card advice-card">
            <h2>下一步建议</h2>
            <p class="insight-sub">基于最近一场已完成面试的报告</p>
            <div v-if="latestReportLoading" class="advice-empty">正在读取本场评估…</div>
            <template v-else-if="latestCompleted && latestReport?.reportStatus === 2">
              <div v-if="insightWeakPoints.length" class="advice-list">
                <div v-for="(weakPoint, index) in insightWeakPoints" :key="`${weakPoint.category}-${index}`" class="advice-item">
                  <i aria-hidden="true"></i>
                  <div>
                    <strong>加练 · {{ weakPoint.category }}</strong>
                    <p>{{ weakPoint.reason }}</p>
                    <button class="advice-action" type="button" @click="router.push('/review')">查看今日复习 <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg></button>
                  </div>
                </div>
              </div>
              <div v-else class="advice-item advice-item--summary">
                <i aria-hidden="true"></i>
                <div>
                  <strong>保持当前练习节奏</strong>
                  <p>{{ latestReport.summary || '本场报告没有提供额外的薄弱项。' }}</p>
                  <button class="advice-action" type="button" @click="openReport(latestCompleted)">查看完整报告 <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg></button>
                </div>
              </div>
            </template>
            <div v-else class="advice-empty">
              {{ latestCompleted ? '最近一场报告尚未就绪，生成后会展示针对性建议。' : '完成并生成一场面试报告后，这里会展示下一步建议。' }}
              <button v-if="!latestCompleted" type="button" @click="router.push('/interviews/new')">开始新面试</button>
            </div>
          </article>
        </section>
      </div>
    </main>
  </section>
</template>

<style scoped>
.records-workspace {
  min-height: 100vh;
  padding-bottom: 48px;
  color: #0f172a;
  font-family: var(--ai-font-sans);
  background:
    linear-gradient(135deg, rgba(59, 130, 246, 0.055) 0%, rgba(59, 130, 246, 0) 46%),
    radial-gradient(56% 72% at 6% 4%, rgba(59, 130, 246, 0.055) 0%, rgba(59, 130, 246, 0) 70%),
    #f8fafc;
  background-attachment: fixed;
}

.records-topbar {
  border-bottom: 1px solid #e2e8f0;
  background: rgba(255, 255, 255, 0.94);
}

.records-topbar__inner,
.records-content__inner {
  width: 100%;
  max-width: 1200px;
  margin: 0 auto;
  padding-right: 32px;
  padding-left: 32px;
}

.records-topbar__inner {
  display: flex;
  min-height: 90px;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}

.records-topbar__copy h1 { margin: 0; font-size: 24px; font-weight: 700; line-height: 1.25; }
.records-topbar__copy p { margin: 5px 0 0; color: #64748b; font-size: 12.5px; line-height: 1.5; }

.primary-button,
.solid-button,
.outline-button,
.text-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  border: 0;
  font: inherit;
  cursor: pointer;
  transition: background-color 150ms ease, border-color 150ms ease, box-shadow 150ms ease, color 150ms ease, transform 150ms ease;
}

.primary-button {
  min-height: 40px;
  padding: 0 16px;
  border-radius: 9px;
  background: #2563eb;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.1);
  color: #fff;
  font-size: 12px;
  font-weight: 650;
  white-space: nowrap;
}

.primary-button:hover { background: #1d4ed8; box-shadow: 0 4px 12px rgba(15, 23, 42, 0.14); }
.primary-button:active, .solid-button:active { transform: translateY(1px); }
.primary-button svg { width: 15px; height: 15px; }

.records-content__inner { padding-top: 30px; padding-bottom: 46px; }

.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  background: #fff;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.045);
}

.stat { display: grid; min-height: 86px; align-content: center; gap: 7px; padding: 14px 21px; }
.stat + .stat { border-left: 1px solid #e2e8f0; }
.stat__label { color: #718096; font-size: 11.5px; }
.stat__value { color: #0f172a; font-size: 26px; font-weight: 700; line-height: 1; }
.stat__value--accent { color: #2563eb; }
.stat__value small { margin-left: 3px; color: #94a3b8; font-size: 11px; font-weight: 500; }
.stats-note { margin: 7px 2px 0; color: #a0aec0; font-size: 10px; }

.toolbar { display: flex; align-items: center; gap: 9px; margin: 24px 0 13px; flex-wrap: wrap; }
.filters { display: flex; gap: 7px; }

.filter-button {
  min-height: 32px;
  padding: 0 14px;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  background: #fff;
  color: #64748b;
  font: inherit;
  font-size: 11px;
  cursor: pointer;
  transition: all 150ms ease;
}

.filter-button:hover { border-color: #93c5fd; color: #1d4ed8; }
.filter-button--active { border-color: #2563eb; background: #2563eb; color: #fff; font-weight: 600; }
.toolbar__spacer { flex: 1 1 auto; }

.search-box {
  display: flex;
  width: 220px;
  height: 36px;
  align-items: center;
  gap: 8px;
  padding: 0 11px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #fff;
  color: #94a3b8;
  transition: border-color 150ms ease, box-shadow 150ms ease;
}

.search-box:focus-within { border-color: #2563eb; box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.1); }
.search-box svg { width: 15px; height: 15px; flex: 0 0 auto; }
.search-box input { width: 100%; min-width: 0; border: 0; outline: 0; background: transparent; color: #0f172a; font: inherit; font-size: 11px; }
.search-box input::placeholder { color: #a0aec0; }

.sort-select {
  height: 36px;
  padding: 0 10px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #fff;
  color: #64748b;
  font: inherit;
  font-size: 11px;
  outline: 0;
}

.sort-select:focus { border-color: #2563eb; }

.record-list {
  overflow: hidden;
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  background: #fff;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.045);
}

.record-item + .record-item { border-top: 1px solid #e8edf4; }
.record-row { display: flex; min-height: 78px; align-items: center; gap: 14px; padding: 11px 18px; transition: background-color 150ms ease; }
.record-item:hover .record-row { background: #fbfdff; }

.record-main {
  display: flex;
  min-width: 0;
  flex: 1 1 auto;
  align-items: center;
  gap: 13px;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  text-align: left;
  cursor: pointer;
}

.record-icon {
  display: grid;
  width: 42px;
  height: 42px;
  flex: 0 0 auto;
  place-items: center;
  border-radius: 11px;
  background: #e8efff;
  color: #2563eb;
}

.record-icon svg { width: 20px; height: 20px; }
.record-copy { display: grid; min-width: 0; gap: 5px; }
.record-title { overflow: hidden; color: #0f172a; font-size: 13px; font-weight: 650; text-overflow: ellipsis; white-space: nowrap; }
.record-meta { display: flex; min-width: 0; align-items: center; gap: 8px; overflow: hidden; color: #64748b; font-size: 11px; text-overflow: ellipsis; white-space: nowrap; }
.record-meta i { color: #cbd5e1; font-style: normal; }

.record-score { flex: 0 0 55px; text-align: right; }
.record-score strong { display: block; color: #2563eb; font-size: 21px; font-weight: 700; line-height: 1; }
.record-score strong.record-score__num--empty { color: #94a3b8; font-size: 17px; }
.record-score small { display: block; margin-top: 4px; color: #94a3b8; font-size: 9px; }

.status-pill {
  display: inline-flex;
  min-height: 25px;
  flex: 0 0 auto;
  align-items: center;
  gap: 6px;
  padding: 0 9px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 600;
  white-space: nowrap;
}

.status-pill i { width: 5px; height: 5px; border-radius: 50%; background: currentColor; }
.is-complete { background: #ecfdf5; color: #059669; }
.is-active { background: #eff6ff; color: #2563eb; }
.is-waiting { background: #f1f5f9; color: #64748b; }
.is-failed { background: #fff7ed; color: #c2410c; }
.is-cancelled { background: #f1f5f9; color: #94a3b8; }

.expand-button {
  display: grid;
  width: 30px;
  height: 30px;
  flex: 0 0 auto;
  place-items: center;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: #94a3b8;
  cursor: pointer;
  transition: color 150ms ease, background-color 150ms ease, transform 180ms ease;
}

.expand-button:hover { background: #eff6ff; color: #2563eb; }
.expand-button[aria-expanded='true'] { transform: rotate(90deg); color: #2563eb; }
.expand-button svg { width: 16px; height: 16px; }
.record-main:focus-visible, .expand-button:focus-visible, .filter-button:focus-visible, .primary-button:focus-visible, .text-action:focus-visible, .solid-button:focus-visible, .outline-button:focus-visible, .pager-controls button:focus-visible { outline: 3px solid rgba(37, 99, 235, 0.28); outline-offset: 2px; }

.record-details { padding: 19px 20px 21px 76px; border-top: 1px solid #e2e8f0; background: #fbfdff; animation: detail-in 220ms ease both; }
.detail-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 22px 30px; }
.detail-column h2 { margin: 0 0 14px; color: #334155; font-size: 12px; font-weight: 650; }
.dimensions { display: grid; gap: 13px; }
.dimension { display: grid; grid-template-columns: 42px minmax(60px, 1fr) 55px; align-items: center; gap: 9px; }
.dimension__name { color: #64748b; font-size: 10.5px; }
.dimension__track, .unlock-progress__track { display: block; height: 6px; overflow: hidden; border-radius: 99px; background: #e8edf5; }
.dimension__track i, .unlock-progress__track i { display: block; height: 100%; border-radius: inherit; background: #2563eb; transition: width 450ms cubic-bezier(0.2, 0.7, 0.3, 1); }
.dimension strong { color: #2563eb; font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace; font-size: 10px; font-weight: 650; text-align: right; white-space: nowrap; }
.dimension.is-low .dimension__track i { background: #ea580c; }
.dimension.is-low strong { color: #c2410c; }
.dimension.is-high .dimension__track i { background: #059669; }
.dimension.is-high strong { color: #047857; }
.report-summary { margin: 0; color: #64748b; font-size: 11.5px; line-height: 1.8; }
.weak-tags { display: grid; gap: 8px; margin-top: 12px; }
.weak-tags span { position: relative; padding-left: 11px; color: #a64a33; font-size: 10.5px; line-height: 1.55; }
.weak-tags span::before { position: absolute; top: 6px; left: 0; width: 4px; height: 4px; border-radius: 50%; background: #ea580c; content: ''; }
.detail-actions { grid-column: 1 / -1; display: flex; flex-wrap: wrap; gap: 9px; padding-top: 2px; }

.solid-button, .outline-button { min-height: 34px; padding: 0 13px; border-radius: 8px; font-size: 10.5px; font-weight: 600; }
.solid-button { background: #2563eb; box-shadow: 0 2px 7px rgba(15, 23, 42, 0.1); color: #fff; }
.solid-button:hover { background: #1d4ed8; }
.outline-button { border: 1px solid #dbe2ea; background: #fff; color: #475569; }
.outline-button:hover { border-color: #93c5fd; color: #1d4ed8; }
.detail-loading, .detail-message { color: #64748b; font-size: 11.5px; line-height: 1.8; }
.detail-message { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.text-action { padding: 0; background: transparent; color: #2563eb; font-size: 10.5px; font-weight: 600; }
.text-action:hover { color: #1d4ed8; }

.loading-list { padding: 5px 18px; }
.record-skeleton { display: flex; min-height: 76px; align-items: center; gap: 13px; }
.record-skeleton + .record-skeleton { border-top: 1px solid #edf1f6; }
.record-skeleton i { width: 42px; height: 42px; flex: 0 0 auto; border-radius: 10px; background: linear-gradient(90deg, #edf2f8 25%, #f7f9fc 50%, #edf2f8 75%); background-size: 200% 100%; animation: shimmer 1.35s ease infinite; }
.record-skeleton span { display: grid; flex: 1; gap: 8px; }
.record-skeleton b, .record-skeleton em, .record-skeleton small { display: block; height: 10px; border-radius: 99px; background: #edf2f8; }
.record-skeleton b { width: min(240px, 48%); }
.record-skeleton em { width: min(310px, 65%); height: 8px; }
.record-skeleton small { width: 36px; }

.list-message { display: grid; min-height: 190px; justify-items: center; align-content: center; gap: 8px; padding: 24px; text-align: center; }
.list-message strong { color: #334155; font-size: 13px; }
.list-message p { margin: 0; color: #94a3b8; font-size: 11.5px; line-height: 1.6; }
.list-message > button:not(.primary-button) { margin-top: 4px; border: 0; background: transparent; color: #2563eb; font: inherit; font-size: 11px; cursor: pointer; }

.list-footer { display: flex; align-items: center; justify-content: space-between; gap: 14px; margin-top: 12px; color: #94a3b8; font-size: 10.5px; }
.pager-controls { display: flex; gap: 6px; }
.pager-controls button { min-height: 30px; padding: 0 11px; border: 1px solid #e2e8f0; border-radius: 7px; background: #fff; color: #475569; font: inherit; font-size: 10.5px; cursor: pointer; }
.pager-controls button:hover:not(:disabled) { border-color: #93c5fd; color: #1d4ed8; }
.pager-controls button:disabled { color: #cbd5e1; cursor: not-allowed; }

.insights { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; margin-top: 27px; }
.insight-card { min-width: 0; min-height: 250px; padding: 21px 23px; border: 1px solid #e2e8f0; border-radius: 14px; background: #fff; box-shadow: 0 8px 24px rgba(15, 23, 42, 0.045); }
.insight-card h2 { margin: 0; color: #1e293b; font-size: 13px; font-weight: 650; }
.insight-sub { margin: 5px 0 0; color: #94a3b8; font-size: 10.5px; }
.trend-chart { display: flex; min-height: 112px; flex-direction: column; align-items: center; justify-content: center; gap: 7px; margin-top: 11px; padding: 0 5px 9px; border-bottom: 1px solid #e2e8f0; }
.trend-chart svg { display: block; width: 100%; height: 102px; }
.trend-chart--locked svg { height: 60px; }
.trend-chart--locked span { color: #718096; font-size: 10.5px; text-align: center; }
.unlock-progress { margin-top: 12px; }
.unlock-progress > div { display: flex; justify-content: space-between; margin-bottom: 6px; color: #718096; font-size: 10px; }
.unlock-progress b { color: #64748b; font-weight: 500; }
.unlock-progress__track { height: 5px; }
.unlock-progress__track i { background: #2563eb; }
.sample-note { display: block; margin-top: 8px; color: #a0aec0; font-size: 9px; }

.advice-list { display: grid; gap: 14px; margin-top: 17px; }
.advice-item { display: flex; gap: 10px; color: #64748b; font-size: 11px; line-height: 1.65; }
.advice-item > i { width: 6px; height: 6px; flex: 0 0 auto; margin-top: 7px; border-radius: 50%; background: #2563eb; }
.advice-item > div { min-width: 0; }
.advice-item strong { display: block; margin-bottom: 3px; color: #1e293b; font-size: 11px; font-weight: 650; }
.advice-item p { margin: 0; }
.advice-action { display: inline-flex; align-items: center; gap: 3px; margin-top: 5px; padding: 0; border: 0; background: transparent; color: #2563eb; font: inherit; font-size: 10.5px; font-weight: 600; cursor: pointer; }
.advice-action:hover { color: #1d4ed8; }
.advice-action svg { width: 13px; height: 13px; }
.advice-empty { display: grid; min-height: 142px; align-content: center; justify-items: start; gap: 8px; color: #94a3b8; font-size: 11px; line-height: 1.7; }
.advice-empty button { padding: 0; border: 0; background: transparent; color: #2563eb; font: inherit; font-weight: 600; cursor: pointer; }

.records-workspace :focus-visible { outline-color: rgba(37, 99, 235, 0.38); }

@keyframes detail-in { from { opacity: 0; transform: translateY(-4px); } to { opacity: 1; transform: none; } }
@keyframes shimmer { to { background-position: -200% 0; } }

@media (max-width: 980px) {
  .stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .stat:nth-child(3) { border-top: 1px solid #e2e8f0; border-left: 0; }
  .stat:nth-child(4) { border-top: 1px solid #e2e8f0; }
  .insights, .detail-grid { grid-template-columns: 1fr; }
  .detail-actions { grid-column: auto; }
}

@media (max-width: 700px) {
  .records-topbar__inner, .records-content__inner { padding-right: 20px; padding-left: 20px; }
  .records-topbar__inner { min-height: 80px; gap: 12px; }
  .records-topbar__copy p { max-width: 280px; font-size: 11px; }
  .primary-button { min-height: 36px; padding: 0 11px; font-size: 10.5px; }
  .primary-button svg { width: 13px; height: 13px; }
  .records-content__inner { padding-top: 22px; }
  .stat { min-height: 72px; padding: 11px 13px; }
  .stat__label { font-size: 10px; }
  .stat__value { font-size: 23px; }
  .toolbar { gap: 8px; margin-top: 20px; }
  .toolbar__spacer { display: none; }
  .search-box { order: 3; width: 100%; }
  .sort-select { margin-left: auto; }
  .record-row { flex-wrap: wrap; gap: 9px; padding: 13px; }
  .record-main { flex-basis: calc(100% - 46px); gap: 10px; }
  .record-title { font-size: 12px; }
  .record-meta { gap: 6px; font-size: 10px; }
  .record-score { margin-left: 52px; text-align: left; }
  .record-score strong { font-size: 18px; }
  .status-pill { margin-right: auto; }
  .expand-button { margin-left: auto; }
  .record-details { padding: 16px; }
  .detail-grid { gap: 20px; }
  .list-footer { align-items: flex-start; flex-direction: column; }
  .insight-card { min-height: 230px; padding: 18px; }
}

@media (prefers-reduced-motion: reduce) {
  .record-item, .dimension__track i, .unlock-progress__track i, .record-skeleton i { animation: none; transition-duration: 0.01ms; }
}
</style>
