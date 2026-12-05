<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getResume, pageResumes } from '@/api/resume'
import { createInterview, retryInterview } from '@/api/interview'
import { usePolling } from '@/composables/usePolling'
import type { InterviewDetailVO, ResumeListItemVO } from '@/types/api'

// —— 页面卡 D3-1：面试创建页（06 合同 §1/§2/H5/T1/T6；拍板五等待态无返回、拍板六 count 1-10）——
type Category = 'tech' | 'business' | 'creative' | 'custom'
type Difficulty = '入门' | '标准' | '进阶'
type Preset = 'quick' | 'deep' | 'full' | 'custom'
type Round = { focus: string; difficulty: Difficulty }

const router = useRouter()
const route = useRoute()

const resumes = ref<ResumeListItemVO[]>([])
const form = ref<{ resumeId: number | null; count: number }>({ resumeId: null, count: 1 })
const selectedInputAid = ref<'text' | 'speech-to-text'>('text')
const selectedCategory = ref<Category>('tech')
const selectedRoleId = ref('agent')
const customRole = ref('')
const selectedPreset = ref<Preset>('quick')
const rounds = ref<Round[]>([{ focus: '无简历开场', difficulty: '入门' }])
const submitting = ref(false)
const canSubmit = computed(() => !submitting.value)

const categories: { id: Category; label: string }[] = [
  { id: 'tech', label: '计算机与软件' },
  { id: 'business', label: '经营与商业' },
  { id: 'creative', label: '传媒与设计' },
  { id: 'custom', label: '自定义岗位' },
]

const roleCatalog: { id: string; name: string; category: Exclude<Category, 'custom'>; tags: string[]; icon: string }[] = [
  { id: 'agent', name: 'Agent 开发工程师', category: 'tech', tags: ['工具调用', 'RAG', 'Agent 评估'], icon: 'agent' },
  { id: 'java', name: 'Java 后端开发', category: 'tech', tags: ['Spring Boot', '事务', 'Redis'], icon: 'code' },
  { id: 'python', name: 'Python 后端开发', category: 'tech', tags: ['FastAPI', '异步 IO', 'API 设计'], icon: 'code' },
  { id: 'frontend', name: '前端开发工程师', category: 'tech', tags: ['浏览器', '组件设计', '性能优化'], icon: 'frontend' },
  { id: 'test', name: '软件测试工程师', category: 'tech', tags: ['测试用例', '接口测试', '缺陷定位'], icon: 'test' },
  { id: 'data', name: '数据开发工程师', category: 'tech', tags: ['SQL', '数据管道', '数据质量'], icon: 'data' },
  { id: 'ml', name: '机器学习工程师', category: 'tech', tags: ['特征工程', '模型训练', '模型部署'], icon: 'ml' },
  { id: 'mobile', name: '移动端开发', category: 'tech', tags: ['跨平台', '网络请求', '性能'], icon: 'mobile' },
  { id: 'devops', name: '云平台与 DevOps', category: 'tech', tags: ['容器', 'CI/CD', '可观测性'], icon: 'cloud' },
  { id: 'product', name: '产品经理', category: 'business', tags: ['需求分析', '产品策略', '数据决策'], icon: 'product' },
  { id: 'analyst', name: '商业分析', category: 'business', tags: ['业务建模', '指标体系', '洞察表达'], icon: 'data' },
  { id: 'operation', name: '用户运营', category: 'business', tags: ['用户增长', '活动策略', '留存分析'], icon: 'product' },
  { id: 'consultant', name: '咨询顾问', category: 'business', tags: ['结构化分析', '商业判断', '沟通表达'], icon: 'product' },
  { id: 'ux', name: 'UI / UX 设计师', category: 'creative', tags: ['用户研究', '交互设计', '设计系统'], icon: 'frontend' },
  { id: 'visual', name: '视觉设计师', category: 'creative', tags: ['品牌视觉', '版式设计', '创意表达'], icon: 'creative' },
  { id: 'content', name: '内容策划', category: 'creative', tags: ['内容策略', '选题策划', '传播效果'], icon: 'creative' },
]

const visibleRoles = computed(() => roleCatalog.filter((role) => role.category === selectedCategory.value))
const selectedRoleName = computed(() => {
  if (selectedCategory.value === 'custom') return customRole.value.trim() || '自定义岗位'
  return roleCatalog.find((role) => role.id === selectedRoleId.value)?.name ?? 'Agent 开发工程师'
})
const selectedResume = computed(() => resumes.value.find((resume) => resume.id === form.value.resumeId))
const resumeLabel = computed(() => selectedResume.value?.realName ?? '尚未选择简历')

const focusOptions = ['无简历开场', 'HR/行为开场', '岗位基础能力', '岗位场景分析', '项目经历深挖', '综合场景解决', '岗位能力', '项目陈述', '背景动机', '项目深挖', '技术基础', '场景分析', 'HR 面', '行为面试']
const difficultyOptions: Difficulty[] = ['入门', '标准', '进阶']
const presetRounds: Record<Exclude<Preset, 'custom'>, Round[]> = {
  quick: [{ focus: '岗位能力', difficulty: '标准' }],
  deep: [
    { focus: '项目陈述', difficulty: '标准' },
    { focus: '项目深挖', difficulty: '进阶' },
  ],
  full: [
    { focus: 'HR/行为开场', difficulty: '入门' },
    { focus: '岗位基础能力', difficulty: '标准' },
    { focus: '岗位场景分析', difficulty: '标准' },
    { focus: '项目经历深挖', difficulty: '进阶' },
    { focus: '综合场景解决', difficulty: '标准' },
  ],
}

