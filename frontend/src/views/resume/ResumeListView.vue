<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteResume, pageResumes, uploadResume } from '@/api/resume'
import http from '@/api/http'
import type { ResumeListItemVO } from '@/types/api'

// —— 页面卡 D2-2 列表页（03 合同 §3/§4 D2/D4/D7；拍板四：删除确认 + 删空回退）——
const router = useRouter()
const list = ref<ResumeListItemVO[]>([])
const total = ref(0)
const listLoading = ref(false)
const query = reactive({ page: 1, size: 10 })
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / query.size)))
const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)

async function load(): Promise<void> {
  listLoading.value = true
  try {
    const pageVO = await pageResumes(query.page, query.size)
    list.value = pageVO.list
    total.value = pageVO.total
  } catch {
    // 错误提示由统一拦截器负责。
  } finally {
    listLoading.value = false
  }
}

function startInterview(row: ResumeListItemVO): void {
  void router.push({ path: '/interviews/new', query: { resumeId: String(row.id) } })
}

function triggerUpload(): void {
  fileInput.value?.click()
}

async function onFileSelected(e: Event): Promise<void> {
  const target = e.target as HTMLInputElement
  const file = target.files?.[0]
  if (!file) return
  if (!file.name.toLowerCase().endsWith('.pdf')) {
    ElMessage.error('仅支持PDF格式')
    target.value = ''
    return
  }
  if (file.size > 10 * 1024 * 1024) {
    ElMessage.error('文件大小不能超过10MB')
    target.value = ''
    return
  }
  uploading.value = true
  try {
    const fd = new FormData()
    fd.append('file', file)
    await uploadResume(fd)
    ElMessage.success('上传成功')
    await load()
  } catch (err: unknown) {
    const msg = (err as { response?: { data?: { msg?: unknown } } })?.response?.data?.msg
    ElMessage.error(typeof msg === 'string' && msg ? msg : '上传失败，请重试')
  } finally {
    uploading.value = false
    target.value = ''
  }
}

function editResume(row: ResumeListItemVO): void {
  void router.push(`/resumes/${row.id}/edit`)
}

function openAnalysis(row: ResumeListItemVO): void {
  if (row.sourceType === 'LEGACY') {
    ElMessage.info('旧版结构化档案请先上传 PDF 后再分析')
    void router.push('/resumes/new')
    return
  }
  void router.push(`/resumes/${row.id}/analysis`)
}

