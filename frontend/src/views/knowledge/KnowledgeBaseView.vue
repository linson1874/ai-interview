<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import {
  deleteKnowledgeDocument,
  downloadKnowledgeDocument,
  pageKnowledgeDocuments,
  retryKnowledgeDocument,
  uploadKnowledgeDocument,
} from '@/api/knowledge'
import type { KnowledgeDocumentVO } from '@/types/api'

type KnowledgeCategory = '岗位题库' | '公司真题' | '通用知识' | '行为面试'
type SortMode = 'time' | 'name' | 'chunks'

const documents = ref<KnowledgeDocumentVO[]>([])
const totalCount = ref(0)
const isLoading = ref(false)
const loadError = ref(false)
const uploading = ref(false)
const uploadCategory = ref<KnowledgeCategory>('通用知识')
const privacyConfirmed = ref(false)
const router = useRouter()

const keyword = ref('')
const category = ref<KnowledgeCategory | 'all'>('all')
const sortMode = ref<SortMode>('time')
const isDragging = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)

const categoryOptions: KnowledgeCategory[] = ['岗位题库', '公司真题', '通用知识', '行为面试']
const supportedExtensions = ['.pdf', '.docx', '.txt', '.md', '.markdown']
const maxBytes = 10 * 1024 * 1024
const numberFormat = new Intl.NumberFormat('zh-CN')
let pollTimer: ReturnType<typeof setInterval> | null = null
let searchTimer: ReturnType<typeof setTimeout> | null = null

const totalChunks = computed(() => documents.value.reduce((sum, item) => sum + (item.chunkCount || 0), 0))
const readyCount = computed(() => documents.value.filter((item) => item.status === 'READY').length)
const processingCount = computed(() =>
  documents.value.filter((item) => item.status === 'PROCESSING' || item.status === 'UPLOADING').length,
)

const filteredItems = computed(() => {
  const list = [...documents.value]
  if (sortMode.value === 'name') return list.sort((a, b) => a.name.localeCompare(b.name, 'zh-CN'))
  if (sortMode.value === 'chunks') return list.sort((a, b) => (b.chunkCount || 0) - (a.chunkCount || 0))
  return list
})

async function loadDocuments(): Promise<void> {
  isLoading.value = true
  loadError.value = false
  try {
    const all: KnowledgeDocumentVO[] = []
    let pageNo = 1
    let total = Number.POSITIVE_INFINITY
    while (all.length < total) {
      const page = await pageKnowledgeDocuments({
        page: pageNo,
        size: 50,
        keyword: keyword.value.trim() || undefined,
        category: category.value === 'all' ? undefined : category.value,
      })
      total = page.total
      if (page.list.length === 0) {
        if (all.length < total) {
          throw new Error('INCOMPLETE_PAGE')
        }
        break
      }
      all.push(...page.list)
      if (all.length >= total) break
      pageNo += 1
    }
    documents.value = all
    totalCount.value = Number.isFinite(total) ? total : all.length
  } catch {
    loadError.value = true
    documents.value = []
    totalCount.value = 0
  } finally {
    isLoading.value = false
  }
}

function formatDate(value: string): string {
  const parsed = Date.parse(value.replace(' ', 'T'))
  if (Number.isNaN(parsed)) return value
  return new Intl.DateTimeFormat('zh-CN', { year: 'numeric', month: '2-digit', day: '2-digit' }).format(parsed)
}

