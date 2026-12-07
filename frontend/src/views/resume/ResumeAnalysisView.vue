<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getResume } from '@/api/resume'
import type { ResumeDetailVO } from '@/types/api'

type Priority = 'high' | 'medium' | 'low'
type AnalysisDimension = {
  id: string
  name: string
  score: number
  maxScore: number
  note: string
}
type AnalysisIssue = {
  id: string
  priority: Priority
  title: string
  sourceText: string
  reason: string
  suggestion: string
}

const route = useRoute()
const router = useRouter()
const resume = ref<ResumeDetailVO | null>(null)
const resumeLoading = ref(true)
const resumeLoadError = ref(false)

const resumeId = computed(() => Number(route.params.id))
let resumeRequestVersion = 0

// Clearly labelled preview data keeps the report layout reviewable until Contract 12 is implemented.
const sampleReport = {
  score: 76,
  assessment: '总体表现良好',
  headline: '候选人具备扎实的 Java 后端开发能力',
  summary: '项目经历覆盖高并发与性能优化场景，技术栈与目标岗位匹配度较高，表达结构清晰。主要短板集中在项目结果的量化证据不足，以及关键决策中个人贡献的边界偏模糊，这会影响面试官对成果可信度的判断。',
  highlights: ['多项目经验', '熟悉主流技术栈', '性能优化实践', '工程化意识', '表达结构清晰'],
  dimensions: [
    { id: 'projectExperience', name: '项目经验', score: 32, maxScore: 40, note: '项目数量充足，量化结果仍可补强。' },
    { id: 'technicalDepth', name: '技术深度', score: 18, maxScore: 20, note: '主流技术掌握扎实，关键决策可以讲得更细。' },
    { id: 'communication', name: '沟通表达', score: 13, maxScore: 15, note: '表达结构清晰，结论可以更早出现。' },
    { id: 'industryKnowledge', name: '行业知识', score: 7, maxScore: 10, note: '业务理解与场景关联还有提升空间。' },
  ] satisfies AnalysisDimension[],
  issues: [
    {
      id: 'star-evidence', priority: 'high', title: '项目描述缺少统一的 STAR 结构，部分成果未明确量化',
      sourceText: '负责订单系统开发，优化后性能提升明显，得到了团队认可。',
      reason: '没有说明具体负责范围、优化动作和验证指标，面试官难以判断成果的个人贡献与可信度。',
      suggestion: '补充任务、动作和结果，例如「负责订单查询接口改造，通过本地缓存与批量查询将 P99 从 800ms 降至 200ms」。',
    },
    {
      id: 'async-context', priority: 'high', title: '异步编程优化有提及，但缺少 QPS 与数据库查询的上下文支撑',
      sourceText: '使用 CompletableFuture 做了异步优化，提升接口响应速度。',
      reason: '当前描述没有给出优化前后的负载、查询耗时或验证条件，优化收益无法复核。',
      suggestion: '补充压测条件和前后指标，例如 QPS、接口 P99、数据库调用耗时，以及具体采用的异步编排方式。',
    },
    {
      id: 'ownership', priority: 'high', title: '模块边界与同步推进段落，未体现你的具体动作',
      sourceText: '项目团队分模块同步推进，使用 CompletableFuture 并行处理。',
      reason: '团队做法和个人职责混在一起，无法看出你负责的模块、决策依据和实际执行内容。',
      suggestion: '明确职责边界，例如「我负责订单查询模块，选择并行调用库存与优惠服务，将串行 3 次 RPC 改为并行调用」。',
    },
    {
      id: 'delivery-risk', priority: 'high', title: '延期表述容易被当成风险信号，缺少收尾结果',
      sourceText: '因工期延期 40%，项目最终上线。',
      reason: '只留下延期信息，没有交代原因、应对动作和最终交付结果。',
      suggestion: '用「风险—措施—结果」补完整，例如说明联调阻塞后如何拆分并行工作，以及最终交付和质量指标。',
    },
    {
      id: 'stack-naming', priority: 'medium', title: '技术栈存在不规范命名',
      sourceText: '熟悉 Spring、Redis、MySQL 等技术，了解外部化配置。',
      reason: '技术名称过于宽泛，能力层级和实际使用场景不够清楚。',
      suggestion: '按语言、框架、数据与中间件、工程化分组，并使用规范名称描述实际掌握的能力。',
    },
    {
      id: 'duplicate-duty', priority: 'medium', title: '模块边界模糊，个人职责信息重复出现',
      sourceText: '负责用户模块与订单模块，后续负责用户中心的迭代。',
      reason: '相近职责重复表达，会稀释每段经历的重点。',
      suggestion: '合并同类经历，按「负责范围—关键动作—结果」组织，突出最能证明目标岗位能力的一段。',
    },
    {
      id: 'third-party-value', priority: 'medium', title: '第三方项目缺少实现约束与复用价值的描述',
      sourceText: '使用第三方框架完成页面开发。',
      reason: '没有说明解决了什么约束、沉淀了什么组件或节省了多少重复工作。',
      suggestion: '补充复用范围和效果，例如沉淀的模板数量、接入时间变化或维护成本变化。',
    },
    {
      id: 'engineering-proof', priority: 'medium', title: '「工程化」表述偏泛，缺少可验证的动作',
      sourceText: '参与 CI/CD 建设，提升团队协作效率。',
      reason: '没有说明具体接入的流程环节，以及改造前后的效率或质量变化。',
      suggestion: '写清你负责的流水线步骤，并用构建耗时、回归时间或缺陷率说明效果。',
    },
    {
      id: 'jwt-keyword', priority: 'low', title: 'JWT 相关关键词需要与实际掌握程度匹配',
      sourceText: '了解 JWT，熟悉认证授权流程。',
      reason: '「了解」和「熟悉」的能力层级不同，放在同一条里容易产生误读。',
      suggestion: '项目实际使用过时说明令牌签发、校验和失效方案；只接触过概念时，保留在「了解」层级。',
    },
  ] satisfies AnalysisIssue[],
}