async function downloadFile(row: ResumeListItemVO): Promise<void> {
  try {
    const res = await http.get(`/resume/${row.id}/file`, { responseType: 'blob' })
    const blob = new Blob([res.data], { type: 'application/pdf' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = row.originalFilename || 'resume.pdf'
    a.click()
    URL.revokeObjectURL(url)
  } catch (err: unknown) {
    // 拦截器已弹过错误，这里静默
  }
}

function formatCreatedAt(value: string): string {
  const normalized = value.replace('T', ' ')
  return normalized.length > 16 ? normalized.slice(0, 16) : normalized
}

async function onDelete(row: ResumeListItemVO): Promise<void> {
  const action = await ElMessageBox.confirm(
    `确定删除简历「${row.originalFilename || row.realName || '未命名'}」吗？删除后不可恢复。`,
    '删除确认',
    {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
      customClass: 'resume-delete-confirm',
    },
  ).catch(() => null)
  if (action !== 'confirm') return

  await deleteResume(row.id)
  ElMessage.success('已删除')
  if (list.value.length === 1 && query.page > 1) query.page -= 1
  await load()
}

function changePage(direction: -1 | 1): void {
  const nextPage = query.page + direction
  if (nextPage < 1 || nextPage > totalPages.value || listLoading.value) return
  query.page = nextPage
  void load()
}

onMounted(load)
</script>

<template>
  <section class="resume-workspace" aria-labelledby="resume-title">
    <header class="resume-topbar">
      <div class="resume-topbar__inner">
        <div class="resume-topbar__copy">
          <h1 id="resume-title">我的简历</h1>
          <p>维护面试档案，针对不同目标岗位准备不同版本。</p>
        </div>
        <button class="resume-button resume-button--primary" type="button" @click="triggerUpload" :disabled="uploading">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
            <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" />
            <polyline points="17 8 12 3 7 8" />
            <line x1="12" y1="3" x2="12" y2="15" />
          </svg>
          上传简历
        </button>
        <input
          ref="fileInput"
          type="file"
          accept="application/pdf"
          class="hidden"
          @change="onFileSelected"
        />
      </div>
    </header>

    <main class="resume-content">
      <div class="resume-content__inner">
        <header class="resume-section-head">
          <h2>简历档案</h2>
          <span class="resume-section-head__count">
            {{ listLoading && total === 0 ? '正在读取…' : `共 ${total} 份` }}
          </span>
        </header>

        <div
          v-if="listLoading && list.length === 0"
          class="resume-list"
          role="list"
          aria-label="正在加载简历"
          aria-busy="true"
        >
          <article v-for="item in 3" :key="item" class="resume-item resume-item--skeleton" role="listitem">
            <span class="resume-file-icon" aria-hidden="true"></span>
            <div class="resume-item__body">
              <span class="resume-skeleton resume-skeleton--title"></span>
              <span class="resume-skeleton resume-skeleton--meta"></span>
              <span class="resume-skeleton resume-skeleton--skills"></span>
            </div>
            <span class="resume-skeleton resume-skeleton--actions"></span>
          </article>
        </div>

        <div v-else-if="total === 0" class="resume-empty">
          <span class="resume-empty__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
              <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
              <path d="M14 2v6h6M8 13h8M8 17h5" />
            </svg>
          </span>
          <h2>还没有简历档案</h2>
          <p>上传已有简历文件，系统将自动提取内容并生成分析报告。</p>
          <button class="resume-button resume-button--primary" type="button" @click="triggerUpload" :disabled="uploading">
            上传简历
          </button>
        </div>

        <div v-else class="resume-list" role="list" aria-label="简历列表" :aria-busy="listLoading">
          <article v-for="row in list" :key="row.id" class="resume-item" role="listitem">
            <span class="resume-file-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
                <path d="M14 2v6h6M8 13h8M8 17h5" />
              </svg>
            </span>

            <div class="resume-item__body">
              <h3 class="resume-item__name">
                {{ row.sourceType === 'DOCUMENT' ? (row.originalFilename || '文档简历') : (row.realName || '未命名档案') }}
                <span v-if="row.sourceType === 'LEGACY'" class="resume-item__legacy">旧版结构化档案</span>
              </h3>
              <div class="resume-item__meta">
                <span v-if="row.sourceType === 'DOCUMENT'" class="resume-item__target">
                  {{ row.documentFormat || 'PDF' }}<template v-if="row.pageCount"> · {{ row.pageCount }} 页</template>
                </span>
                <span class="resume-item__target">{{ row.targetJob || (row.sourceType === 'DOCUMENT' ? '未识别求职意向' : '未填写岗位') }}</span>
                <span class="resume-item__separator" aria-hidden="true"></span>
                <span>创建于 {{ formatCreatedAt(row.createTime) }}</span>
              </div>
              <div v-if="row.sourceType !== 'DOCUMENT' && row.skills.length" class="resume-item__skills" aria-label="技能">
                <span v-for="skill in row.skills" :key="skill" class="resume-skill">{{ skill }}</span>
              </div>
            </div>

            <div class="resume-item__actions" aria-label="简历操作">
              <button class="resume-button resume-button--primary resume-button--interview" type="button" @click="startInterview(row)">
                用此简历面试
              </button>
              <button class="resume-button resume-button--secondary" type="button" @click="openAnalysis(row)">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M4 19V5M4 19h17" /><path d="m8 15 3-4 3 2 5-7" />
                </svg>
                简历分析
              </button>
              <button v-if="row.sourceType === 'DOCUMENT'" class="resume-text-button" type="button" @click="downloadFile(row)">查看/下载原文件</button>
              <button v-else class="resume-text-button" type="button" @click="editResume(row)">编辑</button>
              <button class="resume-text-button resume-text-button--delete" type="button" @click="onDelete(row)">删除</button>
            </div>
          </article>
        </div>

        <p v-if="!listLoading && total > 0" class="resume-tip">
          面试会依据所选简历生成题目；为不同目标岗位维护独立档案，准备会更有针对性。
        </p>

        <footer v-if="total > 0" class="resume-pager" aria-label="简历分页">
          <span>共 {{ total }} 份 <i aria-hidden="true">·</i> 第 {{ query.page }} / {{ totalPages }} 页</span>
          <div v-if="totalPages > 1" class="resume-pager__controls">
            <button type="button" :disabled="query.page <= 1 || listLoading" @click="changePage(-1)">
              上一页
            </button>
            <button type="button" :disabled="query.page >= totalPages || listLoading" @click="changePage(1)">
              下一页
            </button>
          </div>
        </footer>
      </div>
    </main>
  </section>
</template>

<style scoped>
.resume-workspace {
  min-height: 100vh;
  color: #0f172a;
  font-family: var(--ai-font-sans);
}

.resume-topbar {
  border-bottom: 1px solid #e2e8f0;
  background: #ffffff;
}

.resume-topbar__inner,
.resume-content__inner {
  width: 100%;
  max-width: 1120px;
  margin: 0 auto;
  padding-right: 32px;
  padding-left: 32px;
}

.resume-topbar__inner {
  display: flex;
  min-height: 90px;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}

.resume-topbar__copy h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 700;
  line-height: 1.25;
}

.resume-topbar__copy p {
  margin: 5px 0 0;
  color: #64748b;
  font-size: 12.5px;
  line-height: 1.5;
}

.resume-button {
  display: inline-flex;
  min-height: 38px;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 0 15px;
  border: 0;
  border-radius: 9px;
  font: inherit;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 160ms ease, box-shadow 160ms ease, color 160ms ease;
}

.resume-button svg {
  width: 16px;
  height: 16px;
  flex: 0 0 auto;
}

.resume-button--primary {
  background: #2563eb;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.1);
  color: #ffffff;
}

.resume-button--primary:hover {
  background: #1d4ed8;
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.14);
}