function formatSize(bytes: number): string {
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function statusLabel(status: KnowledgeDocumentVO['status']): string {
  if (status === 'READY') return '已就绪'
  if (status === 'FAILED') return '解析失败'
  if (status === 'UPLOADING') return '上传中'
  return '解析中'
}

function chooseFiles(): void {
  if (uploading.value) return
  fileInput.value?.click()
}

function onFileInput(event: Event): void {
  const input = event.target as HTMLInputElement
  if (uploading.value) {
    input.value = ''
    return
  }
  if (input.files?.length) void addFiles(Array.from(input.files))
  input.value = ''
}

function onFileDrop(event: DragEvent): void {
  isDragging.value = false
  if (uploading.value) return
  if (event.dataTransfer?.files.length) void addFiles(Array.from(event.dataTransfer.files))
}

async function confirmPrivacy(): Promise<boolean> {
  if (privacyConfirmed.value) return true
  const action = await ElMessageBox.confirm(
    '原文件保存在私有存储；解析文本会发送给当前 embedding 服务做向量化；提问时仅发送问题和命中片段给对话模型，不会发送整份原文件。请勿上传不适合交给当前模型服务处理的资料。',
    '上传前请确认',
    {
      confirmButtonText: '已知晓，继续上传',
      cancelButtonText: '取消',
      type: 'warning',
    },
  ).catch(() => null)
  if (action !== 'confirm') return false
  privacyConfirmed.value = true
  return true
}

async function addFiles(files: File[]): Promise<void> {
  const validFiles = files.filter((file) => {
    const lower = file.name.toLowerCase()
    return supportedExtensions.some((extension) => lower.endsWith(extension))
  })
  const rejectedCount = files.length - validFiles.length
  if (rejectedCount > 0) {
    ElMessage.warning(`有 ${rejectedCount} 个文件格式不受支持，请选择 PDF、DOCX、TXT 或 Markdown`)
  }
  const oversized = validFiles.filter((file) => file.size > maxBytes)
  if (oversized.length) {
    ElMessage.warning('单文件不能超过 10MB')
  }
  const uploadable = validFiles.filter((file) => file.size <= maxBytes)
  if (uploadable.length === 0) return
  if (!(await confirmPrivacy())) return

  uploading.value = true
  try {
    for (const file of uploadable) {
      await uploadKnowledgeDocument(file, uploadCategory.value)
    }
    ElMessage.success(`已上传 ${uploadable.length} 个文件，正在解析`)
    await loadDocuments()
  } catch {
    // 拦截器已提示
  } finally {
    uploading.value = false
  }
}

function useForQuestion(item: KnowledgeDocumentVO): void {
  if (item.status !== 'READY') {
    ElMessage.info('资料尚未就绪，完成后才可用于提问')
    return
  }
  void router.push({ name: 'knowledge-assistant', query: { knowledgeBaseId: String(item.id) } })
}

function openAssistant(): void {
  void router.push({ name: 'knowledge-assistant' })
}

async function downloadItem(item: KnowledgeDocumentVO): Promise<void> {
  if (item.status !== 'READY') {
    ElMessage.info('资料尚未就绪，暂不可下载')
    return
  }
  try {
    await downloadKnowledgeDocument(item.id, item.fileName)
  } catch {
    // 拦截器已提示
  }
}

async function retryItem(item: KnowledgeDocumentVO): Promise<void> {
  try {
    await retryKnowledgeDocument(item.id)
    ElMessage.success('已重新排队解析')
    await loadDocuments()
  } catch {
    // 拦截器已提示
  }
}

async function deleteItem(item: KnowledgeDocumentVO): Promise<void> {
  const action = await ElMessageBox.confirm(
    `确定删除「${item.name}」吗？删除后立即不可用于提问或下载。`,
    '删除资料',
    {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
      customClass: 'knowledge-delete-confirm',
    },
  ).catch(() => null)

  if (action !== 'confirm') return
  try {
    await deleteKnowledgeDocument(item.id)
    ElMessage.success('已删除')
    await loadDocuments()
  } catch {
    // 拦截器已提示
  }
}

watch([keyword, category], () => {
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    void loadDocuments()
  }, 250)
})

onMounted(() => {
  void loadDocuments()
  pollTimer = setInterval(() => {
    if (processingCount.value > 0) void loadDocuments()
  }, 3000)
})

onBeforeUnmount(() => {
  if (pollTimer) clearInterval(pollTimer)
  if (searchTimer) clearTimeout(searchTimer)
})
</script>

