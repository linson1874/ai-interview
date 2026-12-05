<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import axios from 'axios'
import { answerQuestion, advance, finishInterview, followup, getInterview } from '@/api/interview'
import { getResume } from '@/api/resume'
import type {
  AnswerScoreVO,
  FollowupVO,
  InterviewDetailVO,
  InterviewFollowupStateVO,
  InterviewQuestionStateVO,
  InterviewProgressVO,
  QuestionItemVO,
} from '@/types/api'

// —— 页面卡 D3-2：答题页（07 J1/J2/S13/S15 + 10 §A/B/D/X4/X5；拍板七/八/九）——
type InputAid = 'text' | 'speech-to-text'
type VoiceState = 'idle' | 'recording' | 'review' | 'unsupported' | 'error'
type RoundPlanItem = { focus: string; difficulty: '入门' | '标准' | '进阶' }

interface TreeNode {
  id: number
  category: QuestionItemVO['category']
  difficulty: QuestionItemVO['difficulty']
  question: string
  isFollowup: boolean
  strategy?: FollowupVO['strategy']
  source?: FollowupVO['source']
  depth: number
  userAnswer: string | null
  score: number | null
  comment: string | null
  refAnswer: string | null
  draft: string
  answering: boolean
  following: boolean
  editing: boolean
  statusUnconfirmed: boolean
  children: TreeNode[]
}

interface InterviewContext {
  resumeId: number | null
  resumeName: string
  targetRole: string
  inputAid: InputAid
  roundPlan: RoundPlanItem[]
  questionCount: number | null
}

interface SpeechResultLike {
  isFinal: boolean
  0: { transcript: string }
}

interface SpeechEventLike extends Event {
  results: ArrayLike<SpeechResultLike>
}

interface SpeechRecognitionLike {
  lang: string
  continuous: boolean
  interimResults: boolean
  onresult: ((event: SpeechEventLike) => void) | null
  onerror: ((event: Event & { error?: string }) => void) | null
  onend: (() => void) | null
  start(): void
  stop(): void
}

type SpeechWindow = Window & {
  SpeechRecognition?: new () => SpeechRecognitionLike
  webkitSpeechRecognition?: new () => SpeechRecognitionLike
}

const route = useRoute()
const router = useRouter()
const interviewId = computed(() => Number(route.params.id))
const context = ref<InterviewContext>({
  resumeId: null,
  resumeName: '',
  targetRole: '模拟面试',
  inputAid: 'text',
  roundPlan: [{ focus: '岗位能力', difficulty: '标准' }],
  questionCount: null,
})

const pageLoading = ref(true)
const loadError = ref('')
const roots = ref<TreeNode[]>([])
const currentId = ref<number | null>(null)
const progress = ref<InterviewProgressVO | null>(null)
const advanceRecoverable = ref(false)
const elapsedSeconds = ref(0)
const showExitDialog = ref(false)
const finishing = ref(false)
const needsRefresh = ref(false)
const refreshing = ref(false)
const voiceState = ref<VoiceState>('idle')
const voiceError = ref('')
const voiceTranscriptBase = ref('')
const chatRef = ref<HTMLElement | null>(null)
let loadVersion = 0
let timerId: ReturnType<typeof setInterval> | null = null
let recognition: SpeechRecognitionLike | null = null
let pendingTimers: ReturnType<typeof setTimeout>[] = []
const REQUEST_RESULT_TIMEOUT_MS = 150000

const current = computed(() => findNode(roots.value, currentId.value))
const currentRootIndex = computed(() => roots.value.findIndex((root) => containsNode(root, currentId.value)))
const currentRoot = computed(() => roots.value[currentRootIndex.value] ?? null)
const conversationNodes = computed(() => currentRoot.value ? flattenTree([currentRoot.value]) : [])
const usesSpeechInput = computed(() => context.value.inputAid === 'speech-to-text')
const sequentialFlow = computed(() => progress.value !== null)
const answeredCount = computed(() => roots.value.filter(isNodeComplete).length)
const allRootsComplete = computed(() => roots.value.length > 0 && roots.value.every(isNodeComplete))
const hasNextRoot = computed(() => roots.value.some((root, index) => index > currentRootIndex.value && !isNodeComplete(root)))
const questionNumber = computed(() => Math.max(0, currentRootIndex.value + 1))
const roundNumber = computed(() => (current.value?.depth ?? 0) + 1)
const activePlan = computed(() => {
  if (sequentialFlow.value && context.value.resumeId === null && currentRootIndex.value === 0) {
    return { focus: '无简历开场', difficulty: '入门' as const }
  }
  const plan = context.value.roundPlan
  if (!plan.length) return { focus: '岗位能力', difficulty: '标准' as const }
  return plan[Math.min(Math.max(currentRootIndex.value, 0), plan.length - 1)] ?? plan[0]!
})
const questionTitle = computed(() => categoryTitle(currentRoot.value?.category))
const showTextFallback = computed(() => voiceState.value === 'unsupported' || voiceState.value === 'error')

function findNode(nodes: TreeNode[], id: number | null): TreeNode | null {
  if (id === null) return null
  for (const node of nodes) {
    if (node.id === id) return node
    const nested = findNode(node.children, id)
    if (nested) return nested
  }
  return null
}

function containsNode(node: TreeNode, id: number | null): boolean {
  return node.id === id || node.children.some((child) => containsNode(child, id))
}

function flattenTree(nodes: TreeNode[]): TreeNode[] {
  return nodes.flatMap((node) => [node, ...flattenTree(node.children)])
}

function findQuestionRecursive(
  questions: Array<{ id: number; userAnswer?: string | null; score?: number | null; followups?: InterviewFollowupStateVO[] }> | null | undefined,
  targetId: number,
): { id: number; userAnswer?: string | null; score?: number | null; followups?: InterviewFollowupStateVO[] } | null {
  if (!questions) return null
  for (const question of questions) {
    if (question.id === targetId) return question
    const nested = findQuestionRecursive(question.followups, targetId)
    if (nested) return nested
  }
  return null
}

function findNewFollowupForParent(
  questions: Array<{ id: number; followups?: InterviewFollowupStateVO[] }> | null | undefined,
  parentId: number,
  existingIds: Set<number> = new Set(),
): InterviewFollowupStateVO | null {
  if (!questions) return null
  for (const question of questions) {
    if (question.id === parentId) {
      return (question.followups ?? []).find((item) => !existingIds.has(item.id)) ?? null
    }
    const nested = findNewFollowupForParent(question.followups, parentId, existingIds)
    if (nested) return nested
  }
  return null
}

function syncNeedsRefresh(): void {
  needsRefresh.value = flattenTree(roots.value).some((node) => node.statusUnconfirmed)
}

function markUnconfirmed(node: TreeNode): void {
  node.statusUnconfirmed = true
  syncNeedsRefresh()
  ElMessage.info(progress.value?.phase === 'FOLLOWUP_DECISION'
    ? '无法确认面试官处理结果，请刷新状态'
    : '无法确认提交结果，请刷新后查看；看到本题答案出现之前不要重交')
}

function clearUnconfirmed(node: TreeNode): void {
  node.statusUnconfirmed = false
  syncNeedsRefresh()
}

function clearPendingTimers(): void {
  pendingTimers.forEach(clearTimeout)
  pendingTimers = []
}

function scheduleVerify(task: () => void, delay: number): void {
  const timer = setTimeout(() => {
    pendingTimers = pendingTimers.filter((item) => item !== timer)
    task()
  }, delay)
  pendingTimers.push(timer)
}

function remainingRequestWait(startKey: string): number {
  const rawStart = sessionStorage.getItem(startKey)
  const savedStart = rawStart === null || rawStart.trim() === '' ? NaN : Number(rawStart)
  if (!Number.isFinite(savedStart)) {
    sessionStorage.setItem(startKey, Date.now().toString())
    return REQUEST_RESULT_TIMEOUT_MS
  }
  const elapsed = Math.max(0, Date.now() - savedStart)
  return Math.max(0, REQUEST_RESULT_TIMEOUT_MS - elapsed)
}

function deferAmbiguousStatusCheck(error: unknown, startKey: string, task: () => void): boolean {
  if (!axios.isAxiosError(error) || error.response) return false
  const remaining = remainingRequestWait(startKey)
  if (remaining === 0) return false
  scheduleVerify(task, remaining)
  return true
}

function makeLiveFollowupNode(
  parent: TreeNode,
  item: { id: number; question: string; strategy?: FollowupVO['strategy']; source?: FollowupVO['source']; depth: number },
): TreeNode {
  return {
    id: item.id,
    category: parent.category,
    difficulty: parent.difficulty,
    question: item.question,
    isFollowup: true,
    strategy: item.strategy,
    source: item.source,
    depth: item.depth,
    userAnswer: null,
    score: null,
    comment: null,
    refAnswer: null,
    draft: '',
    answering: false,
    following: false,
    editing: false,
    statusUnconfirmed: false,
    children: [],
  }
}

function adoptFollowup(parent: TreeNode, item: { id: number; question: string; strategy?: FollowupVO['strategy']; source?: FollowupVO['source']; depth: number }): void {
  const child = makeLiveFollowupNode(parent, item)
  parent.children.push(child)
  currentId.value = child.id
}