const priorityGroups = computed(() => ([
  { key: 'high' as const, label: '高优先级', items: sampleReport.issues.filter((issue) => issue.priority === 'high') },
  { key: 'medium' as const, label: '中优先级', items: sampleReport.issues.filter((issue) => issue.priority === 'medium') },
  { key: 'low' as const, label: '低优先级', items: sampleReport.issues.filter((issue) => issue.priority === 'low') },
]))

const overallTone = computed(() => scoreTone(sampleReport.score))
const radar = computed(() => {
  const cx = 300
  const cy = 218
  const radius = 126
  const count = sampleReport.dimensions.length
  const point = (index: number, amount: number) => {
    const angle = -Math.PI / 2 + (index * 2 * Math.PI) / count
    return { x: cx + radius * amount * Math.cos(angle), y: cy + radius * amount * Math.sin(angle) }
  }
  const points = (scale: number) => sampleReport.dimensions.map((_, index) => point(index, scale))
  const polygon = (coordinates: { x: number; y: number }[]) => coordinates.map(({ x, y }) => `${x.toFixed(1)},${y.toFixed(1)}`).join(' ')
  const axes = sampleReport.dimensions.map((_, index) => ({ ...point(index, 1), x1: cx, y1: cy }))
  const values = sampleReport.dimensions.map((dimension, index) => point(index, dimension.score / dimension.maxScore))
  const labels = sampleReport.dimensions.map((dimension, index) => {
    const label = point(index, 1.36)
    return {
      ...dimension,
      x: label.x,
      y: label.y,
      anchor: index === 1 ? 'start' : index === 3 ? 'end' : 'middle',
      labelY: index === 2 ? label.y - 3 : label.y - 6,
      valueY: index === 2 ? label.y + 17 : label.y + 16,
      tone: scoreTone(Math.round((dimension.score / dimension.maxScore) * 100)),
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

function scoreTone(score: number): 'low' | 'mid' | 'high' {
  if (score < 70) return 'low'
  if (score <= 80) return 'mid'
  return 'high'
}

function formatCreatedAt(value: string): string {
  const normalized = value.replace('T', ' ')
  return normalized.length > 16 ? normalized.slice(0, 16) : normalized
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
    if (requestVersion === resumeRequestVersion) resume.value = result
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

watch(resumeId, () => void loadResume(), { immediate: true })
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
            <strong>{{ resume.realName }} · 简历档案</strong>
            <span>{{ resume.targetJob }} <i aria-hidden="true">·</i> 结构化资料</span>
          </div>
          <span class="analysis-resume-bar__date">创建于 {{ formatCreatedAt(resume.createTime) }}</span>
        </section>

        <div class="analysis-sample-notice" role="note">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9" /><path d="M12 11v5M12 8h.01" /></svg>
          <span><strong>界面示例报告</strong> 以下为 Java 后端样例数据，不是对当前简历的真实分析。分析接口接入后会替换为实际报告。</span>
        </div>

        <section class="analysis-verdict" aria-label="核心评价">
          <div class="analysis-verdict__top">
            <div class="analysis-score" role="img" :aria-label="`示例综合评分 ${sampleReport.score} 分，满分 100 分`">
              <div class="analysis-score__row">
                <span class="analysis-score__label">综合评分</span>
                <strong class="analysis-score__number" :class="`tone-${overallTone}`">{{ sampleReport.score }}</strong>
                <span class="analysis-score__denominator">/ 100</span>
              </div>
              <span class="analysis-score__track"><i :style="{ '--score-fill': `${sampleReport.score}%` }"></i></span>
            </div>
            <span class="analysis-assessment">{{ sampleReport.assessment }}</span>
          </div>

          <h2>{{ sampleReport.headline }}</h2>
          <p class="analysis-verdict__summary">{{ sampleReport.summary }}</p>
          <p class="analysis-verdict__meta">示例报告 · 不含当前简历的分析时间</p>

          <div class="analysis-highlights">
            <h3>优势亮点</h3>
            <div class="analysis-highlight-list">
              <span v-for="highlight in sampleReport.highlights" :key="highlight">{{ highlight }}</span>
            </div>
          </div>
        </section>

        <section class="analysis-dimensions" aria-labelledby="dimensions-title">
          <header class="analysis-section-head">
            <h2 id="dimensions-title">多维度评分</h2>
            <span>示例评分 · 各维度按对应满分计算</span>
          </header>

          <div class="analysis-radar-wrap">
            <svg class="analysis-radar" viewBox="0 0 600 440" role="img" aria-label="示例四维度评分雷达图">
              <polygon v-for="(ring, index) in radarView.rings" :key="`ring-${index}`" class="analysis-radar__grid" :points="ring" />
              <line v-for="(axis, index) in radarView.axes" :key="`axis-${index}`" class="analysis-radar__axis" :x1="axis.x1" :y1="axis.y1" :x2="axis.x" :y2="axis.y" />
              <polygon class="analysis-radar__area" :points="radarView.area" />
              <circle v-for="(point, index) in radarView.values" :key="`point-${index}`" class="analysis-radar__point" :cx="point.x" :cy="point.y" r="6">
                <title>{{ sampleReport.dimensions[index]?.name }} {{ sampleReport.dimensions[index]?.score }} / {{ sampleReport.dimensions[index]?.maxScore }}</title>
              </circle>
              <g v-for="label in radarView.labels" :key="label.id" class="analysis-radar__label" :class="`tone-${label.tone}`">
                <text class="analysis-radar__name" :x="label.x" :y="label.labelY" :text-anchor="label.anchor">{{ label.name }}</text>
                <text class="analysis-radar__value" :x="label.x" :y="label.valueY" :text-anchor="label.anchor">{{ label.score }}/{{ label.maxScore }}</text>
              </g>
            </svg>
          </div>

          <div class="analysis-dimension-grid">
            <article v-for="dimension in sampleReport.dimensions" :key="dimension.id" class="analysis-dimension" :class="`tone-${scoreTone(Math.round((dimension.score / dimension.maxScore) * 100))}`">
              <div class="analysis-dimension__top">
                <strong>{{ dimension.name }}</strong>
                <span>{{ dimension.score }} <small>/ {{ dimension.maxScore }}</small></span>
              </div>
              <p>{{ dimension.note }}</p>
              <span class="analysis-dimension__track"><i :style="{ '--score-fill': `${(dimension.score / dimension.maxScore) * 100}%` }"></i></span>
            </article>
          </div>
        </section>

        <section class="analysis-improvements" aria-labelledby="improvements-title">
          <header class="analysis-section-head">
            <h2 id="improvements-title">改进建议</h2>
            <span>按影响程度排列 · {{ sampleReport.issues.length }} 条示例建议</span>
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
                    <p><strong>示例原描述</strong>{{ issue.sourceText }}</p>
                    <p><strong>问题说明</strong>{{ issue.reason }}</p>
                    <p><strong>修改建议</strong>{{ issue.suggestion }}</p>
                  </div>
                  <button class="analysis-issue__action" type="button" @click="startInterview">
                    用此简历开始模拟面试
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6" /></svg>
                  </button>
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