<template>
  <section class="knowledge-workspace" aria-labelledby="knowledge-title">
    <header class="knowledge-topbar">
      <div class="knowledge-wrap knowledge-topbar__inner">
        <nav class="knowledge-breadcrumb" aria-label="面包屑">
          <span>知识库</span>
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
          <span aria-current="page">知识库管理</span>
        </nav>
        <div class="knowledge-topbar__actions">
          <button class="knowledge-button knowledge-button--secondary" type="button" @click="openAssistant">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" /></svg>
            问答助手
          </button>
          <button class="knowledge-button knowledge-button--primary" type="button" @click="chooseFiles">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 16V4m-5 5 5-5 5 5" /><path d="M4 16v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3" /></svg>
            上传题库
          </button>
        </div>
      </div>
    </header>

    <main class="knowledge-content">
      <div class="knowledge-wrap">
        <header class="knowledge-page-head">
          <div>
            <h1 id="knowledge-title">知识库管理</h1>
            <p>上传个人资料，解析后可用于按库提问。对话模型不会收到整份原文件。</p>
          </div>
          <label class="knowledge-select-wrap knowledge-select-wrap--category">
            <span class="sr-only">上传分类</span>
            <select v-model="uploadCategory" class="knowledge-select">
              <option v-for="option in categoryOptions" :key="option" :value="option">{{ option }}</option>
            </select>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m7 10 5 5 5-5" /></svg>
          </label>
        </header>

        <p class="knowledge-demo-note" role="note">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9" /><path d="M12 11v5m0-8h.01" /></svg>
          支持 PDF / DOCX / TXT / Markdown，单文件不超过 10MB；扫描版或加密 PDF 会被拒绝。提问只检索你选中的一份已就绪资料。
        </p>

        <section class="knowledge-stats" aria-label="资料概览">
          <div class="knowledge-stat">
            <div class="knowledge-stat__label">
              <span class="knowledge-stat__icon knowledge-stat__icon--blue" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" /><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" /></svg>
              </span>
              资料总数
            </div>
            <div class="knowledge-stat__value knowledge-stat__value--blue">{{ numberFormat.format(totalCount) }}</div>
          </div>
          <div class="knowledge-stat">
            <div class="knowledge-stat__label">
              <span class="knowledge-stat__icon knowledge-stat__icon--green" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01" /></svg>
              </span>
              可检索片段
            </div>
            <div class="knowledge-stat__value knowledge-stat__value--green">{{ numberFormat.format(totalChunks) }}<small>段</small></div>
          </div>
          <div class="knowledge-stat">
            <div class="knowledge-stat__label">
              <span class="knowledge-stat__icon knowledge-stat__icon--slate" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" /></svg>
              </span>
              已就绪
            </div>
            <div class="knowledge-stat__value">{{ numberFormat.format(readyCount) }}<small>份</small></div>
          </div>
        </section>

        <button
          class="knowledge-dropzone"
          :class="{ 'knowledge-dropzone--dragging': isDragging }"
          type="button"
          aria-label="选择或拖入题库文件"
          :disabled="uploading"
          @click="chooseFiles"
          @dragenter.prevent="isDragging = true"
          @dragover.prevent="isDragging = true"
          @dragleave.prevent="isDragging = false"
          @drop.prevent="onFileDrop"
        >
          <span class="knowledge-dropzone__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 16V4m-5 5 5-5 5 5" /><path d="M4 16v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3" /></svg>
          </span>
          <span class="knowledge-dropzone__copy">
            <strong>把资料文件拖到这里，或点击选择</strong>
            <span>上传后异步解析向量化 <i>· PDF / DOCX / TXT / Markdown · 10MB</i></span>
          </span>
          <span class="knowledge-dropzone__action">
            选择文件
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
          </span>
        </button>
        <input ref="fileInput" class="knowledge-file-input" type="file" multiple accept=".pdf,.docx,.txt,.md,.markdown" @change="onFileInput" />

        <div class="knowledge-toolbar" role="search">
          <label class="knowledge-search">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="7" /><path d="m21 21-4-4" /></svg>
            <input v-model="keyword" type="search" placeholder="搜索资料名称…" aria-label="搜索资料名称" />
          </label>
          <label class="knowledge-select-wrap">
            <span class="sr-only">按分类筛选</span>
            <select v-model="category" class="knowledge-select">
              <option value="all">全部分类</option>
              <option v-for="option in categoryOptions" :key="option" :value="option">{{ option }}</option>
            </select>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m7 10 5 5 5-5" /></svg>
          </label>
          <label class="knowledge-select-wrap">
            <span class="sr-only">题库排序方式</span>
            <select v-model="sortMode" class="knowledge-select">
              <option value="time">按时间排序</option>
              <option value="name">按名称排序</option>
              <option value="chunks">按片段数排序</option>
            </select>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m7 10 5 5 5-5" /></svg>
          </label>
        </div>

        <section class="knowledge-list" aria-label="题库列表">
          <div class="knowledge-list__head" aria-hidden="true">
            <span>名称</span>
            <span>分类</span>
            <span>片段数</span>
            <span>状态</span>
            <span>操作</span>
          </div>
          <div v-if="loadError" class="knowledge-empty" role="alert">列表加载失败，请刷新重试。</div>
          <div v-else-if="filteredItems.length" class="knowledge-list__rows">
            <article
              v-for="item in filteredItems"
              :key="item.id"
              class="knowledge-row"
            >
              <div class="knowledge-row__main">
                <span class="knowledge-file-icon" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" /><path d="M14 2v6h6" /></svg>
                </span>
                <span class="knowledge-row__copy">
                  <strong class="knowledge-row__name">{{ item.name }}</strong>
                  <span class="knowledge-row__meta">{{ item.fileName }} · {{ item.format }} · {{ formatDate(item.createTime) }} · {{ formatSize(item.fileSize) }}<template v-if="item.failureMessage"> · {{ item.failureMessage }}</template></span>
                </span>
              </div>
              <div class="knowledge-row__category"><span>{{ item.category }}</span></div>
              <div class="knowledge-row__questions">{{ numberFormat.format(item.chunkCount || 0) }} <small>段</small></div>
              <div class="knowledge-row__status">
                <span v-if="item.status === 'READY'" class="knowledge-status knowledge-status--done">{{ statusLabel(item.status) }}</span>
                <span v-else-if="item.status === 'FAILED'" class="knowledge-status knowledge-status--failed">{{ statusLabel(item.status) }}</span>
                <span v-else class="knowledge-status knowledge-status--parsing" role="status"><i aria-hidden="true"></i>{{ statusLabel(item.status) }}</span>
              </div>
              <div class="knowledge-row__actions">
                <button class="knowledge-ask-button" type="button" :disabled="item.status !== 'READY'" @click="useForQuestion(item)">
                  用于提问
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
                </button>
                <button v-if="item.status === 'FAILED'" class="knowledge-ask-button" type="button" @click="retryItem(item)">重试</button>
                <button class="knowledge-icon-button" type="button" :aria-label="`下载 ${item.name}`" :disabled="item.status !== 'READY'" title="下载原文件" @click="downloadItem(item)">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3v12m-5-5 5 5 5-5" /><path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2" /></svg>
                </button>
                <button class="knowledge-icon-button knowledge-icon-button--delete" type="button" :aria-label="`删除 ${item.name}`" title="删除资料" @click="deleteItem(item)">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 7h16M9 7V4h6v3M6 7l1 14h10l1-14" /></svg>
                </button>
              </div>
            </article>
          </div>
          <div v-else class="knowledge-empty" role="status">{{ isLoading ? '正在加载资料…' : '还没有资料。上传一份 PDF / DOCX / TXT / Markdown 开始使用。' }}</div>
        </section>

        <p class="knowledge-footnote">
          解析完成后才能提问和下载。删除后立即不可用；清理失败会由后台重试。
        </p>
      </div>
    </main>
  </section>