async function verifyAnswerFromDetail(id: number, node: TreeNode, startKey: string, submitted: string | null, version: number): Promise<void> {
  try {
    const recheck = await getInterview(id)
    if (version !== loadVersion) return
    const question = findQuestionRecursive(recheck.questions, node.id)
    const text = submitted ?? node.userAnswer
    if (question && question.score != null && question.userAnswer === text) {
      node.score = question.score
      node.comment = null
      node.refAnswer = null
      node.userAnswer = question.userAnswer ?? text
      sessionStorage.removeItem(startKey)
      node.answering = false
      clearUnconfirmed(node)
      progress.value = recheck.progress ?? null
      if (recheck.progress?.phase === 'FOLLOWUP_DECISION' && recheck.progress.activeQuestionId === node.id) {
        currentId.value = node.id
        advanceRecoverable.value = true
      } else if (recheck.progress) {
        await loadSession()
      }
      return
    }
    if (question && question.userAnswer === text && question.score === null) {
      sessionStorage.removeItem(startKey)
      node.answering = false
      node.editing = true
      node.draft = text ?? ''
      clearUnconfirmed(node)
      progress.value = recheck.progress ?? null
      return
    }
    sessionStorage.removeItem(startKey)
    node.answering = false
    node.editing = true
    node.draft = text ?? ''
    node.userAnswer = question?.userAnswer ?? null
    clearUnconfirmed(node)
    ElMessage.info('请重新提交答案。')
  } catch {
    if (version !== loadVersion) return
    node.answering = true
    node.editing = false
    markUnconfirmed(node)
  }
}

async function verifyFollowupFromDetail(id: number, node: TreeNode, startKey: string, version: number): Promise<void> {
  try {
    const recheck = await getInterview(id)
    if (version !== loadVersion) return
    const existingIds = new Set(node.children.map((child) => child.id))
    const next = findNewFollowupForParent(recheck.questions, node.id, existingIds)
    if (next) {
      adoptFollowup(node, next)
      sessionStorage.removeItem(startKey)
      node.following = false
      clearUnconfirmed(node)
      return
    }
    sessionStorage.removeItem(startKey)
    node.following = false
    clearUnconfirmed(node)
  } catch {
    if (version !== loadVersion) return
    node.following = true
    markUnconfirmed(node)
  }
}

async function verifyAdvanceFromDetail(id: number, node: TreeNode, startKey: string, version: number): Promise<void> {
  try {
    const recheck = await getInterview(id)
    if (version !== loadVersion) return
    const latest = recheck.progress
    sessionStorage.removeItem(startKey)
    node.following = false
    if (!latest || latest.phase !== 'FOLLOWUP_DECISION' || latest.activeQuestionId !== node.id) {
      clearUnconfirmed(node)
      advanceRecoverable.value = false
      await loadSession()
      return
    }
    progress.value = latest
    currentId.value = latest.activeQuestionId
    advanceRecoverable.value = true
    clearUnconfirmed(node)
  } catch {
    if (version !== loadVersion) return
    node.following = true
    markUnconfirmed(node)
  }
}

function isNodeComplete(node: TreeNode): boolean {
  if (sequentialFlow.value && progress.value?.phase === 'FOLLOWUP_DECISION'
    && containsNode(node, progress.value.activeQuestionId)) return false
  return node.score !== null && node.children.every(isNodeComplete)
}

function firstIncompleteNode(node: TreeNode): TreeNode | null {
  if (node.score === null) return node
  for (const child of node.children) {
    const incomplete = firstIncompleteNode(child)
    if (incomplete) return incomplete
  }
  return null
}

function deepestNode(node: TreeNode): TreeNode {
  return node.children.length ? deepestNode(node.children[node.children.length - 1]!) : node
}

function makeFollowupNode(question: InterviewFollowupStateVO, category: QuestionItemVO['category'], difficulty: QuestionItemVO['difficulty']): TreeNode {
  return {
    id: question.id,
    category,
    difficulty,
    question: question.question,
    isFollowup: true,
    strategy: question.strategy,
    depth: question.depth,
    userAnswer: question.userAnswer,
    score: question.score,
    comment: null,
    refAnswer: null,
    draft: '',
    answering: false,
    following: false,
    editing: false,
    statusUnconfirmed: false,
    children: question.followups.map((child) => makeFollowupNode(child, category, difficulty)),
  }
}

function makeRootNode(question: InterviewQuestionStateVO): TreeNode {
  return {
    id: question.id,
    category: question.category,
    difficulty: question.difficulty,
    question: question.question,
    isFollowup: false,
    depth: 0,
    userAnswer: question.userAnswer ?? null,
    score: question.score ?? null,
    comment: null,
    refAnswer: null,
    draft: '',
    answering: false,
    following: false,
    editing: false,
    statusUnconfirmed: false,
    children: (question.followups ?? []).map((child) => makeFollowupNode(child, question.category, question.difficulty)),
  }
}

function queryString(key: string): string {
  const value = route.query[key]
  return Array.isArray(value) ? String(value[0] ?? '') : typeof value === 'string' ? value : ''
}

function parseRoundPlan(value: string): RoundPlanItem[] {
  try {
    const parsed: unknown = JSON.parse(value)
    if (!Array.isArray(parsed)) return []
    return parsed.flatMap((item): RoundPlanItem[] => {
      if (!item || typeof item !== 'object') return []
      const candidate = item as Record<string, unknown>
      const focus = typeof candidate.focus === 'string' ? candidate.focus : ''
      const difficulty = candidate.difficulty
      if (!focus || !['入门', '标准', '进阶'].includes(String(difficulty))) return []
      return [{ focus, difficulty: difficulty as RoundPlanItem['difficulty'] }]
    })
  } catch {
    return []
  }
}

function cachedContext(id: number): Partial<InterviewContext> {
  try {
    const raw = sessionStorage.getItem(`ai-interview:live:${id}`)
    if (!raw) return {}
    const value = JSON.parse(raw) as Record<string, unknown>
    return {
      resumeId: typeof value.resumeId === 'number' ? value.resumeId : null,
      resumeName: typeof value.resumeName === 'string' ? value.resumeName : '',
      targetRole: typeof value.targetRole === 'string' ? value.targetRole : '',
      inputAid: value.inputAid === 'speech-to-text' ? 'speech-to-text' : 'text',
      roundPlan: Array.isArray(value.roundPlan) ? parseRoundPlan(JSON.stringify(value.roundPlan)) : [],
    }
  } catch {
    return {}
  }
}

function restoreContext(detail: InterviewDetailVO): void {
  const cached = cachedContext(detail.id)
  const planFromQuery = parseRoundPlan(queryString('roundPlan'))
  const sessionMeta = detail.sessionMeta
  const planFromSession = parseRoundPlan(JSON.stringify(sessionMeta.roundPlan))
  const rawResumeId = Number(queryString('resumeId'))
  const queryResumeId = Number.isSafeInteger(rawResumeId) && rawResumeId > 0 ? rawResumeId : null
  const roundPlan = sessionMeta
    ? planFromSession
    : cached.roundPlan?.length
      ? cached.roundPlan
      : planFromQuery.length
        ? planFromQuery
        : [{ focus: '岗位能力', difficulty: '标准' as const }]

  context.value = {
    resumeId: sessionMeta ? sessionMeta.resumeId : cached.resumeId ?? queryResumeId,
    resumeName: cached.resumeName || queryString('resumeName'),
    targetRole: sessionMeta?.targetRole || cached.targetRole || queryString('targetRole') || '模拟面试',
    inputAid: cached.inputAid ?? (queryString('inputAid') === 'speech-to-text' ? 'speech-to-text' : 'text'),
    roundPlan,
    questionCount: detail.questionCount || Number(queryString('questionCount')) || null,
  }

  sessionStorage.setItem(`ai-interview:live:${detail.id}`, JSON.stringify(context.value))
  if (context.value.resumeId && !context.value.resumeName) {
    void getResume(context.value.resumeId).then((resume) => {
      context.value.resumeName = resume.realName
      sessionStorage.setItem(`ai-interview:live:${detail.id}`, JSON.stringify(context.value))
    }).catch(() => undefined)
  }
}