.resume-button--primary:active {
  background: #1e40af;
}

.resume-button--secondary {
  border: 1px solid #bfdbfe;
  background: #eff6ff;
  color: #1d4ed8;
}

.resume-button--secondary:hover {
  border-color: #93c5fd;
  background: #dbeafe;
}

.resume-button:focus-visible,
.resume-text-button:focus-visible,
.resume-button--secondary:focus-visible,
.resume-pager__controls button:focus-visible {
  outline: 2px solid #2563eb;
  outline-offset: 3px;
}

.resume-content {
  padding: 38px 0 72px;
}

.resume-section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 20px;
  margin: 0 0 16px;
}

.resume-section-head h2 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
}

.resume-section-head__count {
  color: #64748b;
  font-size: 12px;
  white-space: nowrap;
}

.resume-list {
  display: grid;
  gap: 14px;
}

.resume-item {
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: center;
  gap: 16px;
  min-width: 0;
  padding: 17px 20px;
  border: 1px solid #e2e8f0;
  border-radius: 13px;
  background: #ffffff;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.045);
  transition: border-color 180ms ease, box-shadow 180ms ease;
}

.resume-item:not(.resume-item--skeleton):hover {
  border-color: rgba(37, 99, 235, 0.3);
  box-shadow: 0 12px 28px rgba(15, 23, 42, 0.075);
}

.resume-file-icon {
  display: grid;
  width: 42px;
  height: 42px;
  flex: 0 0 auto;
  place-items: center;
  border-radius: 11px;
  background: rgba(37, 99, 235, 0.12);
  color: #2563eb;
}

.resume-file-icon svg {
  width: 20px;
  height: 20px;
}

.resume-item__body {
  min-width: 0;
}

.resume-item__name {
  display: flex;
  overflow: hidden;
  margin: 0;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resume-item__legacy {
  display: inline-flex;
  flex: 0 0 auto;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #64748b;
  font-size: 11px;
  font-weight: 500;
}

.resume-item__meta {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-top: 3px;
  color: #64748b;
  font-size: 12px;
  line-height: 1.5;
}

.resume-item__target {
  color: #475569;
  font-weight: 500;
}

.resume-item__separator {
  width: 3px;
  height: 3px;
  flex: 0 0 auto;
  border-radius: 50%;
  background: #94a3b8;
}

.resume-item__skills {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.resume-skill {
  display: inline-flex;
  min-height: 22px;
  align-items: center;
  padding: 2px 8px;
  border-radius: 5px;
  background: #f1f5f9;
  color: #475569;
  font-size: 11px;
  line-height: 1.3;
}

.resume-item__no-skills {
  margin: 7px 0 0;
  color: #64748b;
  font-size: 12px;
}

.resume-item__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 14px;
  flex: 0 0 auto;
}

.resume-button--interview {
  min-height: 36px;
  padding: 0 14px;
}

.resume-text-button {
  padding: 8px 0;
  border: 0;
  background: transparent;
  color: #64748b;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.resume-text-button:hover {
  color: #0f172a;
}

.resume-text-button--delete:hover {
  color: #b91c1c;
}

.resume-tip {
  margin: 22px 2px 0;
  color: #64748b;
  font-size: 12px;
  line-height: 1.7;
}

.resume-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 23px;
  color: #64748b;
  font-size: 12px;
}