const interviewId = ref<number | null>(null)
const phase = ref<'form' | 'waiting' | 'failed'>('form')
const poller = usePolling<InterviewDetailVO>({
  url: () => `/interview/${interviewId.value}`,
  onData: (result) => {
    const detail = result.data
    if (detail.status === 1) {
      poller.stop()
      phase.value = 'form'
      openLiveSession(detail.id)
      return
    }
    if (detail.status === 3) {
      poller.stop()
      phase.value = 'failed'
    }
  },
  onGiveUp: () => {
    // Keep the waiting state visible and offer the polling hook's retry action.
  },
})
const { isFailed: pollFailed, retry: pollRetry } = poller

function openLiveSession(id: number): void {
  const roundPlan = rounds.value.map((round) => ({ ...round }))
  const context = {
    resumeId: form.value.resumeId,
    resumeName: selectedResume.value?.realName ?? '',
    targetRole: selectedRoleName.value,
    inputAid: selectedInputAid.value,
    roundPlan,
  }
  sessionStorage.setItem(`ai-interview:live:${id}`, JSON.stringify(context))
  void router.push({
    path: `/interviews/${id}/answer`,
    query: {
      resumeId: String(form.value.resumeId),
      resumeName: context.resumeName,
      targetRole: context.targetRole,
      inputAid: context.inputAid,
      roundPlan: JSON.stringify(roundPlan),
      questionCount: String(form.value.count),
    },
  })
}

onMounted(async () => {
  const pageVO = await pageResumes(1, 50).catch(() => null)
  if (pageVO) resumes.value = pageVO.list

  const requestedId = typeof route.query.resumeId === 'string' ? Number(route.query.resumeId) : NaN
  if (!Number.isSafeInteger(requestedId) || requestedId <= 0) return

  let selected = resumes.value.find((resume) => resume.id === requestedId)
  if (!selected) {
    selected = (await getResume(requestedId).catch(() => null)) ?? undefined
    if (selected) resumes.value = [selected, ...resumes.value]
  }
  if (selected) form.value.resumeId = selected.id
})

function chooseCategory(category: Category): void {
  selectedCategory.value = category
  if (category !== 'custom') {
    selectedRoleId.value = roleCatalog.find((role) => role.category === category)?.id ?? selectedRoleId.value
  }
}

function choosePreset(preset: Exclude<Preset, 'custom'>): void {
  selectedPreset.value = preset
  rounds.value = presetRounds[preset].map((round) => ({ ...round }))
  form.value.count = rounds.value.length
  normalizeNoResumePlan()
}

function normalizeNoResumePlan(): void {
  if (form.value.resumeId !== null || rounds.value.length === 0) return
  rounds.value[0] = { focus: '无简历开场', difficulty: '入门' }
}

function changeCount(delta: number): void {
  const next = Math.max(1, Math.min(10, form.value.count + delta))
  if (next === form.value.count) return
  form.value.count = next
  selectedPreset.value = 'custom'
  if (rounds.value.length > next) rounds.value.splice(next)
  while (rounds.value.length < next) rounds.value.push({ focus: '岗位能力', difficulty: '标准' })
  normalizeNoResumePlan()
}

watch(() => form.value.resumeId, (resumeId) => {
  if (resumeId === null) normalizeNoResumePlan()
  else if (rounds.value[0]?.focus === '无简历开场') {
    const preset = selectedPreset.value === 'custom' ? null : presetRounds[selectedPreset.value][0]
    rounds.value[0] = preset ? { ...preset } : { focus: '岗位能力', difficulty: '标准' }
  }
})

function addRound(): void {
  if (rounds.value.length >= 10) return
  rounds.value.push({ focus: '岗位能力', difficulty: '标准' })
  form.value.count = rounds.value.length
  selectedPreset.value = 'custom'
}

function removeRound(index: number): void {
  if (rounds.value.length <= 1 || (form.value.resumeId === null && index === 0)) return
  rounds.value.splice(index, 1)
  form.value.count = rounds.value.length
  selectedPreset.value = 'custom'
  normalizeNoResumePlan()
}

function updateDifficulty(index: number, difficulty: Difficulty): void {
  const round = rounds.value[index]
  if (round) round.difficulty = difficulty
  selectedPreset.value = 'custom'
}

async function onSubmit(): Promise<void> {
  if (!canSubmit.value) return
  normalizeNoResumePlan()
  if (rounds.value.length !== form.value.count) return
  submitting.value = true
  try {
    const roundPlan = rounds.value.map(r => ({ focus: r.focus, difficulty: r.difficulty }))
    interviewId.value = await createInterview({
      resumeId: form.value.resumeId,
      count: form.value.count,
      targetRole: selectedRoleName.value,
      roundPlan
    })
    phase.value = 'waiting'
    poller.start()
  } catch {
    // Errors are reported by the shared HTTP interceptor.
  } finally {
    submitting.value = false
  }
}

async function onRetryGeneration(): Promise<void> {
  try {
    await retryInterview(interviewId.value!)
    phase.value = 'waiting'
    poller.start()
  } catch {
    // The shared interceptor reports the failure.
  }
}
</script>