</template>

<style scoped>
.knowledge-workspace {
  min-height: 100vh;
  color: #0f172a;
  font-family: var(--ai-font-sans);
}

.knowledge-wrap {
  width: 100%;
  max-width: 1200px;
  margin: 0 auto;
  padding-right: clamp(24px, 3vw, 48px);
  padding-left: clamp(24px, 3vw, 48px);
}

.knowledge-topbar {
  border-bottom: 1px solid #e2e8f0;
  background: #fff;
}

.knowledge-topbar__inner {
  display: flex;
  min-height: 70px;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}

.knowledge-breadcrumb,
.knowledge-topbar__actions,
.knowledge-button {
  display: inline-flex;
  align-items: center;
}

.knowledge-breadcrumb {
  gap: 9px;
  color: #64748b;
  font-size: 12px;
}

.knowledge-breadcrumb svg {
  width: 13px;
  height: 13px;
  color: #94a3b8;
}

.knowledge-breadcrumb [aria-current='page'] { color: #334155; }
.knowledge-topbar__actions { gap: 10px; }

.knowledge-button {
  min-height: 38px;
  justify-content: center;
  gap: 7px;
  padding: 0 14px;
  border: 1px solid #dbe3ee;
  border-radius: 9px;
  background: #fff;
  color: #536782;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 160ms ease, border-color 160ms ease, color 160ms ease, transform 160ms ease;
}

.knowledge-button svg { width: 15px; height: 15px; }
.knowledge-button:hover { transform: translateY(-1px); }
.knowledge-button--secondary:hover { border-color: #93c5fd; color: #2563eb; }
.knowledge-button--primary { border-color: #2563eb; background: #2563eb; color: #fff; box-shadow: 0 3px 10px rgb(37 99 235 / 18%); }
.knowledge-button--primary:hover { border-color: #1d4ed8; background: #1d4ed8; box-shadow: 0 5px 14px rgb(29 78 216 / 24%); }

.knowledge-content { padding: 30px 0 68px; }
.knowledge-page-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 20px; }
.knowledge-page-head h1 { margin: 0; color: #0f172a; font-size: 26px; font-weight: 700; letter-spacing: -.025em; line-height: 1.25; }
.knowledge-page-head p { max-width: 60ch; margin: 7px 0 0; color: #64748b; font-size: 13px; line-height: 1.7; }

.knowledge-demo-badge {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 7px;
  padding: 6px 10px;
  border: 1px solid #bfdbfe;
  border-radius: 999px;
  background: #eff6ff;
  color: #1d4ed8;
  font-size: 11px;
  font-weight: 650;
}

.knowledge-demo-badge i { width: 6px; height: 6px; border-radius: 50%; background: #2563eb; }

.knowledge-demo-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 16px 0 0;
  color: #365577;
  font-size: 11px;
  line-height: 1.6;
}

.knowledge-demo-note svg { width: 15px; height: 15px; flex: 0 0 auto; margin-top: 1px; color: #2563eb; }

.knowledge-stats {
  display: flex;
  align-items: center;
  gap: 0;
  margin-top: 20px;
  padding: 18px 24px;
  border: 1px solid #dfe7f2;
  border-radius: 12px;
  background: #fff;
  box-shadow: 0 6px 22px rgb(15 23 42 / 3%);
}

.knowledge-stat { position: relative; flex: 1; padding: 0 26px; }
.knowledge-stat:first-child { padding-left: 0; }
.knowledge-stat + .knowledge-stat::before { position: absolute; top: 4px; bottom: 4px; left: 0; width: 1px; background: #dfe7f2; content: ''; }
.knowledge-stat__label { display: flex; align-items: center; gap: 7px; color: #64748b; font-size: 11px; }
.knowledge-stat__icon { display: grid; width: 24px; height: 24px; flex: 0 0 auto; place-items: center; border-radius: 7px; }
.knowledge-stat__icon svg { width: 13px; height: 13px; }
.knowledge-stat__icon--blue { background: #eff6ff; color: #2563eb; }
.knowledge-stat__icon--green { background: #ecfdf5; color: #059669; }
.knowledge-stat__icon--slate { background: #f1f5f9; color: #64748b; }
.knowledge-stat__value { margin-top: 8px; color: #172033; font-size: 25px; font-weight: 720; font-variant-numeric: tabular-nums; letter-spacing: -.03em; line-height: 1; }
.knowledge-stat__value--blue { color: #2563eb; }
.knowledge-stat__value--green { color: #059669; }
.knowledge-stat__value small { margin-left: 4px; color: #94a3b8; font-size: 11px; font-weight: 400; letter-spacing: 0; }

.knowledge-dropzone {
  display: flex;
  width: 100%;
  min-height: 100px;
  align-items: center;
  gap: 20px;
  padding: 22px 28px;
  margin-top: 22px;
  border: 1.5px dashed #cbd5e1;
  border-radius: 12px;
  background: linear-gradient(135deg, rgb(37 99 235 / 3.5%), rgb(37 99 235 / 0%));
  color: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 180ms ease, background-color 180ms ease, box-shadow 180ms ease, transform 180ms ease;
}

.knowledge-dropzone:hover:not(:disabled),
.knowledge-dropzone--dragging { transform: translateY(-1px); border-color: #2563eb; background: rgb(37 99 235 / 8%); box-shadow: 0 4px 16px rgb(37 99 235 / 8%); }
.knowledge-dropzone:disabled { cursor: not-allowed; opacity: .65; transform: none; }
.knowledge-dropzone__icon { display: grid; width: 46px; height: 46px; flex: 0 0 auto; place-items: center; border-radius: 11px; background: #dbeafe; color: #2563eb; }
.knowledge-dropzone__icon svg { width: 21px; height: 21px; }
.knowledge-dropzone__copy { display: grid; min-width: 0; gap: 5px; }
.knowledge-dropzone__copy strong { color: #172033; font-size: 13px; font-weight: 650; }
.knowledge-dropzone__copy > span { color: #64748b; font-size: 11.5px; line-height: 1.5; }
.knowledge-dropzone__copy i { color: #94a3b8; font-size: 10px; font-style: normal; }
.knowledge-dropzone__action { display: inline-flex; align-items: center; gap: 6px; margin-left: auto; color: #2563eb; font-size: 12px; font-weight: 650; white-space: nowrap; }
.knowledge-dropzone__action svg { width: 13px; height: 13px; }
.knowledge-file-input { display: none; }

.knowledge-toolbar { display: flex; align-items: center; gap: 12px; margin-top: 27px; }
.knowledge-search { position: relative; display: flex; min-width: 220px; flex: 1; align-items: center; }
.knowledge-search svg { position: absolute; left: 12px; width: 15px; height: 15px; color: #94a3b8; pointer-events: none; }
.knowledge-search input,
.knowledge-select {
  width: 100%;
  height: 38px;
  border: 1px solid #dfe7f2;
  border-radius: 8px;
  background: #fff;
  color: #334155;
  font: inherit;
  font-size: 12px;
  transition: border-color 150ms ease, box-shadow 150ms ease;
}
.knowledge-search input { padding: 0 14px 0 36px; }
.knowledge-search input::placeholder { color: #94a3b8; }
.knowledge-search input:focus,
.knowledge-select:focus { border-color: #60a5fa; outline: 0; box-shadow: 0 0 0 3px rgb(37 99 235 / 12%); }
.knowledge-select-wrap { position: relative; display: block; width: 124px; flex: 0 0 auto; }
.knowledge-select { appearance: none; padding: 0 32px 0 12px; cursor: pointer; }
.knowledge-select-wrap > svg { position: absolute; top: 12px; right: 10px; width: 13px; height: 13px; color: #94a3b8; pointer-events: none; }
.knowledge-select-wrap:last-child { width: 142px; }

.knowledge-list { overflow: hidden; margin-top: 16px; border: 1px solid #dfe7f2; border-radius: 12px; background: #fff; box-shadow: 0 6px 22px rgb(15 23 42 / 2.5%); }
.knowledge-list__head,
.knowledge-row { display: grid; grid-template-columns: minmax(0, 1fr) 118px 92px 110px 220px; gap: 12px; align-items: center; }
.knowledge-list__head { padding: 13px 22px; border-bottom: 1px solid #dfe7f2; background: #fbfcfe; color: #71839e; font-size: 10.5px; letter-spacing: .02em; }
.knowledge-list__head > :last-child { text-align: right; }
.knowledge-list__rows { display: grid; }
.knowledge-row { min-height: 79px; padding: 16px 22px; border-bottom: 1px solid #f1f5f9; transition: background-color 150ms ease; }
.knowledge-row:last-child { border-bottom: 0; }
.knowledge-row:hover { background: #fafcff; }
.knowledge-row--selected { background: #eff6ff; }
.knowledge-row--selected:hover { background: #eaf3ff; }
.knowledge-row__main { display: flex; min-width: 0; align-items: center; gap: 12px; }
.knowledge-file-icon { display: grid; width: 34px; height: 34px; flex: 0 0 auto; place-items: center; border-radius: 8px; background: #f1f5f9; color: #64748b; }
.knowledge-file-icon svg { width: 16px; height: 16px; }
.knowledge-row__copy { display: grid; min-width: 0; gap: 4px; }
.knowledge-row__name { display: flex; min-width: 0; align-items: center; gap: 7px; overflow: hidden; color: #172033; font-size: 12.5px; font-weight: 650; text-overflow: ellipsis; white-space: nowrap; }
.knowledge-row__name small { flex: 0 0 auto; padding: 2px 5px; border-radius: 4px; background: #eff6ff; color: #2563eb; font-size: 9px; font-weight: 600; }
.knowledge-row__meta { overflow: hidden; color: #71839e; font-size: 10.5px; text-overflow: ellipsis; white-space: nowrap; }
.knowledge-row__category span { display: inline-block; padding: 4px 9px; border-radius: 5px; background: #f1f5f9; color: #64748b; font-size: 10.5px; white-space: nowrap; }
.knowledge-row__questions { color: #536782; font-size: 12px; font-variant-numeric: tabular-nums; }
.knowledge-row__questions small { color: #94a3b8; font-size: 10px; }
.knowledge-row__status { min-width: 0; }
.knowledge-status { display: inline-flex; align-items: center; gap: 7px; font-size: 11px; }
.knowledge-status--done { color: #047857; }
.knowledge-status--done::before { width: 6px; height: 6px; border-radius: 50%; background: #059669; content: ''; }
.knowledge-status--failed { color: #b91c1c; }
.knowledge-status--failed::before { width: 6px; height: 6px; border-radius: 50%; background: #dc2626; content: ''; }
.knowledge-status--parsing { color: #b45309; }
.knowledge-status--parsing i { width: 11px; height: 11px; border: 1.5px solid #fcd34d; border-top-color: #d97706; border-radius: 50%; animation: knowledge-spin .8s linear infinite; }
.knowledge-row__actions { display: flex; align-items: center; justify-content: flex-end; gap: 9px; }
.knowledge-ask-button,
.knowledge-icon-button { display: inline-flex; min-height: 30px; align-items: center; justify-content: center; border: 0; background: transparent; color: #94a3b8; cursor: pointer; transition: background-color 150ms ease, color 150ms ease; }
.knowledge-ask-button { gap: 4px; padding: 0 11px; border-radius: 999px; background: #f1f5f9; color: #64748b; font: inherit; font-size: 10.5px; font-weight: 600; white-space: nowrap; }
.knowledge-ask-button svg { width: 13px; height: 13px; }
.knowledge-ask-button:hover:not(:disabled) { background: #dbeafe; color: #1d4ed8; }
.knowledge-ask-button:disabled { background: #f8fafc; color: #b8c4d4; cursor: not-allowed; }
.knowledge-icon-button { width: 28px; padding: 0; border-radius: 7px; }
.knowledge-icon-button svg { width: 14px; height: 14px; }
.knowledge-icon-button:hover { background: #f1f5f9; color: #2563eb; }
.knowledge-icon-button--delete { margin-left: 1px; }
.knowledge-row:hover .knowledge-icon-button--delete { color: #b5c1d1; }
.knowledge-icon-button--delete:hover { background: #fef2f2; color: #dc2626 !important; }

.knowledge-empty { padding: 46px 20px; color: #64748b; font-size: 13px; text-align: center; }
.knowledge-footnote { margin: 15px 0 0; color: #71839e; font-size: 10.5px; line-height: 1.7; }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; clip-path: inset(50%); }

@keyframes knowledge-spin { to { transform: rotate(360deg); } }

@media (max-width: 1180px) {
  .knowledge-list__head,
  .knowledge-row { grid-template-columns: minmax(0, 1fr) 110px 88px 195px; }
  .knowledge-list__head > :nth-child(3),
  .knowledge-row__questions { display: none; }
}

@media (max-width: 900px) {
  .knowledge-content { padding-top: 24px; }
  .knowledge-page-head { align-items: flex-start; }
  .knowledge-stats { flex-wrap: wrap; gap: 16px 0; }
  .knowledge-stat { flex: 1 1 33%; padding: 0 16px; }
  .knowledge-list__head { display: none; }
  .knowledge-row { grid-template-columns: minmax(0, 1fr) auto; gap: 12px; padding: 16px; }
  .knowledge-row__main { grid-column: 1 / -1; }
  .knowledge-row__category,
  .knowledge-row__status { justify-self: start; }
  .knowledge-row__actions { grid-column: 1 / -1; justify-content: flex-start; }
  .knowledge-row__meta { white-space: normal; }
  .knowledge-dropzone { padding: 20px; gap: 14px; }
  .knowledge-dropzone__action { display: none; }
}

@media (max-width: 600px) {
  .knowledge-wrap { padding-right: 18px; padding-left: 18px; }
  .knowledge-topbar__inner { min-height: 64px; }
  .knowledge-topbar__actions { gap: 7px; }
  .knowledge-button { min-height: 35px; padding: 0 9px; font-size: 11px; }
  .knowledge-button svg { width: 13px; height: 13px; }
  .knowledge-page-head { align-items: flex-start; flex-direction: column; gap: 12px; }
  .knowledge-page-head h1 { font-size: 23px; }
  .knowledge-demo-note { margin-top: 14px; }
  .knowledge-stats { padding: 16px; }
  .knowledge-stat { flex-basis: 100%; padding: 0; }
  .knowledge-stat + .knowledge-stat { padding-top: 14px; border-top: 1px solid #e8eef6; }
  .knowledge-stat + .knowledge-stat::before { display: none; }
  .knowledge-stat__value { margin-top: 5px; font-size: 22px; }
  .knowledge-dropzone { align-items: flex-start; gap: 12px; padding: 17px 14px; }
  .knowledge-dropzone__icon { width: 38px; height: 38px; }
  .knowledge-dropzone__copy strong { font-size: 12px; }
  .knowledge-dropzone__copy > span { font-size: 10.5px; }
  .knowledge-dropzone__copy i { display: block; margin-top: 3px; }
  .knowledge-toolbar { align-items: stretch; flex-wrap: wrap; gap: 8px; margin-top: 20px; }
  .knowledge-search { min-width: 100%; }
  .knowledge-select-wrap { width: calc(50% - 4px); }
  .knowledge-select-wrap:last-child { width: calc(50% - 4px); }
  .knowledge-row { gap: 9px; padding: 14px; }
  .knowledge-row__name { align-items: flex-start; flex-direction: column; gap: 4px; white-space: normal; }
  .knowledge-row__meta { font-size: 10px; }
  .knowledge-row__actions { flex-wrap: wrap; gap: 7px; }
}

@media (prefers-reduced-motion: reduce) {
  .knowledge-button,
  .knowledge-dropzone,
  .knowledge-search input,
  .knowledge-select,
  .knowledge-row,
  .knowledge-ask-button,
  .knowledge-icon-button { transition: none; }
  .knowledge-status--parsing i { animation: none; }
}
</style>