.resume-pager i {
  margin: 0 4px;
  color: #cbd5e1;
  font-style: normal;
}

.resume-pager__controls {
  display: flex;
  gap: 8px;
}

.resume-pager__controls button {
  min-height: 32px;
  padding: 0 13px;
  border: 1px solid #cbd5e1;
  border-radius: 8px;
  background: #ffffff;
  color: #334155;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  transition: background-color 150ms ease, border-color 150ms ease;
}

.resume-pager__controls button:hover:not(:disabled) {
  border-color: #93c5fd;
  background: #eff6ff;
}

.resume-pager__controls button:disabled {
  background: #f8fafc;
  color: #94a3b8;
  cursor: not-allowed;
}

.resume-empty {
  display: grid;
  justify-items: center;
  padding: 54px 24px;
  border: 1px solid #e2e8f0;
  border-radius: 13px;
  background: rgba(255, 255, 255, 0.82);
  text-align: center;
}

.resume-empty__icon {
  display: grid;
  width: 50px;
  height: 50px;
  place-items: center;
  border-radius: 13px;
  background: #eff6ff;
  color: #2563eb;
}

.resume-empty__icon svg {
  width: 23px;
  height: 23px;
}

.resume-empty h2 {
  margin: 16px 0 0;
  font-size: 16px;
  font-weight: 600;
}

.resume-empty p {
  margin: 7px 0 18px;
  color: #64748b;
  font-size: 12px;
  line-height: 1.6;
}

.resume-item--skeleton {
  min-height: 112px;
}

.resume-skeleton {
  display: block;
  height: 11px;
  border-radius: 5px;
  background: #e8eef7;
  animation: resume-pulse 1.35s ease-in-out infinite alternate;
}

.resume-skeleton--title { width: 28%; }
.resume-skeleton--meta { width: 43%; margin-top: 12px; }
.resume-skeleton--skills { width: 58%; margin-top: 12px; }
.resume-skeleton--actions { width: 190px; height: 34px; }

@keyframes resume-pulse {
  to { opacity: 0.48; }
}

@media (max-width: 1100px) {
  .resume-item {
    grid-template-columns: 42px minmax(0, 1fr);
  }

  .resume-item__actions {
    grid-column: 2;
    justify-content: flex-start;
  }

  .resume-skeleton--actions {
    grid-column: 2;
  }
}

@media (max-width: 860px) {
  .resume-topbar__inner,
  .resume-content__inner {
    padding-right: 24px;
    padding-left: 24px;
  }

  .resume-content {
    padding-top: 28px;
  }
}

@media (max-width: 560px) {
  .resume-topbar__inner {
    align-items: flex-start;
    flex-direction: column;
    gap: 14px;
    padding-top: 22px;
    padding-bottom: 20px;
  }

  .resume-topbar__inner > .resume-button {
    width: 100%;
  }

  .resume-content__inner {
    padding-right: 18px;
    padding-left: 18px;
  }

  .resume-item {
    grid-template-columns: 38px minmax(0, 1fr);
    align-items: start;
    gap: 12px;
    padding: 15px;
  }

  .resume-file-icon {
    width: 38px;
    height: 38px;
  }

  .resume-item__meta {
    align-items: flex-start;
    flex-direction: column;
    gap: 2px;
  }

  .resume-item__separator {
    display: none;
  }

  .resume-item__actions {
    grid-column: 1 / -1;
    gap: 14px;
  }

  .resume-button--interview {
    flex: 1;
  }

  .resume-item--skeleton {
    grid-template-columns: 38px minmax(0, 1fr);
  }

  .resume-skeleton--actions {
    width: 100%;
  }

  .resume-pager {
    align-items: flex-start;
    flex-direction: column;
  }
}

@media (prefers-reduced-motion: reduce) {
  .resume-button,
  .resume-item,
  .resume-pager__controls button {
    transition: none;
  }

  .resume-skeleton {
    animation: none;
  }
}

.hidden {
  display: none;
}
</style>