<template>
  <section class="interview-workspace" aria-labelledby="interview-title">
    <header class="interview-topbar">
      <div class="interview-topbar__inner">
        <div>
          <h1 id="interview-title">模拟面试</h1>
          <p>设定岗位与面试节奏，开始一场针对性的练习。</p>
        </div>
        <span class="step-chip"><i aria-hidden="true"></i>配置面试 <b>01 / 01</b></span>
      </div>
    </header>

    <main class="interview-content">
      <div class="interview-content__inner">
        <form v-if="phase === 'form'" class="setup-form" @submit.prevent="onSubmit">
          <section class="setup-section rise-in d1" aria-labelledby="input-title">
            <header class="section-head">
              <div>
                <span class="section-kicker">01 / INPUT AID</span>
                <h2 id="input-title">作答输入</h2>
              </div>
              <span class="section-hint">选择是否使用浏览器语音听写</span>
            </header>
            <div class="mode-grid" role="group" aria-labelledby="input-title">
              <button
                class="mode-card"
                :class="{ 'mode-card--selected': selectedInputAid === 'text' }"
                type="button"
                :aria-pressed="selectedInputAid === 'text'"
                @click="selectedInputAid = 'text'"
              >
                <span class="mode-card__icon" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" /></svg>
                </span>
                <span class="mode-card__copy"><strong>文字输入</strong><small>直接输入回答，适合安静环境与反复打磨</small></span>
                <span class="check-mark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="m20 6-11 11-5-5" /></svg></span>
              </button>
              <button
                class="mode-card"
                :class="{ 'mode-card--selected': selectedInputAid === 'speech-to-text' }"
                type="button"
                :aria-pressed="selectedInputAid === 'speech-to-text'"
                @click="selectedInputAid = 'speech-to-text'"
              >
                <span class="mode-card__icon" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="2" width="6" height="12" rx="3" /><path d="M5 10a7 7 0 0 0 14 0M12 17v5M8 22h8" /></svg>
                </span>
                <span class="mode-card__copy"><strong>语音听写辅助</strong><small>浏览器转写文本，确认后仍以文本提交</small></span>
                <span class="check-mark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="m20 6-11 11-5-5" /></svg></span>
              </button>
            </div>
          </section>

          <section class="setup-section rise-in d2" aria-labelledby="role-title">
            <header class="section-head">
              <div>
                <span class="section-kicker">02 / ROLE</span>
                <h2 id="role-title">目标岗位</h2>
              </div>
              <span class="section-hint">选择一个方向，设定面试官角色</span>
            </header>
            <div class="category-tabs" role="group" aria-label="岗位分类">
              <button
                v-for="category in categories"
                :key="category.id"
                type="button"
                class="category-tab"
                :class="{ 'category-tab--active': selectedCategory === category.id }"
                :aria-pressed="selectedCategory === category.id"
                @click="chooseCategory(category.id)"
              >
                {{ category.label }}
              </button>
            </div>
            <div v-if="selectedCategory !== 'custom'" class="role-grid" role="group" aria-label="岗位方向">
              <button
                v-for="role in visibleRoles"
                :key="role.id"
                type="button"
                class="role-card"
                :class="{ 'role-card--selected': selectedRoleId === role.id }"
                :aria-pressed="selectedRoleId === role.id"
                @click="selectedRoleId = role.id"
              >
                <span class="role-card__icon" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                    <template v-if="role.icon === 'agent'">
                      <rect x="4" y="7" width="16" height="13" rx="3" /><path d="M12 3v4M9 12h.01M15 12h.01M9 16h6M2 12h2m16 0h2" />
                    </template>
                    <template v-else-if="role.icon === 'code' || role.icon === 'frontend'">
                      <path v-if="role.icon === 'code'" d="m8 8-4 4 4 4m8-8 4 4-4 4m-2-11-4 14" />
                      <template v-else><rect x="3" y="4" width="18" height="13" rx="2" /><path d="M8 21h8m-4-4v4M8 9l-2 2 2 2m8-4 2 2-2 2" /></template>
                    </template>
                    <template v-else-if="role.icon === 'test'"><path d="M9 3h6m-5 0v6l-5 9a2 2 0 0 0 2 3h10a2 2 0 0 0 2-3l-5-9V3M8 15h8" /></template>
                    <template v-else-if="role.icon === 'data'"><path d="M4 19V5m0 14h16M8 15l3-4 3 2 5-7" /><circle cx="8" cy="15" r="1" /><circle cx="11" cy="11" r="1" /><circle cx="14" cy="13" r="1" /><circle cx="19" cy="6" r="1" /></template>
                    <template v-else-if="role.icon === 'ml'"><circle cx="12" cy="12" r="2.5" /><circle cx="5" cy="5" r="1.5" /><circle cx="19" cy="5" r="1.5" /><circle cx="5" cy="19" r="1.5" /><circle cx="19" cy="19" r="1.5" /><path d="m7 6.5 3.3 4m3.4 0 3.3-4m-10 11 3.3-4m3.4 0 3.3 4" /></template>
                    <template v-else-if="role.icon === 'mobile'"><rect x="7" y="2" width="10" height="20" rx="2" /><path d="M11 18h2" /></template>
                    <template v-else-if="role.icon === 'cloud'"><path d="M7 18a5 5 0 1 1 1-9.9A6 6 0 0 1 19 10a4 4 0 0 1 0 8z" /><path d="M12 12v7m-3-3 3 3 3-3" /></template>
                    <template v-else-if="role.icon === 'creative'"><path d="m12 3 2.2 5.8L20 11l-5.8 2.2L12 19l-2.2-5.8L4 11l5.8-2.2L12 3z" /><path d="m19 15 1.2 2.8L23 19l-2.8 1.2L19 23l-1.2-2.8L15 19l2.8-1.2L19 15z" /></template>
                    <template v-else><rect x="3" y="4" width="18" height="16" rx="2" /><path d="M7 8h10M7 12h6M7 16h8" /></template>
                  </svg>
                </span>
                <span class="role-card__body">
                  <strong>{{ role.name }}</strong>
                  <span class="role-card__tags"><i v-for="tag in role.tags" :key="tag">{{ tag }}</i></span>
                </span>
                <span class="check-mark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="m20 6-11 11-5-5" /></svg></span>
              </button>
            </div>
            <div v-else class="custom-role">
              <span class="role-card__icon" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9M16.5 3.5a2.12 2.12 0 0 1 3 3L8 18l-4 1 1-4Z" /></svg></span>
              <label for="custom-role-name">岗位名称</label>
              <input id="custom-role-name" v-model="customRole" type="text" maxlength="40" placeholder="例如：嵌入式软件工程师" />
            </div>
          </section>

          <section class="setup-section rise-in d2" aria-labelledby="preset-title">
            <header class="section-head">
              <div>
                <span class="section-kicker">03 / PRESET</span>
                <h2 id="preset-title">面试预设</h2>
              </div>
              <span class="section-hint">预设会生成对应的面试轮次</span>
            </header>
            <div class="preset-grid" role="group" aria-labelledby="preset-title">
              <button type="button" class="preset-card" :class="{ 'preset-card--selected': selectedPreset === 'quick' }" :aria-pressed="selectedPreset === 'quick'" @click="choosePreset('quick')">
                <span class="preset-card__top"><strong>快速练习</strong><i>1 轮</i></span>
                <span class="preset-card__description">岗位能力 · 集中练一类问题</span>
                <span class="check-mark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="m20 6-11 11-5-5" /></svg></span>
              </button>
              <button type="button" class="preset-card" :class="{ 'preset-card--selected': selectedPreset === 'deep' }" :aria-pressed="selectedPreset === 'deep'" @click="choosePreset('deep')">
                <span class="preset-card__top"><strong>项目深挖</strong><i>2 轮</i></span>
                <span class="preset-card__description">项目陈述 · 背景动机 · 细节追问</span>
                <span class="check-mark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="m20 6-11 11-5-5" /></svg></span>
              </button>
              <button type="button" class="preset-card" :class="{ 'preset-card--selected': selectedPreset === 'full' }" :aria-pressed="selectedPreset === 'full'" @click="choosePreset('full')">
                <span class="preset-card__top"><strong>完整模拟</strong><i>5 题</i></span>
                <span class="preset-card__description">HR 开场 · 岗位基础 · 场景分析 · 项目深挖 · 综合解决</span>
                <span class="check-mark" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="m20 6-11 11-5-5" /></svg></span>
              </button>
            </div>
          </section>

          <section class="setup-section setup-section--rounds rise-in d3" aria-labelledby="rounds-title">
            <header class="section-head section-head--rounds">
              <div>
                <span class="section-kicker">04 / SESSION</span>
                <h2 id="rounds-title">本场轮次</h2>
              </div>
              <button class="add-round" type="button" :disabled="rounds.length >= 10" @click="addRound">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>
                添加一轮 <span>{{ rounds.length }}/10</span>
              </button>
            </header>

            <div class="session-controls">
              <div class="resume-control">
                <label for="resume-select">本场简历</label>
                <template v-if="resumes.length">
                  <select id="resume-select" v-model="form.resumeId">
                    <option :value="null">不使用简历（需填写目标岗位）</option>
                    <option v-for="resume in resumes" :key="resume.id" :value="resume.id">
                      {{ resume.realName }} · {{ resume.targetJob }}
                    </option>
                  </select>
                </template>
                <div v-else class="resume-empty">
                  <span>还没有可用简历</span>
                  <button type="button" @click="router.push('/resumes/new')">创建简历</button>
                </div>
              </div>
              <div class="question-count">
                <span>题目数量</span>
                <div class="stepper" role="group" aria-label="题目数量">
                  <!-- 拍板六：1-10 镜像合同 count（06 §1.1 场次属性，T9：retry 沿用原值） -->
                  <button type="button" aria-label="减少题目数量" :disabled="form.count <= 1" @click="changeCount(-1)">−</button>
                  <output aria-live="polite">{{ form.count }} <small>题</small></output>
                  <button type="button" aria-label="增加题目数量" :disabled="form.count >= 10" @click="changeCount(1)">+</button>
                </div>
              </div>
            </div>

            <div class="round-list">
              <article v-for="(round, index) in rounds" :key="index" class="round-card">
                <div class="round-card__top">
                  <span class="round-number">{{ String(index + 1).padStart(2, '0') }}</span>
                  <label :for="`round-focus-${index}`">考察方向</label>
                  <select :id="`round-focus-${index}`" v-model="round.focus" class="round-focus" :disabled="form.resumeId === null && index === 0" @change="selectedPreset = 'custom'">
                    <option v-for="focus in focusOptions" :key="focus" :value="focus">{{ focus }}</option>
                  </select>
                  <span class="difficulty-label">难度</span>
                  <div class="difficulty-control" role="group" :aria-label="`第 ${index + 1} 轮难度`">
                    <button v-for="difficulty in difficultyOptions" :key="difficulty" type="button" :disabled="form.resumeId === null && index === 0" :class="{ 'is-active': round.difficulty === difficulty }" :aria-pressed="round.difficulty === difficulty" @click="updateDifficulty(index, difficulty)">{{ difficulty }}</button>
                  </div>
                  <button class="remove-round" type="button" :disabled="rounds.length <= 1 || (form.resumeId === null && index === 0)" :aria-label="`删除第 ${index + 1} 轮`" @click="removeRound(index)">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 6h18M8 6V4h8v2m3 0-1 14H6L5 6m5 5v6m4-6v6" /></svg>
                  </button>
                </div>
              </article>
            </div>
            <p class="setup-note">{{ form.resumeId === null ? '第 1 题为固定开场介绍；其余题目可配置。' : 'AI 面试目前通过文字交流；语音听写只辅助填写文本，不会与 AI 语音对话。' }}</p>
          </section>
        </form>

        <section v-else class="generation-state" :class="{ 'generation-state--failed': phase === 'failed' }" aria-live="polite">
          <div class="generation-state__signal" :class="{ 'generation-state__signal--failed': phase === 'failed' }" aria-hidden="true">
            <svg v-if="phase === 'waiting'" viewBox="0 0 48 48" fill="none"><circle cx="24" cy="24" r="19" stroke="currentColor" stroke-opacity=".16" stroke-width="2" /><path d="M24 5a19 19 0 0 1 19 19" stroke="currentColor" stroke-width="2" stroke-linecap="round" /></svg>
            <svg v-else viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="24" cy="24" r="19" /><path d="M24 14v12m0 7h.01" /></svg>
          </div>
          <span class="section-kicker">{{ phase === 'waiting' ? 'PREPARING SESSION' : 'GENERATION FAILED' }}</span>
          <h2>{{ phase === 'waiting' ? '面试题目正在准备中' : '本次题目生成失败' }}</h2>
          <p v-if="phase === 'waiting'">系统正在依据本场配置生成 {{ form.count }} 道题目，完成后将自动进入面试。</p>
          <p v-else>场次已保留，可以重试生成，不需要重新配置。</p>
          <div v-if="phase === 'waiting'" class="generation-summary">
            <span><small>面试岗位</small><b>{{ selectedRoleName }}</b></span>
            <span><small>输入方式</small><b>{{ selectedInputAid === 'text' ? '文字输入' : '语音听写辅助' }}</b></span>
            <span><small>简历</small><b>{{ resumeLabel }}</b></span>
          </div>
          <div v-if="phase === 'waiting'" class="generation-meter" aria-label="正在生成题目"><i /></div>
          <button v-if="pollFailed" class="state-button state-button--secondary" type="button" @click="pollRetry">连接不稳，重试</button>
          <button v-if="phase === 'failed'" class="state-button" type="button" @click="onRetryGeneration">重试生成</button>
        </section>
      </div>
    </main>

    <footer v-if="phase === 'form'" class="actionbar">
      <div class="actionbar__inner">
        <div class="action-summary">
          <span>{{ selectedInputAid === 'text' ? '文字输入' : '语音听写辅助' }}</span><i aria-hidden="true"></i>
          <span>{{ selectedRoleName }}</span><i aria-hidden="true"></i>
          <span>{{ rounds.length }} 轮 · {{ form.count }} 题</span><i aria-hidden="true"></i>
          <span>{{ resumeLabel }}</span>
        </div>
        <button class="create-button" type="button" :disabled="!canSubmit" @click="onSubmit">
          {{ submitting ? '正在创建…' : '确认并生成题目' }}
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14m-6-6 6 6-6 6" /></svg>
        </button>
      </div>
    </footer>
  </section>