async function loadSession(): Promise<void> {
  const version = ++loadVersion
  const id = interviewId.value
  pageLoading.value = true
  loadError.value = ''
  needsRefresh.value = false
  advanceRecoverable.value = false
  progress.value = null
  clearPendingTimers()
  roots.value = []
  currentId.value = null

  if (!Number.isSafeInteger(id) || id <= 0) {
    pageLoading.value = false
    loadError.value = '面试场次编号无效。'
    return
  }

  try {
    const detail = await getInterview(id)
    if (version !== loadVersion) return
    restoreContext(detail)
    progress.value = detail.progress ?? null
    if (detail.status === 2) {
      await router.replace({ path: `/interviews/${id}/report`, query: reportQuery(detail) })
      return
    }
    if (detail.status !== 1 || !detail.questions) {
      loadError.value = detail.status === 3 ? '本场题目生成失败，请返回模拟面试重新开始。' : '本场题目尚未就绪，请稍后从面试记录继续。'
      return
    }
    if (detail.questions.length === 0) {
      loadError.value = '本场暂时没有可作答的题目，请返回面试记录查看。'
      return
    }

    roots.value = detail.questions.map(makeRootNode)
    if (detail.progress) {
      const p = detail.progress
      currentId.value = p.phase === 'COMPLETE' ? null : p.activeQuestionId
      if (p.phase === 'FOLLOWUP_DECISION') {
        const node = findNodeById(p.activeQuestionId)
        if (node) {
          node.editing = false
          node.draft = ''
        }
      }
    } else {
      const firstRoot = roots.value.find((root) => !isNodeComplete(root)) ?? roots.value[0]
      currentId.value = firstRoot ? (firstIncompleteNode(firstRoot)?.id ?? deepestNode(firstRoot).id) : null
    }
    beginTimer(id)

    const pendingAnswers = flattenTree(roots.value).filter((node) => node.userAnswer && node.score === null)
    for (const node of pendingAnswers) {
      const startKey = `ai-interview:answer-start:${id}:${node.id}`
      node.editing = false
      node.draft = ''
      node.answering = true
      const remainingTime = remainingRequestWait(startKey)
      scheduleVerify(() => {
        void verifyAnswerFromDetail(id, node, startKey, node.userAnswer, version)
      }, remainingTime)
    }

    if (detail.progress?.phase === 'FOLLOWUP_DECISION' && detail.progress.activeQuestionId !== null) {
      const node = findNodeById(detail.progress.activeQuestionId)
      if (node) {
        const advanceKey = `ai-interview:advance-start:${id}:${node.id}`
        node.following = true
        const remainingTime = remainingRequestWait(advanceKey)
        scheduleVerify(() => {
          void verifyAdvanceFromDetail(id, node, advanceKey, version)
        }, remainingTime)
      }
    }

    if (!detail.progress) for (const root of roots.value) {
      for (const node of flattenTree([root])) {
        if (node.score === null || node.children.length > 0) continue
        const followupKey = `ai-interview:followup-start:${id}:${node.id}`
        if (!sessionStorage.getItem(followupKey)) continue
        node.following = true
        const remainingTime = remainingRequestWait(followupKey)
        scheduleVerify(() => {
          void verifyFollowupFromDetail(id, node, followupKey, version)
        }, remainingTime)
      }
    }
  } catch {
    if (version === loadVersion) loadError.value = '无法读取本场面试，请返回面试记录重试。'
  } finally {
    if (version === loadVersion) pageLoading.value = false
  }
}

function findNodeById(id: number | null): TreeNode | null {
  if (id === null) return null
  for (const root of roots.value) {
    const found = flattenTree([root]).find(n => n.id === id)
    if (found) return found
  }
  return null
}

function categoryTitle(category: QuestionItemVO['category'] | undefined): string {
  const names: Record<QuestionItemVO['category'], string> = {
    八股: '技术基础',
    项目: '项目经历',
    场景: '场景分析',
    HR: '行为面试',
  }
  return category ? names[category] : '本轮面试'
}

function rootState(root: TreeNode): '已完成' | '作答中' | '待开始' {
  if (isNodeComplete(root)) return '已完成'
  if (containsNode(root, currentId.value) || flattenTree([root]).some((node) => node.userAnswer !== null || node.score !== null)) return '作答中'
  return '待开始'
}

function selectRoot(root: TreeNode): void {
  if (sequentialFlow.value) return
  const pending = firstIncompleteNode(root)
  currentId.value = pending?.id ?? deepestNode(root).id
  resetVoiceState()
  void nextTick(scrollChatToTop)
}

function selectNode(node: TreeNode): void {
  if (sequentialFlow.value) return
  currentId.value = node.id
  resetVoiceState()
  void nextTick(scrollChatToTop)
}

function scrollChatToTop(): void {
  if (chatRef.value) chatRef.value.scrollTop = 0
}

function scrollChatToBottom(): void {
  if (chatRef.value) chatRef.value.scrollTo({ top: chatRef.value.scrollHeight, behavior: prefersReducedMotion() ? 'auto' : 'smooth' })
}

function prefersReducedMotion(): boolean {
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

async function submitAnswer(): Promise<void> {
  const node = current.value
  if (!node || node.score !== null || node.answering || needsRefresh.value) return
  const startKey = `ai-interview:answer-start:${interviewId.value}:${node.id}`
  if (sessionStorage.getItem(startKey)) {
    ElMessage.info('请等待当前请求完成或刷新状态。')
    return
  }
  const text = node.draft.trim()
  if (!text) return

  node.answering = true
  node.editing = false
  node.userAnswer = text
  node.draft = ''
  sessionStorage.setItem(startKey, Date.now().toString())
  await nextTick()
  scrollChatToBottom()

  try {
    const result: AnswerScoreVO = await answerQuestion(interviewId.value, node.id, { answer: text })
    sessionStorage.removeItem(startKey)
    node.score = result.score
    node.comment = null
    node.refAnswer = result.refAnswer
    node.answering = false
    if (sequentialFlow.value) {
      progress.value = { activeQuestionId: node.id, phase: 'FOLLOWUP_DECISION' }
      void requestAdvance(node.id)
    }
    clearUnconfirmed(node)
    voiceState.value = 'idle'
    voiceTranscriptBase.value = ''
    await nextTick()
    scrollChatToBottom()
  } catch (error) {
    if (deferAmbiguousStatusCheck(error, startKey, () => {
      void verifyAnswerFromDetail(interviewId.value, node, startKey, text, loadVersion)
    })) return
    // S13 降级：answer 已落库时保留文本，按 S15 stale 规则核对（07 J1/S13/S15）
    await verifyAnswerFromDetail(interviewId.value, node, startKey, text, loadVersion)
  }
}

function editAnswer(node: TreeNode): void {
  node.draft = node.userAnswer ?? ''
  node.editing = true
  voiceState.value = usesSpeechInput.value ? 'review' : 'idle'
  void nextTick(() => chatRef.value?.scrollTo({ top: chatRef.value.scrollHeight, behavior: 'smooth' }))
}

async function requestFollowup(node: TreeNode): Promise<void> {
  if (sequentialFlow.value) return
  // F1 门控（#67 判分窗口案）：判分响应未返回（score=null）绝不 enable
  if (node.score === null || node.following || node.children.length > 0 || needsRefresh.value) return
  const startKey = `ai-interview:followup-start:${interviewId.value}:${node.id}`
  if (sessionStorage.getItem(startKey)) {
    ElMessage.info('请等待当前追问请求完成或刷新状态。')
    return
  }
  node.following = true
  sessionStorage.setItem(startKey, Date.now().toString())

  try {
    const result = await followup(interviewId.value, node.id)
    sessionStorage.removeItem(startKey)
    adoptFollowup(node, {
      id: result.questionId,
      question: result.question,
      strategy: result.strategy,
      source: result.source,
      depth: result.depth,
    })
    node.following = false
    clearUnconfirmed(node)
    voiceState.value = 'idle'
    await nextTick()
    scrollChatToBottom()
  } catch (error) {
    if (deferAmbiguousStatusCheck(error, startKey, () => {
      void verifyFollowupFromDetail(interviewId.value, node, startKey, loadVersion)
    })) return
    await verifyFollowupFromDetail(interviewId.value, node, startKey, loadVersion)
  }
}

async function refreshStatus(): Promise<void> {
  if (refreshing.value) return
  const id = interviewId.value
  const version = loadVersion
  if (progress.value?.phase === 'FOLLOWUP_DECISION' && progress.value.activeQuestionId !== null) {
    const node = findNodeById(progress.value.activeQuestionId)
    if (node) {
      refreshing.value = true
      clearPendingTimers()
      const startKey = `ai-interview:advance-start:${id}:${node.id}`
      await verifyAdvanceFromDetail(id, node, startKey, version)
      refreshing.value = false
      return
    }
  }
  const pendingAnswers = flattenTree(roots.value).filter((node) => node.answering)
  const pendingFollowups = flattenTree(roots.value).filter((node) => node.following)
  if (pendingAnswers.length === 0 && pendingFollowups.length === 0) {
    await loadSession()
    return
  }
  refreshing.value = true
  clearPendingTimers()
  try {
    for (const node of pendingAnswers) {
      const startKey = `ai-interview:answer-start:${id}:${node.id}`
      await verifyAnswerFromDetail(id, node, startKey, node.userAnswer, version)
    }
    for (const node of pendingFollowups) {
      const startKey = `ai-interview:followup-start:${id}:${node.id}`
      await verifyFollowupFromDetail(id, node, startKey, version)
    }
  } finally {
    refreshing.value = false
  }
}

async function requestAdvance(questionId: number, recovery = false): Promise<void> {
  const id = interviewId.value
  if (!Number.isSafeInteger(id) || id <= 0 || !sequentialFlow.value) return
  const node = findNodeById(questionId)
  if (!node) return
  const startKey = `ai-interview:advance-start:${id}:${questionId}`
  if (recovery) {
    if (!advanceRecoverable.value) return
    advanceRecoverable.value = false
  } else if (sessionStorage.getItem(startKey)) {
    ElMessage.info('请等待面试官处理完成或刷新状态。')
    return
  }
  node.following = true
  node.editing = false
  currentId.value = questionId
  progress.value = { activeQuestionId: questionId, phase: 'FOLLOWUP_DECISION' }
  sessionStorage.setItem(startKey, Date.now().toString())
  try {
    const res = await advance(id, questionId)
    sessionStorage.removeItem(startKey)
    node.following = false
    clearUnconfirmed(node)
    progress.value = res.progress
    advanceRecoverable.value = false
    if (res.action === 'ASK_FOLLOWUP' && res.followup) {
      const existing = node.children.find((child) => child.id === res.followup!.questionId)
      if (!existing) {
        const child: TreeNode = {
          id: res.followup.questionId,
          category: node.category,
          difficulty: node.difficulty,
          question: res.followup.question,
          isFollowup: true,
          strategy: res.followup.strategy,
          source: res.followup.source,
          depth: res.followup.depth,
          userAnswer: null,
          score: null,
          comment: null,
          refAnswer: null,
          draft: '',
          answering: false,
          following: false,
          editing: false,
          statusUnconfirmed: false,
          children: [],
        }
        node.children.push(child)
      }
    }
    currentId.value = res.progress.phase === 'COMPLETE' ? null : res.progress.activeQuestionId
    if (res.action === 'COMPLETE') {
      ElMessage.info('本场已完成，请交卷查看报告。')
    }
  } catch (error) {
    if (deferAmbiguousStatusCheck(error, startKey, () => {
      void verifyAdvanceFromDetail(id, node, startKey, loadVersion)
    })) {
      node.following = true
      return
    }
    await verifyAdvanceFromDetail(id, node, startKey, loadVersion)
  }
}

function recoverAdvance(): void {
  const node = current.value
  if (node && advanceRecoverable.value) void requestAdvance(node.id, true)
}

function nextRoot(): void {
  const nextIndex = roots.value.findIndex((root, index) => index > currentRootIndex.value && !isNodeComplete(root))
  const wrappedIndex = nextIndex >= 0 ? nextIndex : roots.value.findIndex((root) => !isNodeComplete(root))
  if (wrappedIndex < 0) return
  selectRoot(roots.value[wrappedIndex]!)
}

function reportQuery(detail?: InterviewDetailVO): Record<string, string> {
  const query: Record<string, string> = {}
  const resumeId = context.value.resumeId ?? detail?.sessionMeta?.resumeId
  if (resumeId) query.resumeId = String(resumeId)
  if (context.value.targetRole) query.targetJob = context.value.targetRole
  if (detail?.createTime) query.createTime = detail.createTime
  return query
}

async function confirmFinish(): Promise<void> {
  if (finishing.value) return
  const unanswered = roots.value.filter((root) => !isNodeComplete(root)).length
  const message = unanswered
    ? `还有 ${unanswered} 道题未完成，未评分题不会计入总分。交卷后将生成本场评估，确定吗？`
    : '交卷后将生成本场评估，确定吗？'
  const action = await ElMessageBox.confirm(message, '结束本场面试', {
    confirmButtonText: '交卷并查看评估',
    cancelButtonText: '继续面试',
    type: 'warning',
  }).catch(() => null)
  if (action !== 'confirm') return

  finishing.value = true
  try {
    await finishInterview(interviewId.value)
    await router.push({ path: `/interviews/${interviewId.value}/report`, query: reportQuery() })
  } catch {
    // Existing interview status errors are reported by the shared interceptor.
  } finally {
    finishing.value = false
    showExitDialog.value = false
  }
}

function leaveToRecords(): void {
  showExitDialog.value = false
  void router.push('/interviews')
}

function beginTimer(id: number): void {
  if (timerId) clearInterval(timerId)
  const key = `ai-interview:started:${id}`
  let startedAt = Number(sessionStorage.getItem(key))
  if (!Number.isFinite(startedAt) || startedAt <= 0) {
    startedAt = Date.now()
    sessionStorage.setItem(key, String(startedAt))
  }
  const update = () => { elapsedSeconds.value = Math.max(0, Math.floor((Date.now() - startedAt) / 1000)) }
  update()
  timerId = setInterval(update, 1000)
}

function timerLabel(seconds: number): string {
  const minutes = Math.floor(seconds / 60)
  const remainder = seconds % 60
  return `${String(minutes).padStart(2, '0')}:${String(remainder).padStart(2, '0')}`
}

function handleComposerKeydown(event: KeyboardEvent): void {
  if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
    event.preventDefault()
    void submitAnswer()
  }
}

