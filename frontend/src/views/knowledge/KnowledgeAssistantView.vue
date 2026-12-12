<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { askKnowledgeDocument, pageKnowledgeDocuments } from '@/api/knowledge'
import type { KnowledgeAskSourceVO, KnowledgeDocumentVO } from '@/types/api'

type MessageState = 'loading' | 'done' | 'error'

interface AssistantMessage {
  id: number
  role: 'user' | 'assistant'
  content: string
  createdAt: number
  state?: MessageState
  sources?: KnowledgeAskSourceVO[]
  knowledgeBaseId: number | null
  knowledgeBaseName: string
  retryQuestion?: string
}

interface ChatSession {
  id: number
  title: string
  updatedAt: number
  knowledgeBaseId: number | null
  messages: AssistantMessage[]
}

interface ChatHistoryGroup {
  label: string
  sessions: ChatSession[]
}

const route = useRoute()
const documents = ref<KnowledgeDocumentVO[]>([])
const selectedDocumentId = ref<number | null>(null)
const isLoadingDocuments = ref(true)
const documentsLoadError = ref(false)
const requestedDocumentUnavailable = ref(false)
const isRequesting = ref(false)
const questionDraft = ref('')
const historySearch = ref('')
const isHistoryOpen = ref(false)
const isHistoryCollapsed = ref(readHistoryCollapsed())
const isSourcesOpen = ref(false)
const activeAnswerId = ref<number | null>(null)
const activeSourceId = ref<string | null>(null)
const threadElement = ref<HTMLElement | null>(null)
const composerElement = ref<HTMLTextAreaElement | null>(null)
let nextId = Date.now()
let composerResizeObserver: ResizeObserver | undefined

function readHistoryCollapsed(): boolean {
  try {
    return window.localStorage.getItem('ai-interview:knowledge-assistant:history-collapsed') === '1'
  } catch {
    return false
  }
}

function newId(): number {
  nextId += 1
  return nextId
}

function createSession(knowledgeBaseId: number | null = null): ChatSession {
  return {
    id: newId(),
    title: '新的对话',
    updatedAt: Date.now(),
    knowledgeBaseId,
    messages: [],
  }
}

const initialSession = createSession()
const sessions = ref<ChatSession[]>([initialSession])
const activeSessionId = ref(initialSession.id)

const activeSession = computed<ChatSession>(
  () => sessions.value.find((session) => session.id === activeSessionId.value) ?? sessions.value[0] ?? initialSession,
)
const activeMessages = computed(() => activeSession.value.messages)
const selectedDocument = computed(
  () => documents.value.find((item) => item.id === selectedDocumentId.value) ?? null,
)
const readyDocuments = computed(() => documents.value.filter((item) => item.status === 'READY'))
const hasNoReadyDocuments = computed(
  () => !isLoadingDocuments.value && !documentsLoadError.value && readyDocuments.value.length === 0,
)
const canCompose = computed(
  () => Boolean(selectedDocument.value) && !isRequesting.value && !isLoadingDocuments.value,
)
const canAsk = computed(() => canCompose.value && questionDraft.value.trim().length > 0)
const historyGroups = computed<ChatHistoryGroup[]>(() => {
  const query = historySearch.value.trim().toLocaleLowerCase()
  const groups = new Map<string, ChatSession[]>([
    ['今天', []],
    ['昨天', []],
    ['近 7 天', []],
    ['更早', []],
  ])
  const filteredSessions = [...sessions.value]
    .sort((a, b) => b.updatedAt - a.updatedAt)
    .filter((session) => {
      if (!query) return true
      const documentName = documents.value.find((document) => document.id === session.knowledgeBaseId)?.name ?? ''
      return session.title.toLocaleLowerCase().includes(query) || documentName.toLocaleLowerCase().includes(query)
    })

  for (const session of filteredSessions) {
    const date = new Date(session.updatedAt)
    const today = new Date()
    const startOfDay = (value: Date) => new Date(value.getFullYear(), value.getMonth(), value.getDate()).getTime()
    const daysAgo = Math.round((startOfDay(today) - startOfDay(date)) / 86400000)
    const label = daysAgo <= 0 ? '今天' : daysAgo === 1 ? '昨天' : daysAgo < 7 ? '近 7 天' : '更早'
    groups.get(label)?.push(session)
  }

  return [...groups].filter(([, groupedSessions]) => groupedSessions.length > 0)
    .map(([label, groupedSessions]) => ({ label, sessions: groupedSessions }))
})
const activeAnswer = computed(
  () => activeMessages.value.find((message) => message.id === activeAnswerId.value && message.role === 'assistant') ?? null,
)
const activeSources = computed(() => activeAnswer.value?.sources ?? [])
const activeSourceCount = computed(() => activeSources.value.length)

const suggestedQuestions = [
  '概括这份资料里的核心考点',
  '解释其中一个容易混淆的概念',
  '按资料整理一份复习提纲',
]

function autoResizeComposer(element: HTMLTextAreaElement | null): void {
  if (!element) return
  const maxHeight = 280
  element.style.height = 'auto'
  const nextHeight = Math.min(element.scrollHeight, maxHeight)
  element.style.height = `${nextHeight}px`
  element.style.overflowY = element.scrollHeight > maxHeight ? 'auto' : 'hidden'
}

function handleComposerInput(event: Event): void {
  autoResizeComposer(event.target as HTMLTextAreaElement)
}

function selectDocument(id: number | null): void {
  selectedDocumentId.value = id
  if (activeSession.value) activeSession.value.knowledgeBaseId = id
  requestedDocumentUnavailable.value = false
}

async function loadDocuments(): Promise<void> {
  isLoadingDocuments.value = true
  documentsLoadError.value = false
  try {
    const all: KnowledgeDocumentVO[] = []
    let pageNo = 1
    let total = Number.POSITIVE_INFINITY
    while (all.length < total) {
      const page = await pageKnowledgeDocuments({ page: pageNo, size: 50, status: 'READY' })
      total = page.total
      if (page.list.length === 0) {
        if (all.length < total) {
          throw new Error('INCOMPLETE_PAGE')
        }
        break
      }
      all.push(...page.list.filter((item) => item.status === 'READY'))
      if (all.length >= total) break
      pageNo += 1
    }
    documents.value = all

    const queryValue = route.query.knowledgeBaseId
    const requestedId = typeof queryValue === 'string' ? Number(queryValue) : NaN
    const requestedDocument = Number.isSafeInteger(requestedId)
      ? readyDocuments.value.find((item) => item.id === requestedId)
      : undefined

    if (requestedDocument) {
      selectDocument(requestedDocument.id)
    } else if (typeof queryValue === 'string' && queryValue.trim()) {
      requestedDocumentUnavailable.value = true
    }
  } catch {
    documentsLoadError.value = true
    documents.value = []
    selectedDocumentId.value = null
  } finally {
    isLoadingDocuments.value = false
  }
}

function formatTime(timestamp: number): string {
  return new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit' }).format(timestamp)
}