</template>

<style scoped>
.interview-workspace {
  min-height: 100vh;
  padding-bottom: 88px;
  color: #0f172a;
  font-family: var(--ai-font-sans);
  background:
    linear-gradient(135deg, rgba(59, 130, 246, 0.055) 0%, rgba(59, 130, 246, 0) 46%),
    radial-gradient(56% 72% at 6% 4%, rgba(59, 130, 246, 0.055) 0%, rgba(59, 130, 246, 0) 70%),
    #f8fafc;
  background-attachment: fixed;
}

.interview-topbar {
  border-bottom: 1px solid #e2e8f0;
  background: rgba(255, 255, 255, 0.92);
}

.interview-topbar__inner,
.interview-content__inner,
.actionbar__inner {
  width: 100%;
  max-width: 1200px;
  margin: 0 auto;
  padding-right: 32px;
  padding-left: 32px;
}

.interview-topbar__inner {
  display: flex;
  min-height: 90px;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}

.interview-topbar h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 700;
  line-height: 1.25;
}

.interview-topbar p {
  margin: 5px 0 0;
  color: #64748b;
  font-size: 12.5px;
  line-height: 1.5;
}

.step-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 7px 12px;
  border-radius: 999px;
  background: rgba(37, 99, 235, 0.09);
  color: #2563eb;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 11px;
  white-space: nowrap;
}