function startVoiceCapture(): void {
  const SpeechRecognition = (window as SpeechWindow).SpeechRecognition ?? (window as SpeechWindow).webkitSpeechRecognition
  if (!SpeechRecognition) {
    voiceState.value = 'unsupported'
    voiceError.value = '此浏览器没有语音转写能力，可以直接编辑下方文本。'
    return
  }

  voiceError.value = ''
  voiceTranscriptBase.value = current.value?.draft ?? ''
  const nextRecognition = new SpeechRecognition()
  recognition = nextRecognition
  nextRecognition.lang = 'zh-CN'
  nextRecognition.continuous = true
  nextRecognition.interimResults = true
  voiceState.value = 'recording'
  nextRecognition.onresult = (event) => {
    const node = current.value
    if (!node) return
    const transcript: string[] = []
    for (let index = 0; index < event.results.length; index += 1) {
      const result = event.results[index]
      if (result?.[0]?.transcript) transcript.push(result[0].transcript)
    }
    node.draft = `${voiceTranscriptBase.value}${transcript.join('')}`.slice(0, 1000)
  }
  nextRecognition.onerror = (event) => {
    voiceState.value = 'error'
    voiceError.value = event.error === 'not-allowed' ? '麦克风权限未开启，请允许浏览器使用麦克风后重试。' : '语音转写中断，可重新录制或编辑已识别内容。'
    recognition = null
  }
  nextRecognition.onend = () => {
    if (voiceState.value === 'recording') voiceState.value = 'review'
    recognition = null
  }
  try {
    nextRecognition.start()
  } catch {
    voiceState.value = 'error'
    voiceError.value = '语音录制无法启动，请检查麦克风权限后重试。'
    recognition = null
  }
}

function stopVoiceCapture(): void {
  recognition?.stop()
  if (voiceState.value === 'recording') voiceState.value = 'review'
}

function restartVoiceCapture(): void {
  const node = current.value
  if (node) node.draft = ''
  voiceTranscriptBase.value = ''
  voiceState.value = 'idle'
  voiceError.value = ''
  startVoiceCapture()
}

function resetVoiceState(): void {
  const activeRecognition = recognition
  recognition = null
  if (activeRecognition) {
    activeRecognition.onresult = null
    activeRecognition.onerror = null
    activeRecognition.onend = null
    activeRecognition.stop()
  }
  voiceState.value = 'idle'
  voiceError.value = ''
  voiceTranscriptBase.value = ''
}

function syncTimer(): void {
  if (timerId) clearInterval(timerId)
  if (Number.isSafeInteger(interviewId.value) && interviewId.value > 0) beginTimer(interviewId.value)
}

watch(interviewId, () => {
  resetVoiceState()
  void loadSession()
  syncTimer()
}, { immediate: true })

onMounted(syncTimer)
onBeforeUnmount(() => {
  if (timerId) clearInterval(timerId)
  clearPendingTimers()
  recognition?.stop()
  loadVersion += 1
})
</script>