function formatSessionTime(timestamp: number): string {
  const date = new Date(timestamp)
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${month}/${day} ${formatTime(timestamp)}`
}

function shortenTitle(value: string): string {
  const normalized = value.replace(/\s+/g, ' ').trim()
  const characters = Array.from(normalized)
  return characters.length > 24 ? `${characters.slice(0, 24).join('')}…` : normalized || '新的对话'
}

function formatSourceLocation(source: KnowledgeAskSourceVO): string {
  if (source.pageNo !== null && source.pageNo !== undefined) return `第 ${source.pageNo} 页`
  if (source.sectionTitle?.trim()) return source.sectionTitle
  return `资料片段 ${source.chunkId}`
}

function sourceKey(source: KnowledgeAskSourceVO): string {
  return `${source.documentId}:${source.chunkId}`
}

function lastAnswerId(session: ChatSession): number | null {
  return [...session.messages]
    .reverse()
    .find((message) => message.role === 'assistant' && message.state === 'done')?.id ?? null
}

function selectSession(session: ChatSession): void {
  if (isRequesting.value) return
  activeSessionId.value = session.id
  selectedDocumentId.value = session.knowledgeBaseId
  activeAnswerId.value = lastAnswerId(session)
  activeSourceId.value = null
  isHistoryOpen.value = false
  void scrollToLatest()
}

function createNewSession(): void {
  const session = createSession(selectedDocumentId.value)
  sessions.value.unshift(session)
  activeSessionId.value = session.id
  activeAnswerId.value = null
  activeSourceId.value = null
  historySearch.value = ''
  isHistoryOpen.value = false
  questionDraft.value = ''
  void scrollToLatest()
  void nextTick(() => composerElement.value?.focus())
}

function deleteSession(sessionId: number): void {
  if (isRequesting.value) return
  const sessionIndex = sessions.value.findIndex((session) => session.id === sessionId)
  if (sessionIndex < 0) return

  const deletingActiveSession = activeSessionId.value === sessionId
  sessions.value.splice(sessionIndex, 1)
  if (!deletingActiveSession) return

  const nextSession = [...sessions.value].sort((left, right) => right.updatedAt - left.updatedAt)[0]
    ?? createSession(selectedDocumentId.value)
  if (sessions.value.length === 0) sessions.value.push(nextSession)

  activeSessionId.value = nextSession.id
  selectedDocumentId.value = nextSession.knowledgeBaseId
  activeAnswerId.value = lastAnswerId(nextSession)
  activeSourceId.value = null
  isSourcesOpen.value = false
  questionDraft.value = ''
  void scrollToLatest()
}

function clearCurrentSession(): void {
  if (!activeSession.value || isRequesting.value) return
  activeSession.value.title = '新的对话'
  activeSession.value.messages = []
  activeSession.value.updatedAt = Date.now()
  activeSession.value.knowledgeBaseId = selectedDocumentId.value
  activeAnswerId.value = null
  activeSourceId.value = null
  questionDraft.value = ''
}

function useSuggestion(question: string): void {
  questionDraft.value = question
  void nextTick(() => composerElement.value?.focus())
}

async function scrollToLatest(): Promise<void> {
  await nextTick()
  if (threadElement.value) {
    threadElement.value.scrollTo({ top: threadElement.value.scrollHeight, behavior: 'smooth' })
  }
}

async function resolveAnswer(message: AssistantMessage): Promise<void> {
  if (!message.knowledgeBaseId || !message.retryQuestion) return
  isRequesting.value = true
  message.state = 'loading'
  message.content = ''
  message.sources = []
  activeAnswerId.value = message.id
  activeSourceId.value = null
  await scrollToLatest()

  try {
    const result = await askKnowledgeDocument(message.retryQuestion, message.knowledgeBaseId)
    if (!result.answer?.trim()) throw new Error('EMPTY_ANSWER')
    message.content = result.answer
    message.sources = result.sources ?? []
    message.state = 'done'
    activeAnswerId.value = message.id
    activeSession.value.updatedAt = Date.now()
  } catch {
    message.content = '这次没有成功生成回答，可以重试本题。'
    message.state = 'error'
  } finally {
    isRequesting.value = false
    await scrollToLatest()
  }
}

async function sendQuestion(): Promise<void> {
  const question = questionDraft.value.trim()
  const document = selectedDocument.value
  const session = activeSession.value
  if (!question || !document || isRequesting.value) return

  const createdAt = Date.now()
  const userMessage: AssistantMessage = {
    id: newId(),
    role: 'user',
    content: question,
    createdAt,
    knowledgeBaseId: document.id,
    knowledgeBaseName: document.name,
  }
  const answerMessage: AssistantMessage = {
    id: newId(),
    role: 'assistant',
    content: '',
    createdAt,
    state: 'loading',
    sources: [],
    knowledgeBaseId: document.id,
    knowledgeBaseName: document.name,
    retryQuestion: question,
  }

  session.messages.push(userMessage, answerMessage)
  session.updatedAt = createdAt
  if (session.title === '新的对话') session.title = shortenTitle(question)
  questionDraft.value = ''
  await resolveAnswer(answerMessage)
}

function onComposerKeydown(event: KeyboardEvent): void {
  if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
    event.preventDefault()
    void sendQuestion()
  }
}

watch(questionDraft, async () => {
  await nextTick()
  autoResizeComposer(composerElement.value)
})

function showSourcesFor(message: AssistantMessage): void {
  activeAnswerId.value = message.id
  activeSourceId.value = null
  isSourcesOpen.value = true
}

function closeOverlays(): void {
  isHistoryOpen.value = false
  isSourcesOpen.value = false
}

function toggleHistoryCollapsed(): void {
  isHistoryCollapsed.value = !isHistoryCollapsed.value
  try {
    window.localStorage.setItem(
      'ai-interview:knowledge-assistant:history-collapsed',
      isHistoryCollapsed.value ? '1' : '0',
    )
  } catch {
    // The current view still collapses when browser storage is unavailable.
  }
}

onMounted(() => {
  void loadDocuments()
  if (composerElement.value && typeof ResizeObserver !== 'undefined') {
    composerResizeObserver = new ResizeObserver(() => autoResizeComposer(composerElement.value))
    composerResizeObserver.observe(composerElement.value.parentElement ?? composerElement.value)
  }
})

onBeforeUnmount(() => composerResizeObserver?.disconnect())
</script>

<template>
  <section class="qa-view" aria-label="问答助手">
    <header class="qa-topbar">
      <div class="qa-topbar__crumbs">
        <RouterLink to="/knowledge">知识库</RouterLink>
        <svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="m6 3 5 5-5 5" /></svg>
        <strong>问答助手</strong>
      </div>
      <div class="qa-topbar__actions">
        <button class="qa-compact-action" type="button" aria-label="打开对话历史" @click="isHistoryOpen = true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 6h16M4 12h16M4 18h11" /></svg>
          历史
        </button>
        <button class="qa-compact-action" type="button" aria-label="查看本次回答引用" @click="isSourcesOpen = true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 6h12M8 12h12M8 18h8" /><path d="M3.5 6h.01M3.5 12h.01M3.5 18h.01" /></svg>
          引用{{ activeSourceCount ? ` ${activeSourceCount}` : '' }}
        </button>
        <RouterLink class="qa-manage-link" to="/knowledge">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" /><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2Z" /></svg>
          管理资料
        </RouterLink>
      </div>
    </header>

    <button v-if="isHistoryOpen || isSourcesOpen" class="qa-backdrop" type="button" aria-label="关闭侧栏" @click="closeOverlays" />

    <div class="qa-workspace" :class="{ 'qa-workspace--history-collapsed': isHistoryCollapsed }">
      <aside id="qa-history-panel" class="qa-history" :class="{ 'qa-history--open': isHistoryOpen, 'qa-history--collapsed': isHistoryCollapsed }" aria-label="对话历史">
        <div class="qa-history__head">
          <div class="qa-history__title">
            <h2>对话历史</h2>
          </div>
          <div class="qa-history__head-actions">
            <button class="qa-new-chat" type="button" :aria-label="isHistoryCollapsed ? '新建对话' : undefined" :title="isHistoryCollapsed ? '新建对话' : undefined" :disabled="isRequesting" @click="createNewSession">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>
              <span>新建对话</span>
            </button>
            <button
              class="qa-icon-button qa-history__collapse"
              type="button"
              :aria-label="isHistoryCollapsed ? '展开对话历史' : '收起对话历史'"
              :title="isHistoryCollapsed ? '展开对话历史' : '收起对话历史'"
              :aria-expanded="!isHistoryCollapsed"
              aria-controls="qa-history-panel"
              @click="toggleHistoryCollapsed"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="m15 5-7 7 7 7" />
              </svg>
            </button>
            <button class="qa-icon-button qa-history__close" type="button" aria-label="关闭历史侧栏" @click="isHistoryOpen = false">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><path d="m6 6 12 12M18 6 6 18" /></svg>
            </button>
          </div>
        </div>

        <label class="qa-history-search">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><circle cx="10.8" cy="10.8" r="6.8" /><path d="m16 16 4.2 4.2" /></svg>
          <input v-model="historySearch" type="search" placeholder="搜索对话或资料" aria-label="搜索对话或资料" />
        </label>

        <div class="qa-history__list" role="list">
          <section v-for="group in historyGroups" :key="group.label" class="qa-history__group">
            <h3 class="qa-history__group-title">{{ group.label }}</h3>
            <div class="qa-history__group-list">
              <div
                v-for="session in group.sessions"
                :key="session.id"
                class="qa-session-row"
                role="listitem"
              >
                <button
                  class="qa-session"
                  :class="{ 'qa-session--active': session.id === activeSessionId }"
                  type="button"
                  :aria-label="`打开对话：${session.title}`"
                  :aria-pressed="session.id === activeSessionId"
                  :title="isHistoryCollapsed ? session.title : undefined"
                  :disabled="isRequesting"
                  @click="selectSession(session)"
                >
                  <span class="qa-session__mini-icon" aria-hidden="true">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" /><path d="M8 10h8M8 14h5" /></svg>
                  </span>
                  <span class="qa-session__title">{{ session.title }}</span>
                  <span class="qa-session__meta">{{ formatSessionTime(session.updatedAt) }}</span>
                </button>
                <button
                  class="qa-session-delete"
                  type="button"
                  :aria-label="`删除对话：${session.title}`"
                  :title="`删除对话：${session.title}`"
                  :disabled="isRequesting"
                  @click.stop="deleteSession(session.id)"
                >
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 7h16M10 11v6m4-6v6M5.5 7l1 13h11l1-13M9 7V4h6v3" /></svg>
                </button>
              </div>
            </div>
          </section>
          <p v-if="historyGroups.length === 0" class="qa-history__empty">没有匹配的对话。<br />试试别的关键词。</p>
        </div>

        <p class="qa-history__foot">刷新或离开此页后，对话记录会清空。</p>
      </aside>

      <main class="qa-main">
        <header class="qa-main__head">
          <div class="qa-main__title">
            <h1>问答助手</h1>
            <p>基于你选择的个人资料检索回答</p>
          </div>

          <div class="qa-document-picker">
            <label for="qa-document">本次使用资料</label>
            <div class="qa-document-picker__control">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" /><path d="M14 2v6h6M8 13h8M8 17h5" /></svg>
              <select
                id="qa-document"
                :value="selectedDocumentId ?? ''"
                :disabled="isLoadingDocuments || documentsLoadError || readyDocuments.length === 0 || isRequesting"
                @change="selectDocument(($event.target as HTMLSelectElement).value ? Number(($event.target as HTMLSelectElement).value) : null)"
              >
                <option value="" disabled>
                  {{ isLoadingDocuments ? '正在读取资料…' : readyDocuments.length ? '选择一份已就绪资料' : '没有可用的个人资料' }}
                </option>
                <option v-for="item in readyDocuments" :key="item.id" :value="item.id">
                  {{ item.name }}
                </option>
              </select>
              <svg class="qa-document-picker__chevron" viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="m3 6 5 5 5-5" /></svg>
            </div>
            <div class="qa-document-picker__meta" aria-live="polite">
              <span v-if="selectedDocument" class="qa-ready-dot" aria-hidden="true" />
              <span v-if="selectedDocument">RAG 已就绪 · {{ selectedDocument.chunkCount }} 个可检索片段</span>
              <span v-else-if="isLoadingDocuments">正在载入个人资料</span>
              <span v-else-if="documentsLoadError">资料列表暂不可用</span>
              <span v-else>请选择一份已完成解析的资料</span>
            </div>
          </div>

          <button v-if="activeMessages.length" class="qa-clear-button" type="button" :disabled="isRequesting" @click="clearCurrentSession">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 7h16M10 11v6M14 11v6M5 7l1 14h12l1-14M9 7V4h6v3" /></svg>
            清空本次对话
          </button>
        </header>

        <div v-if="documentsLoadError" class="qa-load-error" role="alert">
          <span>暂时无法读取个人资料列表。</span>
          <button type="button" @click="loadDocuments">重试</button>
        </div>
        <div v-else-if="requestedDocumentUnavailable" class="qa-load-error" role="status">
          <span>链接中的资料当前不可用，请从已就绪资料中重新选择。</span>
          <button type="button" @click="requestedDocumentUnavailable = false">知道了</button>
        </div>

        <section ref="threadElement" class="qa-thread" aria-label="问答内容" role="log" aria-live="polite" aria-relevant="additions text">
          <div v-if="activeMessages.length === 0" class="qa-welcome">
            <template v-if="isLoadingDocuments">
              <div class="qa-welcome__glyph qa-welcome__glyph--loading" aria-hidden="true">
                <svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M8 5h11l6 6v16H8z" /><path d="M19 5v6h6M12 16h9M12 20h6" /></svg>
              </div>
              <h2>正在读取你的资料</h2>
              <p>只会列出已完成解析、可以用于 RAG 问答的个人资料。</p>
            </template>
            <template v-else-if="hasNoReadyDocuments">
              <div class="qa-welcome__glyph" aria-hidden="true">
                <svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M8 5h11l6 6v16H8z" /><path d="M19 5v6h6M12 16h9M12 20h6" /></svg>
              </div>
              <h2>先准备一份个人资料</h2>
              <p>上传并完成解析后，选择资料即可围绕其中的知识点提问。</p>
              <RouterLink class="qa-welcome__link" to="/knowledge">前往知识库管理</RouterLink>
            </template>
            <template v-else-if="!selectedDocument">
              <div class="qa-welcome__glyph" aria-hidden="true">
                <svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M8 5h11l6 6v16H8z" /><path d="M19 5v6h6M12 16h9M12 20h6" /></svg>
              </div>
              <h2>选择资料，开始提问</h2>
              <p>每次问题只检索当前选中的一份资料，不会混入其他题库。</p>
            </template>
            <template v-else>
              <div class="qa-welcome__glyph" aria-hidden="true">
                <svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M6 8.5A2.5 2.5 0 0 1 8.5 6H24v20H8.5A2.5 2.5 0 0 1 6 23.5z" /><path d="M6 9h18M11 14h8M11 18h10" /></svg>
              </div>
              <h2>从资料中的一个问题开始</h2>
              <p class="qa-welcome__document">当前资料：{{ selectedDocument.name }}</p>
              <div class="qa-suggestions" aria-label="提问建议">
                <button v-for="question in suggestedQuestions" :key="question" type="button" :disabled="!canCompose" @click="useSuggestion(question)">
                  {{ question }}
                  <svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M3 8h10M8.5 3.5 13 8l-4.5 4.5" /></svg>
                </button>
              </div>
            </template>
          </div>

          <template v-for="message in activeMessages" :key="message.id">
            <article v-if="message.role === 'user'" class="qa-user-message">
              <div class="qa-user-message__body">
                <p>{{ message.content }}</p>
                <span>{{ message.knowledgeBaseName }} · {{ formatTime(message.createdAt) }}</span>
              </div>
              <span class="qa-user-message__avatar" aria-hidden="true">我</span>
            </article>

            <article v-else class="qa-answer-message" :class="{ 'qa-answer-message--arrive': message.state === 'done' }">
              <span class="qa-answer-message__mark" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3.5 14.4 9l5.6 2-5.6 2L12 18.5 9.6 13 4 11l5.6-2z" /><path d="m18.5 16 .9 2.1 2.1.9-2.1.9-.9 2.1-.9-2.1-2.1-.9 2.1-.9z" /></svg>
              </span>
              <div class="qa-answer-message__content">
                <div class="qa-answer-message__head">
                  <strong>AI 知识助手</strong>
                  <span>{{ message.knowledgeBaseName }}</span>
                  <button v-if="message.state === 'done' && message.sources?.length" type="button" @click="showSourcesFor(message)">
                    查看 {{ message.sources.length }} 条引用
                    <svg viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="m5 3 5 5-5 5" /></svg>
                  </button>
                </div>
                <div v-if="message.state === 'loading'" class="qa-answer-loading" role="status">
                  <span class="qa-answer-loading__dots" aria-hidden="true"><i /><i /><i /></span>
                  正在检索资料并组织回答
                </div>
                <template v-else>
                  <p class="qa-answer-message__text">{{ message.content }}</p>
                  <div v-if="message.state === 'error'" class="qa-answer-message__retry">
                    <span>检查网络后可重新请求。</span>
                    <button type="button" :disabled="isRequesting" @click="resolveAnswer(message)">重试</button>
                  </div>
                  <p v-else-if="!message.sources?.length" class="qa-answer-message__no-source">本次回答没有返回可核对的资料片段。</p>
                </template>
              </div>
            </article>
          </template>
        </section>

        <form class="qa-composer" @submit.prevent="sendQuestion">
          <div class="qa-input-wrap">
            <textarea
              ref="composerElement"
              v-model="questionDraft"
              :disabled="!canCompose"
              :maxlength="500"
              rows="1"
              placeholder="围绕当前资料提一个具体问题…"
              aria-label="输入你想了解的问题"
              @input="handleComposerInput"
              @keydown="onComposerKeydown"
            />
            <div class="qa-composer__footer">
              <div class="qa-composer__hint">
                <span class="qa-composer__source-state" :class="{ 'qa-composer__source-state--ready': selectedDocument }">
                  <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 3h10v10H3zM5.5 6h5M5.5 8.5h5M5.5 11h3" /></svg>
                  {{ selectedDocument ? `仅检索「${selectedDocument.name}」` : '先选择一份已就绪资料' }}
                </span>
                <span class="qa-composer__shortcut"><kbd>Ctrl</kbd><span>+</span><kbd>Enter</kbd> 发送</span>
              </div>
              <span class="qa-composer__count" :class="{ 'qa-composer__count--near': questionDraft.length > 440 }">{{ questionDraft.length }}/500</span>
            </div>
          </div>
          <button class="qa-send-button" type="submit" :disabled="!canAsk">
            <span>{{ isRequesting ? '回答中…' : '提问' }}</span>
            <svg v-if="!isRequesting" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h13M12 5l7 7-7 7" /></svg>
            <span v-else class="qa-send-button__spinner" aria-hidden="true" />
          </button>
        </form>
        <p class="qa-main__disclosure">每次提问都会单独检索所选资料；上一轮问答不会作为模型上下文。</p>
      </main>

      <aside class="qa-sources" :class="{ 'qa-sources--open': isSourcesOpen }" aria-label="回答引用">
        <div class="qa-sources__head">
          <div>
            <h2>回答引用</h2>
            <p v-if="activeAnswer">对应：{{ activeAnswer.knowledgeBaseName }}</p>
            <p v-else>回答引用的原始资料片段</p>
          </div>
          <div class="qa-sources__head-actions">
            <span v-if="activeAnswer">{{ activeSourceCount }} 条</span>
            <button class="qa-icon-button qa-sources__close" type="button" aria-label="关闭引用侧栏" @click="isSourcesOpen = false">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><path d="m6 6 12 12M18 6 6 18" /></svg>
            </button>
          </div>
        </div>

        <div v-if="activeSources.length" class="qa-sources__list">
          <article
            v-for="(source, index) in activeSources"
            :key="sourceKey(source)"
            class="qa-source"
            :class="{ 'qa-source--active': activeSourceId === sourceKey(source) }"
            role="button"
            :aria-pressed="activeSourceId === sourceKey(source)"
            tabindex="0"
            @click="activeSourceId = sourceKey(source)"
            @keydown.enter="activeSourceId = sourceKey(source)"
            @keydown.space.prevent="activeSourceId = sourceKey(source)"
          >
            <div class="qa-source__meta">
              <span>引用 {{ String(index + 1).padStart(2, '0') }}</span>
              <span>{{ formatSourceLocation(source) }}</span>
            </div>
            <h3>{{ source.fileName }}</h3>
            <p v-if="source.sectionTitle && source.pageNo !== null">{{ source.sectionTitle }}</p>
            <blockquote>{{ source.excerpt }}</blockquote>
          </article>
        </div>
        <div v-else class="qa-sources__empty">
          <svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M7 5h12l6 6v16H7z" /><path d="M19 5v6h6M11 16h10M11 20h7" /></svg>
          <h3>{{ activeAnswer ? '本次回答没有可展示的引用' : '引用会显示在这里' }}</h3>
          <p>{{ activeAnswer ? 'AI 只会展示服务端返回并校验过的来源。' : '发送问题后，这里会列出回答实际引用的文件、位置和片段。' }}</p>
        </div>

        <p class="qa-sources__note">来源仅展示本次检索实际命中的资料片段，不代表整份文件内容。</p>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.qa-view {
  --qa-ink: #0f172a;
  --qa-muted: #64748b;
  --qa-dim: #94a3b8;
  --qa-line: #e2e8f0;
  --qa-wash: #f8fafc;
  --qa-panel: #ffffff;
  --qa-blue: #2563eb;
  --qa-blue-deep: #1d4ed8;
  --qa-blue-soft: #eff6ff;
  --qa-blue-line: #bfdbfe;
  display: grid;
  grid-template-rows: 62px minmax(0, 1fr);
  width: 100%;
  height: 100dvh;
  min-height: 640px;
  overflow: hidden;
  color: var(--qa-ink);
  background: var(--qa-wash);
  font-family: var(--ai-font-sans);
}

.qa-topbar {
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  padding: 0 26px;
  border-bottom: 1px solid var(--qa-line);
  background: var(--qa-panel);
}

.qa-topbar__crumbs,
.qa-topbar__actions,
.qa-manage-link,
.qa-compact-action {
  display: flex;
  align-items: center;
}

.qa-topbar__crumbs {
  gap: 10px;
  min-width: 0;
  color: var(--qa-muted);
  font-size: 13px;
}

.qa-topbar__crumbs a {
  color: inherit;
  text-decoration: none;
  transition: color 160ms ease;
}

.qa-topbar__crumbs a:hover {
  color: var(--qa-blue-deep);
}

.qa-topbar__crumbs svg {
  width: 14px;
  height: 14px;
  stroke: currentColor;
  stroke-width: 1.4;
}

.qa-topbar__crumbs strong {
  overflow: hidden;
  color: var(--qa-ink);
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.qa-topbar__actions {
  gap: 9px;
}

.qa-compact-action {
  display: none;
  gap: 6px;
  border: 0;
  background: transparent;
  color: var(--qa-muted);
  cursor: pointer;
}

.qa-compact-action svg {
  width: 16px;
  height: 16px;
}

.qa-manage-link {
  gap: 8px;
  min-height: 36px;
  padding: 0 12px;
  border: 1px solid var(--qa-line);
  border-radius: 8px;
  color: #334155;
  font-size: 12px;
  font-weight: 600;
  text-decoration: none;
  transition: background-color 160ms ease, border-color 160ms ease, color 160ms ease;
}

.qa-manage-link svg {
  width: 15px;
  height: 15px;
}

.qa-manage-link:hover {
  border-color: #bfdbfe;
  background: #f8fbff;
  color: var(--qa-blue-deep);
}

.qa-workspace {
  display: grid;
  grid-template-columns: 222px minmax(420px, 1fr) 304px;
  min-width: 0;
  min-height: 0;
  transition: grid-template-columns 260ms cubic-bezier(0.22, 0.61, 0.36, 1);
}

.qa-workspace--history-collapsed {
  grid-template-columns: 56px minmax(420px, 1fr) 304px;
}

.qa-history {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  padding: 22px 14px 16px;
  border-right: 1px solid var(--qa-line);
  background: #f1f5f9;
  transition: padding 220ms ease;
}

.qa-history__head,
.qa-sources__head,
.qa-sources__head-actions {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}

.qa-history__head {
  align-items: center;
  padding: 0 2px 14px;
}

.qa-history__head-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.qa-history__title {
  min-width: 0;
  max-width: 180px;
  overflow: hidden;
  opacity: 1;
  transition: max-width 220ms ease, opacity 140ms ease;
}

.qa-history__head h2,
.qa-sources__head h2 {
  margin: 0;
  font-size: 13px;
  font-weight: 700;
  line-height: 1.4;
}

.qa-history__head p,
.qa-sources__head p {
  margin: 4px 0 0;
  color: var(--qa-muted);
  font-size: 11px;
  line-height: 1.5;
}

.qa-icon-button {
  display: inline-grid;
  width: 24px;
  height: 24px;
  flex: 0 0 auto;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--qa-muted);
  cursor: pointer;
  transition: background-color 160ms ease, border-color 160ms ease, color 160ms ease;
}

.qa-icon-button:hover {
  border-color: var(--qa-line);
  background: #fff;
  color: var(--qa-ink);
}

.qa-icon-button svg {
  width: 15px;
  height: 15px;
}

.qa-history__close,
.qa-sources__close {
  display: none;
}

.qa-history__collapse {
  display: inline-grid;
  color: var(--qa-dim);
}

.qa-history__collapse:hover {
  border-color: transparent;
  background: #e8edf5;
  color: var(--qa-blue);
}

.qa-icon-button:focus-visible,
.qa-session-delete:focus-visible {
  outline: 2px solid #60a5fa;
  outline-offset: 2px;
}

.qa-history__collapse svg {
  transition: transform 220ms cubic-bezier(0.22, 0.61, 0.36, 1);
}

.qa-history__collapse[aria-expanded="false"] svg {
  transform: rotate(180deg);
}

.qa-new-chat {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 26px;
  flex: 0 0 auto;
  padding: 0 9px;
  border: 1px solid var(--qa-line);
  border-radius: 6px;
  background: #fff;
  color: var(--qa-blue);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 150ms ease, border-color 150ms ease, color 150ms ease;
}

.qa-new-chat:hover:not(:disabled) {
  border-color: #93c5fd;
  background: #fafcff;
}

.qa-new-chat:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.qa-new-chat svg {
  width: 12px;
  height: 12px;
}

.qa-new-chat span {
  max-width: 120px;
  overflow: hidden;
  white-space: nowrap;
  transition: max-width 220ms ease, opacity 140ms ease;
}

.qa-history-search {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 29px;
  flex: 0 0 auto;
  margin: 0 14px 12px;
  padding: 0 9px;
  border: 1px solid #dbe3ed;
  border-radius: 7px;
  background: var(--qa-wash);
  color: var(--qa-dim);
  transition: background-color 150ms ease, border-color 150ms ease, opacity 150ms ease;
}

.qa-history-search:focus-within {
  border-color: #93c5fd;
  background: #fff;
}

.qa-history-search svg {
  width: 13px;
  height: 13px;
  flex: 0 0 auto;
}

.qa-history-search input {
  width: 100%;
  min-width: 0;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--qa-ink);
  font-size: 11px;
}

.qa-history-search input::placeholder {
  color: #7b8797;
}

.qa-history-search input::-webkit-search-cancel-button {
  cursor: pointer;
}

.qa-history__list {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 0;
  min-height: 0;
  margin-top: 0;
  overflow-y: auto;
  scrollbar-color: #cbd5e1 transparent;
  scrollbar-width: thin;
}

.qa-history__group {
  flex: 0 0 auto;
}

.qa-history__group-title {
  margin: 10px 6px 4px;
  color: var(--qa-dim);
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.05em;
}

.qa-history__group-list {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.qa-session-row {
  display: flex;
  align-items: center;
  gap: 2px;
  width: 100%;
  min-width: 0;
}

.qa-session {
  position: relative;
  display: grid;
  flex: 1 1 auto;
  gap: 3px;
  width: auto;
  min-width: 0;
  padding: 9px 11px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: #334155;
  text-align: left;
  cursor: pointer;
  transition: width 220ms ease, background-color 160ms ease, border-color 160ms ease, color 160ms ease;
}

.qa-session__mini-icon {
  display: none;
}

.qa-session__mini-icon svg {
  width: 16px;
  height: 16px;
}

.qa-session:hover:not(:disabled) {
  background: rgb(255 255 255 / 75%);
}

.qa-session--active {
  border-color: #c7d8f5;
  background: rgb(37 99 235 / 10%);
  color: var(--qa-blue);
}

.qa-session--active::before {
  position: absolute;
  top: 9px;
  bottom: 9px;
  left: 0;
  width: 2px;
  border-radius: 2px;
  background: var(--qa-blue);
  content: '';
}

.qa-session:disabled {
  cursor: wait;
}

.qa-session-delete {
  display: grid;
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--qa-muted);
  cursor: pointer;
  transition: background-color 150ms ease, border-color 150ms ease, color 150ms ease, opacity 150ms ease;
}

.qa-session-delete svg {
  width: 14px;
  height: 14px;
}

.qa-session-row:hover .qa-session-delete,
.qa-session-row:focus-within .qa-session-delete {
  border-color: var(--qa-line);
  background: #fff;
  color: #526176;
}

.qa-session-delete:hover:not(:disabled) {
  border-color: #e8c8c3;
  background: #fff6f5;
  color: #a94639;
}

.qa-session-delete:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.qa-session__title {
  overflow: hidden;
  color: var(--qa-ink);
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.5;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: max-width 220ms ease, opacity 140ms ease;
}

.qa-session__meta {
  color: var(--qa-dim);
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 9.5px;
  transition: max-height 200ms ease, opacity 140ms ease;
}

.qa-history__empty {
  margin: 0;
  padding: 18px 10px;
  color: var(--qa-muted);
  text-align: center;
  font-size: 11px;
  line-height: 1.6;
}

.qa-history__foot {
  margin: 14px 4px 0;
  padding-top: 12px;
  border-top: 1px solid #dce3ec;
  color: #718096;
  font-size: 10px;
  line-height: 1.6;
  transition: width 200ms ease, max-height 200ms ease, opacity 140ms ease, margin 200ms ease, padding 200ms ease;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) {
  align-items: stretch;
  padding: 0;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__head {
  flex-direction: column;
  gap: 8px;
  padding: 20px 0 12px;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__title {
  display: none;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__head-actions {
  flex-direction: column;
  gap: 6px;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history-search,
.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__foot {
  width: 0;
  max-height: 0;
  min-height: 0;
  height: 0;
  margin: 0;
  padding: 0;
  overflow: hidden;
  border-width: 0;
  opacity: 0;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-new-chat {
  width: 30px;
  height: 30px;
  padding: 0;
  border-radius: 6px;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-new-chat span {
  display: none;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__list {
  align-items: center;
  padding: 0 8px 18px;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__group-title {
  display: none;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session {
  display: grid;
  width: 38px;
  height: 38px;
  flex: 0 0 38px;
  place-items: center;
  padding: 0;
  border-color: transparent;
  border-radius: 9px;
  background: transparent;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session-row {
  width: 38px;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session:hover:not(:disabled) {
  background: #f1f5f9;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session--active {
  border-color: #93c5fd;
  background: rgb(37 99 235 / 10%);
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session--active::before {
  display: none;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session-delete {
  display: none;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session__mini-icon {
  display: inline-flex;
  width: 16px;
  height: 16px;
  flex: 0 0 auto;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session__mini-icon svg {
  display: none;
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session__mini-icon::after {
  width: 16px;
  height: 16px;
  border-radius: 5px;
  background: #e2e8f0;
  content: '';
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session--active .qa-session__mini-icon::after {
  background: var(--qa-blue);
}

.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session__title,
.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-session__meta,
.qa-workspace--history-collapsed .qa-history:not(.qa-history--open) .qa-history__empty {
  display: none;
}

.qa-main {
  display: grid;
  grid-template-rows: max-content max-content minmax(0, 1fr) max-content max-content;
  min-width: 0;
  min-height: 0;
  padding: 0 30px 12px;
  background: var(--qa-wash);
}

.qa-main__head {
  display: grid;
  grid-template-columns: minmax(150px, 1fr) minmax(230px, 420px) auto;
  align-items: center;
  gap: 20px;
  min-height: 96px;
  border-bottom: 1px solid var(--qa-line);
}

.qa-main__title h1 {
  margin: 0;
  font-size: 22px;
  font-weight: 720;
  letter-spacing: -0.025em;
  line-height: 1.25;
}

.qa-main__title p {
  margin: 5px 0 0;
  color: var(--qa-muted);
  font-size: 12px;
}

.qa-document-picker {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.qa-document-picker > label {
  color: #475569;
  font-size: 10px;
  font-weight: 650;
}

.qa-document-picker__control {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  height: 36px;
  padding: 0 10px;
  border: 1px solid #d5deea;
  border-radius: 8px;
  background: #fff;
  color: #475569;
  transition: border-color 160ms ease, box-shadow 160ms ease;
}

.qa-document-picker__control:focus-within {
  border-color: #93c5fd;
  box-shadow: 0 0 0 3px rgb(37 99 235 / 10%);
}

.qa-document-picker__control > svg:first-child {
  width: 16px;
  height: 16px;
  flex: 0 0 auto;
  color: var(--qa-blue);
}

.qa-document-picker select {
  width: 100%;
  min-width: 0;
  height: 100%;
  padding-right: 18px;
  appearance: none;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--qa-ink);
  font-size: 12px;
  text-overflow: ellipsis;
  cursor: pointer;
}

.qa-document-picker select:disabled {
  color: #64748b;
  cursor: not-allowed;
}

.qa-document-picker__chevron {
  position: absolute;
  right: 9px;
  width: 13px;
  height: 13px;
  pointer-events: none;
}

.qa-document-picker__chevron path {
  stroke: #64748b;
  stroke-width: 1.5;
}

.qa-document-picker__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  min-height: 13px;
  overflow: hidden;
  color: #64748b;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.qa-ready-dot {
  width: 6px;
  height: 6px;
  flex: 0 0 auto;
  border-radius: 50%;
  background: #15803d;
}

.qa-clear-button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 0 7px 8px;
  border: 0;
  background: transparent;
  color: #64748b;
  font-size: 11px;
  cursor: pointer;
  white-space: nowrap;
}

.qa-clear-button:hover:not(:disabled) {
  color: #b91c1c;
}

.qa-clear-button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.qa-clear-button svg {
  width: 14px;
  height: 14px;
}

.qa-load-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
  padding: 9px 12px;
  border: 1px solid #fecaca;
  border-radius: 8px;
  background: #fff7f7;
  color: #991b1b;
  font-size: 11px;
}

.qa-load-error button {
  border: 0;
  background: transparent;
  color: #1d4ed8;
  font-size: 11px;
  font-weight: 650;
  cursor: pointer;
}

.qa-thread {
  display: flex;
  flex-direction: column;
  gap: 25px;
  min-height: 0;
  padding: 22px 2px 20px;
  overflow: auto;
  scrollbar-color: #cbd5e1 transparent;
  scrollbar-width: thin;
  scroll-behavior: smooth;
}

.qa-welcome {
  display: flex;
  flex: 1;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 300px;
  padding: 32px 14px;
  text-align: center;
}

.qa-welcome__glyph {
  display: grid;
  width: 54px;
  height: 54px;
  place-items: center;
  border: 1px solid #d6e3f4;
  border-radius: 15px;
  background: #fff;
  color: var(--qa-blue);
}

.qa-welcome__glyph svg {
  width: 28px;
  height: 28px;
}

.qa-welcome__glyph--loading svg {
  animation: qa-page-turn 1.6s ease-in-out infinite;
  transform-origin: 50% 50%;
}

.qa-welcome h2 {
  margin: 16px 0 0;
  font-size: 17px;
  font-weight: 700;
  line-height: 1.4;
}

.qa-welcome > p {
  max-width: 440px;
  margin: 7px 0 0;
  color: #64748b;
  font-size: 12px;
  line-height: 1.75;
}

.qa-welcome__document {
  color: #334155 !important;
  font-weight: 600;
}

.qa-welcome__link {
  display: inline-flex;
  align-items: center;
  min-height: 36px;
  margin-top: 18px;
  padding: 0 13px;
  border: 1px solid var(--qa-blue);
  border-radius: 8px;
  background: var(--qa-blue);
  color: #fff;
  font-size: 12px;
  font-weight: 650;
  text-decoration: none;
  transition: background-color 160ms ease, transform 160ms ease;
}

.qa-welcome__link:hover {
  transform: translateY(-1px);
  background: var(--qa-blue-deep);
}

.qa-suggestions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  max-width: 640px;
  margin-top: 22px;
}

.qa-suggestions button {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 34px;
  padding: 0 11px;
  border: 1px solid #dce4ef;
  border-radius: 8px;
  background: #fff;
  color: #475569;
  font-size: 11px;
  cursor: pointer;
  transition: border-color 160ms ease, background-color 160ms ease, color 160ms ease;
}

.qa-suggestions button:hover:not(:disabled) {
  border-color: #bfdbfe;
  background: #f3f8ff;
  color: #1d4ed8;
}

.qa-suggestions button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.qa-suggestions svg,
.qa-answer-message__head button svg {
  width: 13px;
  height: 13px;
  stroke: currentColor;
  stroke-width: 1.4;
}

.qa-user-message {
  display: flex;
  align-items: flex-start;
  justify-content: flex-end;
  gap: 10px;
  animation: qa-message-in 360ms cubic-bezier(0.16, 1, 0.3, 1) both;
}

.qa-user-message__body {
  max-width: min(76%, 650px);
  padding: 12px 15px 9px;
  border: 1px solid #dbeafe;
  border-radius: 12px 3px 12px 12px;
  background: #eef5ff;
}

.qa-user-message__body p {
  margin: 0;
  color: #172554;
  font-size: 13px;
  line-height: 1.75;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.qa-user-message__body span {
  display: block;
  margin-top: 7px;
  color: #64748b;
  font-size: 10px;
  text-align: right;
}

.qa-user-message__avatar {
  display: grid;
  width: 27px;
  height: 27px;
  flex: 0 0 auto;
  place-items: center;
  border: 1px solid #dce4ef;
  border-radius: 50%;
  background: #fff;
  color: #475569;
  font-size: 10px;
  font-weight: 650;
}

.qa-answer-message {
  display: grid;
  grid-template-columns: 30px minmax(0, 1fr);
  align-items: start;
  gap: 10px;
  padding-right: 2px;
}

.qa-answer-message--arrive {
  animation: qa-answer-in 520ms cubic-bezier(0.16, 1, 0.3, 1) both;
}

.qa-answer-message__mark {
  display: grid;
  width: 27px;
  height: 27px;
  place-items: center;
  border: 1px solid #bfdbfe;
  border-radius: 9px;
  background: #eff6ff;
  color: var(--qa-blue);
}

.qa-answer-message__mark svg {
  width: 17px;
  height: 17px;
}

.qa-answer-message__content {
  min-width: 0;
  padding-top: 1px;
}

.qa-answer-message__head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px 10px;
  min-height: 24px;
}

.qa-answer-message__head strong {
  color: #1e293b;
  font-size: 12px;
  font-weight: 700;
}

.qa-answer-message__head > span {
  overflow: hidden;
  max-width: min(48%, 300px);
  color: #64748b;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.qa-answer-message__head button {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  padding: 3px 0 3px 6px;
  border: 0;
  background: transparent;
  color: var(--qa-blue-deep);
  font-size: 10px;
  font-weight: 650;
  cursor: pointer;
}

.qa-answer-message__text {
  max-width: 72ch;
  margin: 8px 0 0;
  color: #1e293b;
  font-size: 13px;
  line-height: 1.9;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.qa-answer-message__no-source {
  margin: 10px 0 0;
  color: #64748b;
  font-size: 10px;
}

.qa-answer-message__retry {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
  color: #991b1b;
  font-size: 11px;
}

.qa-answer-message__retry button {
  padding: 4px 9px;
  border: 1px solid #fecaca;
  border-radius: 6px;
  background: #fff;
  color: #991b1b;
  font-size: 11px;
  cursor: pointer;
}

.qa-answer-message__retry button:hover:not(:disabled) {
  background: #fef2f2;
}

.qa-answer-message__retry button:disabled {
  opacity: 0.55;
  cursor: wait;
}

.qa-answer-loading {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-top: 10px;
  color: #64748b;
  font-size: 11px;
}

.qa-answer-loading__dots {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.qa-answer-loading__dots i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #3b82f6;
  animation: qa-dot 1.05s ease-in-out infinite;
}

.qa-answer-loading__dots i:nth-child(2) {
  animation-delay: 120ms;
}

.qa-answer-loading__dots i:nth-child(3) {
  animation-delay: 240ms;
}

.qa-composer {
  display: flex;
  align-items: flex-end;
  align-self: end;
  gap: 11px;
  min-width: 0;
  padding: 10px 0 14px;
}

.qa-input-wrap {
  position: relative;
  display: flex;
  min-width: 0;
  height: auto;
  flex: 1;
  flex-direction: column;
  border: 1px solid #dbe3ee;
  border-radius: 8px;
  background: #fff;
  box-shadow: 0 1px 3px rgb(15 23 42 / 3%);
  transition: border-color 150ms ease, box-shadow 150ms ease;
}

.qa-input-wrap:focus-within {
  border-color: #a8c7f5;
  box-shadow: 0 0 0 3px rgb(37 99 235 / 10%);
}

.qa-composer textarea {
  display: block;
  width: 100%;
  min-height: 46px;
  height: auto;
  max-height: 280px;
  overflow: hidden;
  padding: 13px 15px;
  resize: none;
  border: 0;
  border-radius: inherit;
  outline: 0;
  background: transparent;
  color: var(--qa-ink);
  font: inherit;
  font-size: 14px;
  line-height: 1.7;
}

.qa-composer textarea::placeholder {
  color: #78869a;
}

.qa-composer textarea:disabled {
  cursor: not-allowed;
}

.qa-composer__footer,
.qa-composer__hint,
.qa-composer__actions,
.qa-composer__source-state {
  display: flex;
  align-items: center;
}

.qa-composer__footer {
  justify-content: space-between;
  gap: 12px;
  min-height: 40px;
  padding: 7px 12px 8px;
  border-top: 1px solid #edf1f6;
}

.qa-composer__hint {
  flex-wrap: wrap;
  gap: 8px 14px;
  min-width: 0;
  color: #64748b;
  font-size: 10px;
}

.qa-composer__source-state {
  gap: 5px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.qa-composer__source-state svg {
  width: 14px;
  height: 14px;
  flex: 0 0 auto;
}

.qa-composer__source-state--ready {
  color: #475569;
}

.qa-composer__shortcut {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: #64748b;
  white-space: nowrap;
}

.qa-composer kbd {
  min-width: 18px;
  padding: 1px 4px;
  border: 1px solid #dce3ec;
  border-radius: 4px;
  background: #f8fafc;
  color: #475569;
  font-family: inherit;
  font-size: 9px;
  line-height: 1.4;
  text-align: center;
}

.qa-composer__count {
  flex: 0 0 auto;
  color: #7b8797;
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

.qa-composer__count--near {
  color: #b45309;
}

.qa-send-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-width: 79px;
  min-height: 48px;
  padding: 0 17px;
  border: 1px solid var(--qa-blue);
  border-radius: 8px;
  background: var(--qa-blue);
  color: #fff;
  font-size: 11px;
  font-weight: 650;
  cursor: pointer;
  transition: background-color 160ms ease, border-color 160ms ease, transform 160ms ease;
}

.qa-send-button:hover:not(:disabled) {
  transform: translateY(-1px);
  border-color: var(--qa-blue-deep);
  background: var(--qa-blue-deep);
}

.qa-send-button:disabled {
  border-color: #a8b6c9;
  background: #a8b6c9;
  cursor: not-allowed;
}

.qa-send-button svg {
  width: 15px;
  height: 15px;
}

.qa-send-button__spinner {
  width: 13px;
  height: 13px;
  border: 2px solid rgb(255 255 255 / 40%);
  border-top-color: #fff;
  border-radius: 50%;
  animation: qa-spin 700ms linear infinite;
}

.qa-main__disclosure {
  margin: 7px 0 0;
  color: #718096;
  font-size: 10px;
  line-height: 1.5;
  text-align: center;
}

.qa-sources {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  padding: 22px 15px 16px;
  border-left: 1px solid var(--qa-line);
  background: #fff;
}

.qa-sources__head {
  align-items: flex-start;
  gap: 8px;
  padding: 0 1px 15px;
  border-bottom: 1px solid #edf1f6;
}

.qa-sources__head-actions {
  align-items: center;
  gap: 6px;
  color: #64748b;
  font-size: 10px;
  white-space: nowrap;
}

.qa-sources__list {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  padding-top: 14px;
  overflow-y: auto;
  scrollbar-color: #cbd5e1 transparent;
  scrollbar-width: thin;
}

.qa-source {
  padding: 12px 11px 11px;
  border: 1px solid #dce3ec;
  border-radius: 9px;
  background: #fff;
  cursor: pointer;
  outline: none;
  transition: border-color 180ms ease, background-color 180ms ease, box-shadow 180ms ease;
}

.qa-source:hover,
.qa-source:focus-visible {
  border-color: #93c5fd;
}

.qa-source--active {
  border-color: #60a5fa;
  background: #f8fbff;
  box-shadow: 0 3px 12px rgb(37 99 235 / 9%);
}

.qa-source__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: #64748b;
  font-size: 9px;
}

.qa-source__meta span:first-child {
  color: var(--qa-blue-deep);
  font-weight: 700;
}

.qa-source h3 {
  margin: 9px 0 0;
  overflow-wrap: anywhere;
  color: #1e293b;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.5;
}

.qa-source > p {
  margin: 4px 0 0;
  color: #64748b;
  font-size: 10px;
  line-height: 1.5;
}

.qa-source blockquote {
  margin: 9px 0 0;
  padding: 0;
  color: #475569;
  font-size: 10px;
  line-height: 1.7;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.qa-sources__empty {
  display: flex;
  flex: 1;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 220px;
  padding: 20px 12px;
  text-align: center;
}

.qa-sources__empty svg {
  width: 34px;
  height: 34px;
  color: #94a3b8;
}

.qa-sources__empty h3 {
  margin: 12px 0 0;
  color: #334155;
  font-size: 12px;
  font-weight: 650;
}

.qa-sources__empty p {
  max-width: 230px;
  margin: 5px 0 0;
  color: #718096;
  font-size: 10px;
  line-height: 1.7;
}

.qa-sources__note {
  margin: 12px 0 0;
  padding: 10px 10px 0;
  border-top: 1px solid #edf1f6;
  color: #718096;
  font-size: 10px;
  line-height: 1.65;
}

.qa-backdrop {
  display: none;
}

.qa-view :is(button, a, select, input):focus-visible {
  outline: 2px solid #2563eb;
  outline-offset: 2px;
}

.qa-composer textarea:focus-visible {
  outline: none;
}

@keyframes qa-message-in {
  from { opacity: 0; transform: translateY(7px); }
  to { opacity: 1; transform: translateY(0); }
}

@keyframes qa-answer-in {
  from { opacity: 0; transform: translateY(8px); filter: blur(2px); }
  to { opacity: 1; transform: translateY(0); filter: blur(0); }
}

@keyframes qa-dot {
  0%, 70%, 100% { opacity: 0.35; transform: translateY(0); }
  35% { opacity: 1; transform: translateY(-4px); }
}

@keyframes qa-spin {
  to { transform: rotate(360deg); }
}

@keyframes qa-page-turn {
  0%, 100% { transform: translateX(0) rotate(0); }
  45% { transform: translateX(1px) rotate(3deg); }
}

@media (max-width: 1440px) {
  .qa-workspace {
    grid-template-columns: 205px minmax(400px, 1fr) 278px;
  }

  .qa-workspace.qa-workspace--history-collapsed {
    grid-template-columns: 56px minmax(400px, 1fr) 278px;
  }

  .qa-main {
    padding-right: 22px;
    padding-left: 22px;
  }

  .qa-main__head {
    grid-template-columns: minmax(135px, 1fr) minmax(220px, 360px) auto;
    gap: 14px;
  }
}

@media (max-width: 1180px) {
  .qa-workspace {
    grid-template-columns: 205px minmax(0, 1fr);
  }

  .qa-workspace.qa-workspace--history-collapsed {
    grid-template-columns: 56px minmax(0, 1fr);
  }

  .qa-sources {
    display: none;
  }

  .qa-sources--open {
    position: fixed;
    z-index: 31;
    top: 76px;
    right: 14px;
    bottom: 14px;
    display: flex;
    width: min(360px, calc(100vw - 28px));
    border: 1px solid #d8e0eb;
    border-radius: 12px;
    box-shadow: 0 18px 48px rgb(15 23 42 / 18%);
  }

  .qa-sources__close,
  .qa-compact-action {
    display: inline-grid;
  }

  .qa-compact-action {
    display: inline-flex;
  }

  .qa-backdrop {
    position: fixed;
    z-index: 30;
    inset: 62px 0 0;
    display: block;
    border: 0;
    background: rgb(15 23 42 / 28%);
  }
}

@media (max-width: 900px) {
  .qa-view {
    height: auto;
    min-height: max(680px, 100dvh);
    overflow: visible;
  }

  .qa-workspace {
    position: relative;
    grid-template-columns: minmax(0, 1fr);
    min-height: calc(100dvh - 62px);
  }

  .qa-workspace.qa-workspace--history-collapsed {
    grid-template-columns: minmax(0, 1fr);
  }

  .qa-history {
    display: none;
  }

  .qa-history--open {
    position: fixed;
    z-index: 31;
    top: 76px;
    bottom: 14px;
    left: 14px;
    display: flex;
    width: min(286px, calc(100vw - 28px));
    border: 1px solid #d8e0eb;
    border-radius: 12px;
    box-shadow: 0 18px 48px rgb(15 23 42 / 18%);
  }

  .qa-history__close {
    display: inline-grid;
  }

  .qa-history__collapse {
    display: none;
  }

  .qa-main {
    min-height: calc(100dvh - 62px);
    padding-right: 20px;
    padding-left: 20px;
  }

  .qa-main__head {
    grid-template-columns: minmax(0, 1fr) minmax(220px, 1fr);
    padding: 12px 0;
  }

  .qa-clear-button {
    grid-column: 1 / -1;
    justify-self: end;
    padding-top: 0;
  }

  .qa-compact-action {
    min-height: 34px;
    padding: 0 7px;
    font-size: 11px;
  }
}

@media (max-width: 600px) {
  .qa-topbar {
    height: 56px;
    padding: 0 13px;
  }

  .qa-view {
    grid-template-rows: 56px minmax(0, 1fr);
    min-height: 100dvh;
  }

  .qa-topbar__crumbs {
    gap: 6px;
    font-size: 11px;
  }

  .qa-topbar__actions {
    gap: 3px;
  }

  .qa-compact-action {
    gap: 3px;
    padding: 0 4px;
    font-size: 10px;
  }

  .qa-manage-link {
    width: 34px;
    min-height: 34px;
    justify-content: center;
    padding: 0;
    overflow: hidden;
    font-size: 0;
  }

  .qa-manage-link svg {
    width: 16px;
    height: 16px;
  }

  .qa-workspace {
    min-height: calc(100dvh - 56px);
  }

  .qa-main {
    min-height: calc(100dvh - 56px);
    padding: 0 13px 10px;
  }

  .qa-main__head {
    grid-template-columns: 1fr;
    gap: 12px;
    padding: 15px 0 12px;
  }

  .qa-main__title h1 {
    font-size: 20px;
  }

  .qa-document-picker__control {
    height: 40px;
  }

  .qa-clear-button {
    grid-column: auto;
    justify-self: start;
  }

  .qa-thread {
    min-height: 280px;
    padding: 17px 0;
  }

  .qa-user-message__body {
    max-width: 86%;
  }

  .qa-answer-message {
    grid-template-columns: 26px minmax(0, 1fr);
    gap: 8px;
  }

  .qa-answer-message__head > span {
    max-width: 42%;
  }

  .qa-composer {
    gap: 8px;
    padding: 8px 0 10px;
  }

  .qa-composer textarea {
    min-height: 46px;
    padding: 12px 13px;
    font-size: 12px;
  }

  .qa-composer__footer {
    align-items: flex-end;
  }

  .qa-composer__hint {
    display: grid;
    gap: 4px;
  }

  .qa-send-button {
    min-width: 64px;
    min-height: 44px;
    padding: 0 11px;
  }

  .qa-main__disclosure {
    max-width: 45ch;
    margin-right: auto;
    margin-left: auto;
    font-size: 9px;
  }

  .qa-backdrop {
    inset: 56px 0 0;
  }

  .qa-sources--open,
  .qa-history--open {
    top: 68px;
    bottom: 10px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .qa-view *,
  .qa-view *::before,
  .qa-view *::after {
    animation-duration: 0.01ms !important;
    animation-iteration-count: 1 !important;
    scroll-behavior: auto !important;
    transition-duration: 0.01ms !important;
  }
}
</style>