.step-chip i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #2563eb;
  box-shadow: 0 0 0 4px rgba(37, 99, 235, 0.1);
}

.step-chip b { font-weight: 500; }

.interview-content__inner {
  padding-top: 30px;
  padding-bottom: 36px;
}

.setup-form { display: block; }

.setup-section {
  margin-bottom: 38px;
}

.section-head {
  display: flex;
  align-items: end;
  justify-content: space-between;
  gap: 18px;
  margin-bottom: 15px;
}

.section-kicker {
  display: block;
  margin-bottom: 6px;
  color: #2563eb;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 10px;
  letter-spacing: 0.08em;
  line-height: 1.2;
}

.section-head h2 {
  margin: 0;
  color: #0f172a;
  font-size: 17px;
  font-weight: 650;
  line-height: 1.3;
}

.section-hint {
  color: #94a3b8;
  font-size: 12px;
  line-height: 1.5;
  text-align: right;
}

.mode-grid,
.preset-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.mode-card,
.preset-card,
.role-card {
  position: relative;
  min-width: 0;
  border: 1px solid #e2e8f0;
  background: #fff;
  color: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 160ms ease, background-color 160ms ease, box-shadow 160ms ease, transform 160ms ease;
}

.mode-card,
.preset-card {
  border-radius: 12px;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.045);
}

.mode-card {
  display: flex;
  min-height: 88px;
  align-items: center;
  gap: 14px;
  padding: 16px 18px;
}