<template>
  <div class="live-workspace">
    <header class="live-topbar">
      <div class="live-brand">
        <span class="live-brand__mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round">
            <path d="M6 13v-2M10 16V8M14 14v-4M18 12v-1" />
          </svg>
        </span>
        <div class="live-brand__copy">
          <strong>{{ context.targetRole }}</strong>
          <span>{{ activePlan.focus }} · {{ usesSpeechInput ? '语音听写辅助' : '文字输入' }} · {{ activePlan.difficulty }}</span>
        </div>
      </div>
      <div class="live-topbar__actions">
        <span class="live-timer" aria-label="面试时长">
          <i aria-hidden="true"></i>{{ timerLabel(elapsedSeconds) }}
        </span>
        <button class="live-exit" type="button" @click="showExitDialog = true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M19 12H5M12 19l-7-7 7-7" /></svg>
          退出面试
        </button>
      </div>
    </header>

    <main class="live-layout">
      <section v-if="pageLoading" class="live-stage live-stage--loading" aria-busy="true" aria-label="正在载入面试">
        <div class="live-loading-card">
          <span class="live-loading-mark" aria-hidden="true"><i /><i /><i /></span>
          <strong>正在恢复本场面试</strong>
          <span class="live-skeleton live-skeleton--wide"></span>
          <span class="live-skeleton"></span>
          <span class="live-skeleton live-skeleton--short"></span>
        </div>
      </section>

      <section v-else-if="loadError" class="live-stage live-stage--error" role="alert">
        <div class="live-error-card">
          <span class="live-error-icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="9" /><path d="M12 8v5M12 16h.01" /></svg>
          </span>
          <h1>无法进入本场面试</h1>
          <p>{{ loadError }}</p>
          <button class="live-primary" type="button" @click="router.push('/interviews')">返回面试记录</button>
        </div>
      </section>

      <section v-else class="live-stage">
        <section class="live-question-card" aria-label="面试对话">
          <header class="live-question-head">
            <div class="live-question-head__copy">
              <div class="live-question-meta">
                <span>第 {{ questionNumber }} 题 · 第 {{ roundNumber }} 轮对话</span>
                <span>{{ activePlan.focus }}</span>
              </div>
              <h1>{{ questionTitle }}</h1>
            </div>
            <span class="live-turn-status" :class="{ 'live-turn-status--busy': current?.answering || current?.following, 'live-turn-status--done': current && current.score !== null && progress?.phase !== 'FOLLOWUP_DECISION' }">
              <i aria-hidden="true"></i>
              {{ needsRefresh ? '状态待确认' : current?.answering ? '面试官正在评估' : current?.following ? '面试官正在整理追问' : progress?.phase === 'FOLLOWUP_DECISION' ? '面试官处理中' : current && current.score !== null ? '回答已记录' : '轮到你作答' }}
            </span>
          </header>

          <div ref="chatRef" class="live-chat" aria-live="polite">
            <template v-for="node in conversationNodes" :key="node.id">
              <article class="live-message live-message--interviewer" :class="{ 'live-message--followup': node.isFollowup }">
                <span class="live-avatar live-avatar--interviewer" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="5" r="2.4" /><path d="M8 21v-5.5L6.5 11 9.5 9 12 12.5 14.5 9l3-2 3.5 2L17.5 15.5V21M9 12h.01M15 12h.01" /></svg>
                </span>
                <div class="live-message__body">
                  <span class="live-message__label">{{ node.isFollowup ? `面试官 · 追问第 ${node.depth} 轮` : '面试官' }}</span>
                  <div class="live-bubble live-bubble--question">{{ node.question }}</div>
                  <button v-if="!sequentialFlow && node.isFollowup && node.score === null && currentId !== node.id" class="live-inline-action" type="button" @click="selectNode(node)">回答这条追问</button>
                </div>
              </article>

              <article v-if="node.userAnswer" class="live-message live-message--candidate">
                <span class="live-avatar live-avatar--candidate" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="8" r="3.2" /><path d="M5 20a7 7 0 0 1 14 0" /></svg>
                </span>
                <div class="live-message__body">
                  <span class="live-message__label">我</span>
                  <div class="live-bubble live-bubble--answer">{{ node.userAnswer }}</div>
                </div>
              </article>
            </template>

            <article v-if="current?.answering || current?.following" class="live-message live-message--interviewer">
              <span class="live-avatar live-avatar--interviewer" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="5" r="2.4" /><path d="M8 21v-5.5L6.5 11 9.5 9 12 12.5 14.5 9l3-2 3.5 2L17.5 15.5V21" /></svg>
              </span>
              <div class="live-message__body">
                <span class="live-message__label">面试官</span>
                <div class="live-bubble live-bubble--typing" aria-label="面试官正在输入"><i></i><i></i><i></i></div>
              </div>
            </article>

            <div v-if="!currentRoot" class="live-empty">本场暂时没有可展示的题目。</div>
          </div>

          <footer class="live-composer">
            <div v-if="needsRefresh" class="live-after-answer">
              <div class="live-after-answer__copy">
                <span class="live-after-answer__dot" aria-hidden="true"></span>
                <span>{{ progress?.phase === 'FOLLOWUP_DECISION' ? '无法确认面试官处理结果，请先刷新状态' : '无法确认提交结果，看到本题答案出现之前不要重交' }}</span>
              </div>
              <button class="live-send" type="button" :disabled="refreshing" @click="refreshStatus">
                {{ refreshing ? '正在刷新…' : '刷新状态' }}
              </button>
            </div>
            <div v-else-if="sequentialFlow && progress?.phase === 'FOLLOWUP_DECISION'" class="live-after-answer">
              <div class="live-after-answer__copy">
                <span class="live-after-answer__dot" aria-hidden="true"></span>
                <span>{{ advanceRecoverable ? '面试官处理尚未完成，可恢复同一决策' : '面试官正在根据评分推进流程' }}</span>
              </div>
              <div class="live-after-answer__actions">
                <button class="live-secondary" type="button" :disabled="refreshing || (current?.following && !needsRefresh)" @click="refreshStatus">
                  {{ refreshing ? '正在刷新…' : needsRefresh ? '刷新状态' : '核对进度' }}
                </button>
                <button v-if="advanceRecoverable" class="live-send" type="button" :disabled="finishing" @click="recoverAdvance">
                  重试面试官处理
                </button>
              </div>
            </div>
            <template v-else-if="current && current.score === null && (!sequentialFlow || (progress?.phase === 'ANSWER' && current.id === progress.activeQuestionId))">
              <template v-if="!usesSpeechInput || showTextFallback || voiceState === 'review'">
                <div class="live-input-wrap" :class="{ 'live-input-wrap--voice': usesSpeechInput }">
                  <textarea
                    v-model="current.draft"
                    rows="1"
                    maxlength="1000"
                    :disabled="current.answering || current.following || (usesSpeechInput && voiceState === 'recording')"
                    :placeholder="usesSpeechInput ? '核对语音转写，可直接修改…' : '输入你的回答，按 Ctrl + Enter 发送…'"
                    :aria-label="usesSpeechInput ? '核对语音转写' : '你的回答'"
                    @keydown="handleComposerKeydown"
                  ></textarea>
                  <span v-if="usesSpeechInput" class="live-input-note">语音转写 · 确认后以文本提交</span>
                </div>
                <div v-if="usesSpeechInput" class="live-voice-actions">
                  <span v-if="voiceError" class="live-voice-error" role="status">{{ voiceError }}</span>
                  <button class="live-secondary" type="button" :disabled="current.answering || current.following" @click="restartVoiceCapture">重新录音</button>
                </div>
                <button class="live-send" type="button" :disabled="!current.draft.trim() || current.answering || current.following" @click="submitAnswer">
                  <span>{{ current.answering ? '发送中' : '发送' }}</span>
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M22 2 11 13M22 2l-7 20-4-9-9-4 20-7z" /></svg>
                </button>
              </template>

              <template v-else>
                <p class="live-voice-error" v-if="voiceState === 'unsupported'" role="status">{{ voiceError }}</p>
                <button
                  class="live-record-button"
                  :class="{ 'live-record-button--active': voiceState === 'recording' }"
                  type="button"
                  :disabled="current.answering || current.following"
                  :aria-pressed="voiceState === 'recording'"
                  @click="voiceState === 'recording' ? stopVoiceCapture() : startVoiceCapture()"
                >
                  <span class="live-record-button__icon">
                    <svg v-if="voiceState !== 'recording'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="2" width="6" height="12" rx="3" /><path d="M5 10a7 7 0 0 0 14 0M12 17v5M8 22h8" /></svg>
                    <span v-else class="live-record-button__stop" aria-hidden="true"></span>
                  </span>
                  <span>{{ voiceState === 'recording' ? '停止听写' : '开始语音听写' }}</span>
                  <span v-if="voiceState === 'recording'" class="live-wave" aria-hidden="true"><i /><i /><i /><i /><i /><i /><i /></span>
                </button>
                <span v-if="voiceState === 'recording'" class="live-voice-hint">正在识别语音</span>
                <span v-else-if="voiceState === 'error'" class="live-voice-error" role="status">{{ voiceError }}</span>
              </template>
            </template>

            <div v-else-if="current && current.score !== null && !sequentialFlow" class="live-after-answer">
              <div class="live-after-answer__copy">
                <span class="live-after-answer__dot" aria-hidden="true"></span>
                <span>回答已记录</span>
              </div>
              <div class="live-after-answer__actions">
                <!-- F1 门控：score 非 null 才可追问（#67 判分窗口案） -->
                <button v-if="current && current.children.length === 0" class="live-secondary" type="button" :disabled="current.following" @click="requestFollowup(current)">
                  {{ current.following ? '正在生成追问…' : '追问本题' }}
                </button>
                <button v-if="hasNextRoot" class="live-send" type="button" @click="nextRoot">
                  下一题
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6" /></svg>
                </button>
                <button v-else-if="allRootsComplete" class="live-send" type="button" :disabled="finishing" @click="confirmFinish">
                  {{ finishing ? '正在交卷…' : '结束并查看评估' }}
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m5 12 4 4L19 6" /></svg>
                </button>
                <button v-if="current" class="live-text-action" type="button" @click="editAnswer(current)">修改回答</button>
              </div>
            </div>

            <div v-else-if="allRootsComplete" class="live-after-answer">
              <div class="live-after-answer__copy"><span class="live-after-answer__dot" aria-hidden="true"></span><span>本场题目已完成</span></div>
              <button class="live-send" type="button" :disabled="finishing" @click="confirmFinish">结束并查看评估</button>
            </div>
          </footer>
        </section>
      </section>

      <aside v-if="!pageLoading && !loadError" class="live-side" aria-label="本场进度">
        <section class="live-side-card">
          <header class="live-side-head">
            <h2>本场进度</h2>
            <span>{{ answeredCount }} / {{ roots.length }}</span>
          </header>
          <div class="live-progress" :style="{ '--progress-count': Math.max(roots.length, 1) }" aria-hidden="true">
            <i v-for="(root, index) in roots" :key="root.id" :class="{ 'is-done': isNodeComplete(root), 'is-current': containsNode(root, currentId) && !isNodeComplete(root), 'is-later': index > currentRootIndex && !isNodeComplete(root) }"></i>
          </div>
          <nav class="live-question-nav" aria-label="面试题目">
            <button
              v-for="(root, index) in roots"
              :key="root.id"
              class="live-question-nav__item"
              :class="{ 'is-current': containsNode(root, currentId), 'is-done': isNodeComplete(root) }"
              type="button"
              :aria-current="containsNode(root, currentId) ? 'step' : undefined"
              :disabled="sequentialFlow"
              @click="selectRoot(root)"
            >
              <span class="live-question-nav__number">{{ String(index + 1).padStart(2, '0') }}</span>
              <span class="live-question-nav__copy">
                <strong>{{ categoryTitle(root.category) }}</strong>
                <small>{{ rootState(root) }}</small>
              </span>
              <svg v-if="containsNode(root, currentId)" class="live-question-nav__arrow" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
              <svg v-else-if="isNodeComplete(root)" class="live-question-nav__check" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m5 12 4 4L19 6" /></svg>
            </button>
          </nav>

          <div class="live-side-divider"></div>
          <div class="live-resume-row">
            <span>简历</span>
            <span class="live-resume-pill">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" /><path d="M14 2v6h6" /></svg>
              <span>{{ context.resumeName || '已关联简历' }}</span>
            </span>
          </div>
          <div class="live-side-divider live-side-divider--tip"></div>
          <div class="live-tip">
            <span class="live-tip__icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18h6M10 22h4M12 2a7 7 0 0 0-4 12.7V17h8v-2.3A7 7 0 0 0 12 2Z" /><path d="M12 6v4M10 8h4" /></svg>
            </span>
            <div>
              <strong>考察重点提示</strong>
              <p>先给结论，再讲依据，最后用结果收束，让面试官清楚听到你的判断。</p>
            </div>
          </div>
        </section>
      </aside>
    </main>

    <div v-if="showExitDialog" class="live-dialog-backdrop" @click.self="showExitDialog = false" @keydown.esc="showExitDialog = false">
      <section class="live-exit-dialog" role="dialog" aria-modal="true" aria-labelledby="exit-title">
        <button class="live-dialog-close" type="button" aria-label="关闭" @click="showExitDialog = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m18 6-12 12M6 6l12 12" /></svg>
        </button>
        <h2 id="exit-title">退出本场面试</h2>
        <p>已提交的回答会保留。你可以回到记录稍后继续，或现在结束并生成评估。</p>
        <div class="live-exit-dialog__actions">
          <button class="live-primary" type="button" @click="showExitDialog = false">继续面试</button>
          <button class="live-dialog-link" type="button" @click="leaveToRecords">暂时离开</button>
          <button class="live-dialog-finish" type="button" :disabled="finishing" @click="confirmFinish">结束并交卷</button>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.live-workspace {
  display: grid;
  width: 100vw;
  height: 100vh;
  height: 100dvh;
  min-height: 600px;
  grid-template-columns: minmax(0, 1fr) 300px;
  grid-template-rows: 64px minmax(0, 1fr);
  overflow: hidden;
  background:
    linear-gradient(135deg, rgb(59 130 246 / 5%) 0%, transparent 46%),
    #f8fafc;
  color: #0f172a;
  font-family: var(--ai-font-sans, "PingFang SC", "Microsoft YaHei", sans-serif);
}