.mode-card:hover,
.preset-card:hover { border-color: #93c5fd; }

.mode-card--selected,
.preset-card--selected {
  border-color: #2563eb;
  background: #f8faff;
  box-shadow: 0 6px 18px rgba(37, 99, 235, 0.09);
}

.mode-card:active,
.preset-card:active,
.role-card:active { transform: scale(0.992); }

.mode-card__icon,
.role-card__icon {
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  background: rgba(37, 99, 235, 0.1);
  color: #2563eb;
}

.mode-card__icon {
  width: 42px;
  height: 42px;
  border-radius: 10px;
}

.mode-card__icon svg { width: 20px; height: 20px; }

.mode-card__copy {
  display: grid;
  min-width: 0;
  gap: 5px;
}

.mode-card__copy strong,
.preset-card__top strong { font-size: 14px; font-weight: 650; }

.mode-card__copy small {
  color: #64748b;
  font-size: 12px;
  line-height: 1.5;
}

.check-mark {
  display: grid;
  width: 19px;
  height: 19px;
  flex: 0 0 auto;
  place-items: center;
  margin-left: auto;
  border: 1px solid #cbd5e1;
  border-radius: 50%;
  color: transparent;
  transition: color 160ms ease, background-color 160ms ease, border-color 160ms ease;
}

.check-mark svg { width: 11px; height: 11px; }

.mode-card--selected .check-mark,
.role-card--selected .check-mark,
.preset-card--selected .check-mark {
  border-color: #2563eb;
  background: #2563eb;
  color: #fff;
}

.category-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin: 0 0 14px;
}

.category-tab {
  min-height: 30px;
  padding: 0 13px;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  background: #fff;
  color: #64748b;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  transition: all 150ms ease;
}

.category-tab:hover { border-color: #93c5fd; color: #1d4ed8; }

.category-tab--active {
  border-color: #2563eb;
  background: #2563eb;
  color: #fff;
  font-weight: 600;
}

.role-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 11px;
}

.role-card {
  display: flex;
  min-height: 82px;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 13px;
  border-radius: 10px;
}

.role-card:hover { border-color: #93c5fd; box-shadow: 0 5px 16px rgba(15, 23, 42, 0.045); }

.role-card--selected {
  border-color: #2563eb;
  background: #f8faff;
  box-shadow: inset 0 0 0 1px rgba(37, 99, 235, 0.14), 0 5px 16px rgba(37, 99, 235, 0.07);
}

.role-card__icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
}

.role-card__icon svg { width: 17px; height: 17px; }

.role-card__body {
  display: grid;
  min-width: 0;
  flex: 1 1 auto;
  gap: 7px;
}