.live-topbar {
  z-index: 2;
  display: flex;
  grid-column: 1 / -1;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 0 clamp(22px, 3vw, 40px);
  border-bottom: 1px solid #e2e8f0;
  background: #fff;
}

.live-brand,
.live-topbar__actions,
.live-timer,
.live-exit,
.live-question-meta,
.live-turn-status,
.live-message,
.live-resume-row,
.live-resume-pill,
.live-after-answer,
.live-after-answer__copy,
.live-after-answer__actions,
.live-voice-actions { display: flex; align-items: center; }

.live-brand { min-width: 0; gap: 12px; }
.live-brand__mark { display: grid; width: 29px; height: 29px; flex: 0 0 auto; place-items: center; border: 1px solid #2563eb; color: #2563eb; }
.live-brand__mark svg { width: 17px; height: 17px; }
.live-brand__copy { display: grid; min-width: 0; gap: 3px; }
.live-brand__copy strong { overflow: hidden; color: #0f172a; font-size: 14px; font-weight: 700; text-overflow: ellipsis; white-space: nowrap; }
.live-brand__copy span { overflow: hidden; color: #64748b; font-size: 11px; text-overflow: ellipsis; white-space: nowrap; }
.live-topbar__actions { flex: 0 0 auto; gap: 14px; }
.live-timer { gap: 7px; color: #64748b; font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 12px; font-variant-numeric: tabular-nums; }
.live-timer i { width: 6px; height: 6px; border-radius: 50%; background: #059669; box-shadow: 0 0 0 3px rgb(5 150 105 / 12%); }
.live-exit { min-height: 35px; justify-content: center; gap: 7px; padding: 0 12px; border: 1px solid #e2e8f0; border-radius: 8px; background: #fff; color: #52647c; font: inherit; font-size: 11px; font-weight: 600; cursor: pointer; transition: border-color 150ms ease, color 150ms ease, background-color 150ms ease; }
.live-exit:hover { border-color: #fca5a5; background: #fffafa; color: #c2413a; }
.live-exit svg { width: 14px; height: 14px; }

.live-layout { display: contents; min-width: 0; min-height: 0; }
.live-stage { display: flex; min-width: 0; min-height: 0; flex-direction: column; padding: 26px clamp(22px, 3vw, 40px); }
.live-question-card { display: flex; min-width: 0; min-height: 0; flex: 1; flex-direction: column; overflow: hidden; border: 1px solid #e2e8f0; border-radius: 14px; background: #f8fafc; box-shadow: 0 8px 30px rgb(15 23 42 / 3%); }
.live-question-head { display: flex; min-height: 106px; align-items: center; justify-content: space-between; gap: 18px; padding: 17px 24px 16px; border-bottom: 1px solid #e2e8f0; background: #fff; }
.live-question-head__copy { min-width: 0; }
.live-question-meta { flex-wrap: wrap; gap: 8px; }
.live-question-meta span { display: inline-flex; min-height: 22px; align-items: center; padding: 0 9px; border-radius: 5px; background: #f1f5f9; color: #64748b; font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 10px; }
.live-question-meta span + span { font-family: inherit; }
.live-question-head h1 { margin: 10px 0 0; color: #0f172a; font-size: 22px; font-weight: 720; line-height: 1.25; }
.live-turn-status { flex: 0 0 auto; gap: 7px; padding: 7px 12px; border-radius: 999px; background: #eff6ff; color: #2563eb; font-size: 10px; font-weight: 650; white-space: nowrap; }
.live-turn-status i { width: 6px; height: 6px; border-radius: 50%; background: currentColor; animation: live-status-pulse 2s ease-in-out infinite; }
.live-turn-status--busy { background: #fff6e7; color: #a96813; }
.live-turn-status--done { background: #ecfdf5; color: #15805d; }
.live-turn-status--done i { animation: none; }

.live-chat { display: flex; min-height: 0; flex: 1; flex-direction: column; gap: 26px; overflow-y: auto; padding: 30px 24px 24px; overscroll-behavior: contain; scrollbar-color: #c7d2e1 transparent; scrollbar-width: thin; }
.live-chat::-webkit-scrollbar { width: 8px; }
.live-chat::-webkit-scrollbar-thumb { border: 2px solid transparent; border-radius: 999px; background: #c7d2e1; background-clip: padding-box; }
.live-message { max-width: 70%; align-items: flex-start; gap: 10px; animation: live-message-in 360ms cubic-bezier(.2, .7, .3, 1) both; }
.live-message--candidate { align-self: flex-end; flex-direction: row-reverse; }
.live-avatar { display: grid; width: 30px; height: 30px; flex: 0 0 auto; place-items: center; border: 1px solid #bfdbfe; border-radius: 50%; background: #eff6ff; color: #2563eb; }
.live-avatar svg { width: 15px; height: 15px; }
.live-avatar--candidate { border-color: #e2e8f0; background: #f1f5f9; color: #64748b; }
.live-message__body { position: relative; display: flex; min-width: 0; flex-direction: column; }
.live-message__label { position: relative; margin: -1px 0 4px; color: #8a98aa; font-size: 10px; }
.live-message--candidate .live-message__label { align-self: flex-end; }
.live-bubble { max-width: 100%; padding: 13px 17px; border: 1px solid #e2e8f0; border-radius: 8px; background: #fff; color: #0f172a; font-size: 13px; line-height: 1.85; overflow-wrap: anywhere; white-space: pre-wrap; box-shadow: 0 1px 3px rgb(15 23 42 / 3%); }
.live-bubble--answer { border-color: #e2e8f0; background: #f1f5f9; color: #334155; box-shadow: none; }
.live-bubble--typing { display: inline-flex; min-width: 54px; align-items: center; gap: 5px; padding: 16px; }
.live-bubble--typing i { width: 5px; height: 5px; border-radius: 50%; background: #2563eb; opacity: .35; animation: live-typing 1.1s ease-in-out infinite; }
.live-bubble--typing i:nth-child(2) { animation-delay: 130ms; }
.live-bubble--typing i:nth-child(3) { animation-delay: 260ms; }
.live-inline-action { align-self: flex-start; padding: 5px 0 0; border: 0; background: transparent; color: #2563eb; font: inherit; font-size: 10px; cursor: pointer; }
.live-inline-action:hover { text-decoration: underline; text-underline-offset: 3px; }
.live-empty { margin: auto; color: #71829a; font-size: 13px; }

.live-composer { display: flex; min-height: 81px; flex: 0 0 auto; align-items: center; gap: 11px; padding: 12px 24px 14px; border-top: 1px solid #e2e8f0; background: #fff; }
.live-input-wrap { position: relative; display: flex; min-width: 0; min-height: 48px; flex: 1; align-items: center; border: 1px solid #dbe3ee; border-radius: 8px; background: #fff; box-shadow: 0 1px 3px rgb(15 23 42 / 3%); transition: border-color 150ms ease, box-shadow 150ms ease; }
.live-input-wrap:focus-within { border-color: #93c5fd; box-shadow: 0 0 0 3px rgb(37 99 235 / 12%); }
.live-input-wrap textarea { display: block; width: 100%; min-height: 46px; max-height: 112px; padding: 13px 15px; resize: vertical; border: 0; border-radius: inherit; outline: none; background: transparent; color: #0f172a; font: inherit; font-size: 12px; line-height: 1.6; }
.live-input-wrap textarea::placeholder { color: #74849a; opacity: 1; }
.live-input-wrap textarea:disabled { color: #64748b; cursor: wait; }
.live-input-wrap--voice textarea { padding-bottom: 27px; }
.live-input-note { position: absolute; right: 10px; bottom: 6px; color: #8291a5; font-size: 9px; pointer-events: none; }
.live-send { display: inline-flex; min-height: 48px; flex: 0 0 auto; align-items: center; justify-content: center; gap: 9px; padding: 0 17px; border: 0; border-radius: 8px; background: #2563eb; color: #fff; font: inherit; font-size: 11px; font-weight: 700; cursor: pointer; box-shadow: 0 3px 10px rgb(37 99 235 / 18%); transition: background-color 140ms ease, box-shadow 140ms ease, transform 140ms ease; }
.live-send:hover:not(:disabled) { background: #1d4ed8; box-shadow: 0 4px 14px rgb(29 78 216 / 24%); }
.live-send:active:not(:disabled) { transform: translateY(1px); }
.live-send:disabled { background: #94a3b8; box-shadow: none; cursor: not-allowed; }
.live-send svg { width: 14px; height: 14px; }
.live-secondary { display: inline-flex; min-height: 37px; align-items: center; justify-content: center; gap: 7px; padding: 0 12px; border: 1px solid #dbe3ee; border-radius: 7px; background: #fff; color: #52647c; font: inherit; font-size: 10px; font-weight: 600; cursor: pointer; transition: border-color 140ms ease, background-color 140ms ease, color 140ms ease; }
.live-secondary:hover:not(:disabled) { border-color: #bfdbfe; background: #f5f9ff; color: #1d4ed8; }
.live-secondary:disabled { opacity: .6; cursor: not-allowed; }
.live-text-action { padding: 5px 2px; border: 0; background: transparent; color: #71829a; font: inherit; font-size: 10px; cursor: pointer; }
.live-text-action:hover { color: #2563eb; }
.live-after-answer { width: 100%; flex-wrap: wrap; justify-content: space-between; gap: 12px 18px; }
.live-after-answer__copy { gap: 8px; color: #52647c; font-size: 11px; }
.live-after-answer__dot { width: 7px; height: 7px; border-radius: 50%; background: #059669; box-shadow: 0 0 0 3px rgb(5 150 105 / 10%); }
.live-after-answer__actions { flex-wrap: wrap; justify-content: flex-end; gap: 8px; }
.live-voice-actions { flex: 0 0 auto; flex-wrap: wrap; justify-content: flex-end; gap: 6px; }
.live-voice-error { max-width: 260px; color: #b4533e; font-size: 10px; line-height: 1.45; }
.live-voice-hint { color: #64748b; font-size: 10px; }
.live-record-button { display: inline-flex; min-height: 48px; flex: 1; align-items: center; justify-content: center; gap: 11px; padding: 0 18px; border: 1px solid #bfdbfe; border-radius: 8px; background: #eff6ff; color: #1d4ed8; font: inherit; font-size: 11px; font-weight: 650; cursor: pointer; transition: background-color 150ms ease, border-color 150ms ease, color 150ms ease; }
.live-record-button:hover { background: #e5f0ff; }
.live-record-button:disabled { opacity: .55; cursor: not-allowed; }
.live-record-button--active { border-color: #f7b7aa; background: #fff3f0; color: #bb4c37; }
.live-record-button__icon { display: grid; width: 26px; height: 26px; place-items: center; }
.live-record-button__icon svg { width: 20px; height: 20px; }
.live-record-button__stop { width: 11px; height: 11px; border-radius: 2px; background: currentColor; }
.live-wave { display: inline-flex; height: 18px; align-items: center; gap: 3px; margin-left: 3px; }
.live-wave i { width: 2px; height: 6px; border-radius: 2px; background: currentColor; animation: live-wave 800ms ease-in-out infinite alternate; }
.live-wave i:nth-child(2n) { animation-delay: 140ms; }
.live-wave i:nth-child(3n) { animation-delay: 260ms; }
.live-wave i:nth-child(4n) { animation-delay: 380ms; }

.live-side { min-width: 0; min-height: 0; padding: 26px clamp(18px, 2.5vw, 40px) 26px 0; }
.live-side-card { display: flex; height: 100%; min-height: 0; flex-direction: column; padding: 20px; overflow: hidden; border: 1px solid #e2e8f0; border-radius: 14px; background: #fff; box-shadow: 0 8px 30px rgb(15 23 42 / 3%); }
.live-side-head { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
.live-side-head h2 { margin: 0; color: #0f172a; font-size: 13px; font-weight: 650; }
.live-side-head span { color: #64748b; font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 11px; font-weight: 650; font-variant-numeric: tabular-nums; }
.live-progress { display: grid; grid-template-columns: repeat(var(--progress-count), minmax(0, 1fr)); gap: 5px; margin-top: 18px; }
.live-progress i { height: 4px; border-radius: 999px; background: #e8edf5; transition: background-color 250ms ease; }
.live-progress i.is-current { background: #93c5fd; }
.live-progress i.is-done { background: #2563eb; }
.live-question-nav { display: grid; max-height: min(48vh, 390px); flex: 0 1 auto; gap: 9px; overflow-y: auto; padding: 1px 2px 3px 0; margin-top: 21px; scrollbar-color: #cbd5e1 transparent; scrollbar-width: thin; }
.live-question-nav__item { display: flex; min-height: 62px; align-items: center; gap: 10px; padding: 10px 11px; border: 1px solid #e2e8f0; border-radius: 10px; background: #fff; color: #0f172a; text-align: left; cursor: pointer; transition: border-color 150ms ease, background-color 150ms ease, transform 150ms ease; }
.live-question-nav__item:hover { border-color: #bfdbfe; transform: translateY(-1px); }
.live-question-nav__item.is-current { border-color: #93c5fd; background: #eff6ff; }
.live-question-nav__number { display: grid; width: 24px; height: 24px; flex: 0 0 auto; place-items: center; border-radius: 7px; background: #f1f5f9; color: #64748b; font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 9px; font-weight: 700; }
.live-question-nav__item.is-current .live-question-nav__number { background: #2563eb; color: #fff; }
.live-question-nav__item.is-done .live-question-nav__number { background: #ecfdf5; color: #15805d; }
.live-question-nav__copy { display: grid; min-width: 0; flex: 1; gap: 3px; }
.live-question-nav__copy strong { overflow: hidden; color: #23344d; font-size: 11px; font-weight: 650; text-overflow: ellipsis; white-space: nowrap; }
.live-question-nav__copy small { color: #8a98aa; font-size: 9px; }
.live-question-nav__item.is-current .live-question-nav__copy small { color: #2563eb; }
.live-question-nav__arrow,.live-question-nav__check { width: 14px; height: 14px; flex: 0 0 auto; }
.live-question-nav__arrow { color: #8ca0ba; }
.live-question-nav__check { color: #15805d; }
.live-side-divider { height: 1px; flex: 0 0 auto; margin: 20px 0; background: #e2e8f0; }
.live-resume-row { min-width: 0; justify-content: space-between; gap: 10px; color: #64748b; font-size: 10px; }
.live-resume-pill { min-width: 0; max-width: 75%; gap: 6px; padding: 5px 9px; border-radius: 999px; background: #f1f5f9; color: #52647c; font-size: 9px; font-weight: 600; }
.live-resume-pill svg { width: 12px; height: 12px; flex: 0 0 auto; }
.live-resume-pill span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.live-side-divider--tip { margin: 20px 0 0; }
.live-tip { display: flex; align-items: flex-start; gap: 9px; padding: 13px 13px 14px; margin-top: auto; border-radius: 8px; background: #f8fafc; color: #64748b; }
.live-tip__icon { display: grid; width: 17px; height: 17px; flex: 0 0 auto; place-items: center; color: #2563eb; }
.live-tip__icon svg { width: 16px; height: 16px; }
.live-tip strong { display: block; margin: 1px 0 5px; color: #0f172a; font-size: 10px; font-weight: 650; }
.live-tip p { margin: 0; font-size: 10px; line-height: 1.7; }

.live-stage--loading,.live-stage--error { grid-column: 1; grid-row: 2; align-items: center; justify-content: center; }
.live-loading-card,.live-error-card { display: grid; width: min(540px, 100%); justify-items: center; gap: 13px; padding: 42px 28px; border: 1px solid #e2e8f0; border-radius: 14px; background: #fff; text-align: center; box-shadow: 0 8px 30px rgb(15 23 42 / 3%); }
.live-loading-mark { display: flex; height: 38px; align-items: center; gap: 4px; margin-bottom: 2px; }
.live-loading-mark i { width: 3px; height: 10px; border-radius: 2px; background: #2563eb; animation: live-wave 700ms ease-in-out infinite alternate; }
.live-loading-mark i:nth-child(2) { height: 21px; animation-delay: 120ms; }
.live-loading-mark i:nth-child(3) { height: 14px; animation-delay: 240ms; }
.live-loading-card strong { color: #23344d; font-size: 13px; }
.live-skeleton { width: 62%; height: 8px; border-radius: 999px; background: linear-gradient(90deg, #f1f5f9 0%, #e2e8f0 48%, #f1f5f9 100%); background-size: 220% 100%; animation: live-skeleton 1.4s ease-in-out infinite; }
.live-skeleton--wide { width: 82%; margin-top: 8px; }
.live-skeleton--short { width: 42%; }
.live-error-card { gap: 10px; }
.live-error-icon { display: grid; width: 42px; height: 42px; place-items: center; border-radius: 12px; background: #fff1ed; color: #bd503d; }
.live-error-icon svg { width: 21px; height: 21px; }
.live-error-card h1 { margin: 4px 0 0; color: #0f172a; font-size: 18px; }
.live-error-card p { max-width: 44ch; margin: 0 0 9px; color: #64748b; font-size: 12px; line-height: 1.7; }
.live-primary { min-height: 39px; padding: 0 15px; border: 0; border-radius: 7px; background: #2563eb; color: #fff; font: inherit; font-size: 11px; font-weight: 650; cursor: pointer; }
.live-primary:hover { background: #1d4ed8; }

.live-dialog-backdrop { position: fixed; z-index: 50; inset: 0; display: grid; place-items: center; padding: 20px; background: rgb(15 23 42 / 35%); animation: live-fade 130ms ease both; }
.live-exit-dialog { position: relative; width: min(420px, 100%); padding: 26px; border: 1px solid #dce4ee; border-radius: 12px; background: #fff; box-shadow: 0 18px 50px rgb(15 23 42 / 18%); animation: live-dialog-in 180ms cubic-bezier(.2, .7, .3, 1) both; }
.live-exit-dialog h2 { margin: 0; color: #0f172a; font-size: 18px; font-weight: 700; }
.live-exit-dialog p { margin: 9px 0 20px; color: #64748b; font-size: 12px; line-height: 1.7; }
.live-dialog-close { position: absolute; top: 15px; right: 15px; display: grid; width: 28px; height: 28px; place-items: center; border: 0; border-radius: 6px; background: transparent; color: #77879c; cursor: pointer; }
.live-dialog-close:hover { background: #f1f5f9; color: #334155; }
.live-dialog-close svg { width: 16px; height: 16px; }
.live-exit-dialog__actions { display: grid; grid-template-columns: 1fr 1fr; gap: 9px; }
.live-exit-dialog__actions .live-primary { grid-column: 1 / -1; }
.live-dialog-link,.live-dialog-finish { min-height: 37px; padding: 0 12px; border: 1px solid #dbe3ee; border-radius: 7px; background: #fff; color: #52647c; font: inherit; font-size: 10px; font-weight: 600; cursor: pointer; }
.live-dialog-link:hover { background: #f8fafc; color: #334155; }
.live-dialog-finish { border-color: #f2c4ba; color: #b44736; }
.live-dialog-finish:hover { background: #fff5f2; }
.live-dialog-finish:disabled { opacity: .6; cursor: wait; }

.live-workspace button:focus-visible,.live-workspace textarea:focus-visible { outline: 3px solid rgb(37 99 235 / 32%); outline-offset: 2px; }
.live-workspace ::selection { background: #dbeafe; color: #172b4d; }
.live-workspace textarea { caret-color: #2563eb; }

@keyframes live-status-pulse { 0%,100% { box-shadow: 0 0 0 0 rgb(37 99 235 / 18%); } 50% { box-shadow: 0 0 0 4px transparent; } }
@keyframes live-typing { 0%,70%,100% { opacity: .28; transform: translateY(0); } 35% { opacity: 1; transform: translateY(-3px); } }
@keyframes live-message-in { from { opacity: 0; transform: translateY(7px); } to { opacity: 1; transform: translateY(0); } }
@keyframes live-wave { from { transform: scaleY(.52); } to { transform: scaleY(1.3); } }
@keyframes live-skeleton { to { background-position: -220% 0; } }
@keyframes live-fade { from { opacity: 0; } to { opacity: 1; } }
@keyframes live-dialog-in { from { opacity: 0; transform: translateY(8px) scale(.98); } to { opacity: 1; transform: none; } }

@media (max-width: 1050px) {
  .live-workspace { grid-template-columns: minmax(0, 1fr) 270px; }
  .live-stage { padding-right: 22px; padding-left: 22px; }
  .live-side { padding-right: 22px; }
  .live-side-card { padding: 17px; }
  .live-message { max-width: 82%; }
}

@media (max-width: 850px) {
  .live-workspace { height: auto; min-height: 100dvh; grid-template-columns: minmax(0, 1fr); grid-template-rows: 64px minmax(520px, 1fr) auto; overflow: visible; }
  .live-topbar { position: sticky; top: 0; grid-column: 1; }
  .live-stage { min-height: 520px; padding: 18px; }
  .live-side { padding: 0 18px 20px; }
  .live-side-card { min-height: 260px; height: auto; }
  .live-question-nav { max-height: none; grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .live-question-nav__item { min-height: 58px; padding: 8px; }
  .live-side-divider--tip { margin-top: 16px; }
}

@media (max-width: 560px) {
  .live-topbar { min-height: 60px; gap: 9px; padding: 0 12px; }
  .live-brand { gap: 8px; }
  .live-brand__mark { width: 26px; height: 26px; }
  .live-brand__copy strong { max-width: 48vw; font-size: 11px; }
  .live-brand__copy span { max-width: 48vw; font-size: 9px; }
  .live-topbar__actions { gap: 8px; }
  .live-timer { gap: 5px; font-size: 10px; }
  .live-exit { min-height: 32px; gap: 4px; padding: 0 8px; font-size: 9px; }
  .live-stage { min-height: 500px; padding: 10px; }
  .live-question-card { border-radius: 10px; }
  .live-question-head { min-height: 92px; align-items: flex-start; padding: 14px; }
  .live-question-head h1 { font-size: 18px; }
  .live-turn-status { gap: 5px; padding: 6px 8px; font-size: 9px; }
  .live-chat { gap: 22px; padding: 22px 13px 18px; }
  .live-message { max-width: 94%; gap: 7px; }
  .live-avatar { width: 26px; height: 26px; }
  .live-bubble { padding: 11px 13px; font-size: 12px; }
  .live-composer { flex-wrap: wrap; padding: 10px 12px; }
  .live-input-wrap { flex-basis: calc(100% - 88px); }
  .live-send { min-height: 44px; padding: 0 12px; }
  .live-record-button { min-width: 100%; }
  .live-voice-actions { width: 100%; justify-content: space-between; }
  .live-after-answer { align-items: flex-start; flex-direction: column; }
  .live-after-answer__actions { width: 100%; justify-content: flex-start; }
  .live-side { padding: 0 10px 12px; }
  .live-side-card { padding: 14px; }
  .live-question-nav { gap: 5px; }
  .live-question-nav__item { align-items: flex-start; flex-direction: column; gap: 6px; }
  .live-question-nav__copy strong { white-space: normal; }
  .live-question-nav__arrow,.live-question-nav__check { display: none; }
  .live-tip { margin-top: 18px; }
}

@media (prefers-reduced-motion: reduce) {
  .live-workspace *, .live-workspace *::before, .live-workspace *::after { scroll-behavior: auto !important; animation-duration: .01ms !important; animation-iteration-count: 1 !important; transition-duration: .01ms !important; }
}
</style>