.role-card__body strong {
  overflow: hidden;
  color: #0f172a;
  font-size: 13px;
  font-weight: 650;
  line-height: 1.45;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.role-card__tags { display: flex; flex-wrap: wrap; gap: 0; }

.role-card__tags i {
  color: #7589a5;
  font-size: 10.5px;
  font-style: normal;
  line-height: 1.45;
  white-space: nowrap;
}

.role-card__tags i:not(:last-child)::after {
  margin: 0 6px;
  color: #b8c5d7;
  content: '/';
}

.role-card--selected .role-card__tags i { color: #6680a4; }

.role-card > .check-mark { width: 17px; height: 17px; }
.role-card > .check-mark svg { width: 10px; height: 10px; }

.custom-role {
  display: grid;
  grid-template-columns: auto auto minmax(180px, 400px);
  min-height: 76px;
  align-items: center;
  gap: 12px;
  padding: 15px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #fff;
}

.custom-role label,
.resume-control label,
.question-count > span,
.round-card__top > label,
.difficulty-label {
  color: #64748b;
  font-size: 11px;
  white-space: nowrap;
}

.custom-role input,
.resume-control select,
.round-focus {
  min-width: 0;
  height: 36px;
  padding: 0 11px;
  border: 1px solid #dbe2ea;
  border-radius: 8px;
  background: #fff;
  color: #0f172a;
  font: inherit;
  font-size: 11.5px;
  outline: none;
  transition: border-color 150ms ease, box-shadow 150ms ease;
}

.custom-role input:focus,
.resume-control select:focus,
.round-focus:focus { border-color: #60a5fa; box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.1); }

.preset-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }

.preset-card {
  display: grid;
  min-height: 96px;
  align-content: start;
  gap: 11px;
  padding: 16px 17px;
}

.preset-card__top { display: flex; align-items: center; gap: 8px; }

.preset-card__top i {
  padding: 4px 8px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #64748b;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 9px;
  font-style: normal;
}

.preset-card__description {
  padding-right: 22px;
  color: #64748b;
  font-size: 11.5px;
  line-height: 1.55;
}

.preset-card > .check-mark { position: absolute; top: 15px; right: 14px; width: 17px; height: 17px; }
.preset-card > .check-mark svg { width: 10px; height: 10px; }

.setup-section--rounds { margin-bottom: 0; }

.section-head--rounds { align-items: center; }

.add-round {
  display: inline-flex;
  min-height: 34px;
  align-items: center;
  gap: 7px;
  padding: 0 11px;
  border: 1px dashed #93c5fd;
  border-radius: 8px;
  background: #fff;
  color: #2563eb;
  font: inherit;
  font-size: 10.5px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 150ms ease, border-color 150ms ease;
}

.add-round:hover:not(:disabled) { border-color: #2563eb; background: #f8faff; }
.add-round:disabled { opacity: 0.45; cursor: not-allowed; }
.add-round svg { width: 14px; height: 14px; }
.add-round span { color: #94a3b8; font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace; font-size: 9px; }

.session-controls {
  display: flex;
  min-height: 64px;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 11px;
  padding: 10px 14px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.76);
}

.resume-control,
.question-count { display: flex; align-items: center; gap: 12px; }
.resume-control select { width: min(380px, 36vw); }

.resume-empty {
  display: flex;
  align-items: center;
  gap: 10px;
  color: #94a3b8;
  font-size: 11px;
}

.resume-empty button {
  padding: 0;
  border: 0;
  background: transparent;
  color: #2563eb;
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.resume-empty button:hover { text-decoration: underline; }

.stepper {
  display: flex;
  height: 34px;
  align-items: center;
  padding: 3px;
  border: 1px solid #dbe2ea;
  border-radius: 8px;
  background: #fff;
}

.stepper button {
  display: grid;
  width: 27px;
  height: 26px;
  place-items: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: #475569;
  font: inherit;
  font-size: 16px;
  cursor: pointer;
}

.stepper button:hover:not(:disabled) { background: #eff6ff; color: #1d4ed8; }
.stepper button:disabled { color: #cbd5e1; cursor: not-allowed; }

.stepper output {
  min-width: 42px;
  color: #0f172a;
  font-size: 12px;
  font-weight: 650;
  text-align: center;
}

.stepper output small { color: #94a3b8; font-size: 9px; font-weight: 500; }

.round-list { display: grid; gap: 9px; }

.round-card {
  padding: 12px 14px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #fff;
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.025);
  animation: rise-in 240ms ease both;
}

.round-card__top {
  display: flex;
  min-height: 36px;
  align-items: center;
  gap: 11px;
}

.round-number {
  display: grid;
  width: 27px;
  height: 27px;
  flex: 0 0 auto;
  place-items: center;
  border-radius: 7px;
  background: #eff6ff;
  color: #2563eb;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 10px;
  font-weight: 600;
}

.round-focus { width: min(220px, 25vw); }
.difficulty-label { margin-left: auto; }

.difficulty-control {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
}

.difficulty-control button {
  min-height: 27px;
  padding: 0 10px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #64748b;
  font: inherit;
  font-size: 10px;
  cursor: pointer;
  transition: color 140ms ease, background-color 140ms ease;
}

.difficulty-control button:hover { color: #1d4ed8; }
.difficulty-control button.is-active { background: #dbeafe; color: #1d4ed8; font-weight: 650; }

.remove-round {
  display: grid;
  width: 31px;
  height: 31px;
  flex: 0 0 auto;
  place-items: center;
  margin-left: 2px;
  border: 1px solid #e2e8f0;
  border-radius: 7px;
  background: #fff;
  color: #94a3b8;
  cursor: pointer;
}

.remove-round:hover:not(:disabled) { border-color: #fecaca; background: #fff7f7; color: #dc2626; }
.remove-round:disabled { opacity: 0.35; cursor: not-allowed; }
.remove-round svg { width: 14px; height: 14px; }

.setup-note {
  margin: 12px 0 0;
  color: #94a3b8;
  font-size: 10px;
  line-height: 1.5;
}

.actionbar {
  position: fixed;
  right: 0;
  bottom: 0;
  left: 236px;
  z-index: 20;
  border-top: 1px solid rgba(226, 232, 240, 0.92);
  background: rgba(255, 255, 255, 0.94);
  box-shadow: 0 -8px 24px rgba(15, 23, 42, 0.035);
  backdrop-filter: blur(12px);
}

.actionbar__inner {
  display: flex;
  min-height: 72px;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
}

.action-summary {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 10px;
  overflow: hidden;
  color: #64748b;
  font-size: 10.5px;
  white-space: nowrap;
}

.action-summary span { overflow: hidden; text-overflow: ellipsis; }
.action-summary span:nth-of-type(1), .action-summary span:nth-of-type(2) { color: #334155; font-weight: 600; }
.action-summary i { width: 3px; height: 3px; flex: 0 0 auto; border-radius: 50%; background: #cbd5e1; }

.create-button,
.state-button {
  display: inline-flex;
  min-height: 42px;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  gap: 9px;
  padding: 0 19px;
  border: 0;
  border-radius: 9px;
  background: #2563eb;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.1);
  color: #fff;
  font: inherit;
  font-size: 11.5px;
  font-weight: 650;
  cursor: pointer;
  transition: background-color 150ms ease, box-shadow 150ms ease, transform 150ms ease;
}

.create-button:hover:not(:disabled),
.state-button:hover { background: #1d4ed8; box-shadow: 0 5px 14px rgba(37, 99, 235, 0.22); }
.create-button:active:not(:disabled), .state-button:active { transform: translateY(1px); }
.create-button:disabled { background: #94a3b8; box-shadow: none; cursor: not-allowed; }
.create-button svg { width: 15px; height: 15px; transition: transform 150ms ease; }
.create-button:hover:not(:disabled) svg { transform: translateX(3px); }

.generation-state {
  display: flex;
  max-width: 760px;
  min-height: 420px;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  margin: 12px auto 40px;
  padding: 48px 42px;
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.88);
  text-align: center;
  box-shadow: 0 16px 48px rgba(15, 23, 42, 0.055);
  animation: rise-in 360ms ease both;
}

.generation-state--failed { border-color: #fecaca; }

.generation-state__signal {
  display: grid;
  width: 68px;
  height: 68px;
  place-items: center;
  margin-bottom: 20px;
  border-radius: 50%;
  background: #eff6ff;
  color: #2563eb;
}

.generation-state__signal svg { width: 40px; height: 40px; }
.generation-state__signal:not(.generation-state__signal--failed) svg { animation: spin 1.6s linear infinite; }
.generation-state__signal--failed { background: #fef2f2; color: #dc2626; }

.generation-state h2 { margin: 0; color: #0f172a; font-size: 21px; font-weight: 700; }
.generation-state > p { max-width: 520px; margin: 10px 0 0; color: #64748b; font-size: 12px; line-height: 1.8; }

.generation-summary {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 0;
  margin-top: 24px;
  padding: 14px 0;
  border-top: 1px solid #e2e8f0;
  border-bottom: 1px solid #e2e8f0;
}

.generation-summary span { display: grid; gap: 5px; min-width: 140px; padding: 0 20px; text-align: left; }
.generation-summary span + span { border-left: 1px solid #e2e8f0; }
.generation-summary small { color: #94a3b8; font-size: 9px; }
.generation-summary b { color: #334155; font-size: 11px; font-weight: 600; }

.generation-meter {
  position: relative;
  width: min(420px, 100%);
  height: 5px;
  overflow: hidden;
  margin-top: 25px;
  border-radius: 99px;
  background: #dbeafe;
}

.generation-meter i {
  position: absolute;
  inset: 0 auto 0 0;
  width: 36%;
  border-radius: inherit;
  background: #2563eb;
  animation: meter-run 1.5s ease-in-out infinite;
}

.state-button { margin-top: 20px; }
.state-button--secondary { border: 1px solid #cbd5e1; background: #fff; color: #334155; box-shadow: none; }
.state-button--secondary:hover { background: #f8fafc; color: #0f172a; box-shadow: none; }
.generation-state--failed .state-button { background: #dc2626; }

.mode-card:focus-visible,
.category-tab:focus-visible,
.role-card:focus-visible,
.preset-card:focus-visible,
.add-round:focus-visible,
.stepper button:focus-visible,
.difficulty-control button:focus-visible,
.remove-round:focus-visible,
.create-button:focus-visible,
.state-button:focus-visible {
  outline: 3px solid rgba(37, 99, 235, 0.35);
  outline-offset: 2px;
}

.rise-in { opacity: 0; transform: translateY(8px); animation: rise-in 500ms cubic-bezier(0.2, 0.7, 0.3, 1) forwards; }
.d1 { animation-delay: 30ms; }
.d2 { animation-delay: 90ms; }
.d3 { animation-delay: 150ms; }

@keyframes rise-in { to { opacity: 1; transform: none; } }
@keyframes spin { to { transform: rotate(360deg); } }
@keyframes meter-run { 0% { transform: translateX(-110%); } 100% { transform: translateX(310%); } }

@media (max-width: 1180px) {
  .role-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .interview-topbar__inner, .interview-content__inner, .actionbar__inner { padding-right: 26px; padding-left: 26px; }
}

@media (max-width: 980px) {
  .actionbar { left: 0; }
}

@media (max-width: 720px) {
  .interview-topbar__inner { min-height: 80px; }
  .step-chip { display: none; }
  .interview-content__inner { padding-top: 24px; }
  .setup-section { margin-bottom: 31px; }
  .section-head { align-items: flex-start; }
  .section-hint { max-width: 46%; padding-top: 14px; }
  .role-grid { grid-template-columns: 1fr 1fr; gap: 8px; }
  .role-card { padding: 10px; }
  .role-card__tags i { font-size: 10px; }
  .session-controls { align-items: flex-start; flex-direction: column; }
  .resume-control { width: 100%; flex-wrap: wrap; }
  .resume-control select { width: 100%; }
  .question-count { width: 100%; justify-content: space-between; }
  .round-card__top { flex-wrap: wrap; }
  .round-focus { flex: 1 1 160px; width: auto; }
  .difficulty-label { margin-left: 0; }
  .remove-round { margin-left: auto; }
  .actionbar__inner { min-height: 66px; justify-content: flex-end; padding-right: 18px; padding-left: 18px; }
  .action-summary { display: none; }
  .create-button { min-height: 40px; }
}

@media (max-width: 620px) {
  .interview-topbar__inner, .interview-content__inner { padding-right: 18px; padding-left: 18px; }
  .interview-topbar h1 { font-size: 21px; }
  .interview-topbar p { max-width: 260px; font-size: 11px; }
  .mode-grid, .preset-grid { grid-template-columns: 1fr; gap: 9px; }
  .mode-card { min-height: 76px; padding: 12px; }
  .category-tabs { gap: 6px; }
  .category-tab { padding: 0 10px; font-size: 11px; }
  .role-card { min-height: 78px; gap: 7px; padding: 9px 8px; }
  .role-card__icon { width: 28px; height: 28px; }
  .role-card__icon svg { width: 15px; height: 15px; }
  .role-card__body strong { font-size: 12px; }
  .role-card__tags i { font-size: 10px; }
  .role-card > .check-mark { position: absolute; top: 7px; right: 7px; width: 14px; height: 14px; }
  .role-card > .check-mark svg { width: 8px; height: 8px; }
  .custom-role { grid-template-columns: auto 1fr; }
  .custom-role input { grid-column: 1 / -1; }
  .session-controls { padding: 11px; }
  .round-card { padding: 10px; }
  .round-card__top { gap: 8px; }
  .difficulty-control button { padding: 0 7px; }
  .generation-state { min-height: 380px; padding: 34px 18px; }
  .generation-state h2 { font-size: 18px; }
  .generation-summary { width: 100%; flex-direction: column; align-items: stretch; gap: 12px; text-align: left; }
  .generation-summary span { min-width: 0; padding: 0; }
  .generation-summary span + span { border: 0; }
}

@media (prefers-reduced-motion: reduce) {
  .rise-in { opacity: 1; transform: none; animation: none; }
  .generation-state__signal:not(.generation-state__signal--failed) svg,
  .generation-meter i { animation: none; }
  .mode-card, .preset-card, .role-card, .create-button, .state-button { transition-duration: 0.01ms; }
}
</style>
