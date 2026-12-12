<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { getNickname, logout } from '@/api/auth'

// 内部区外壳（导航与版式；不含业务逻辑）。
// 分区口径按 docs/product/frontend-nav-audit.md 定死四区：简历 / 面试 / 报告 / 练习。
// 徽章双态：待回填（后端已就绪，前端页面未做）/ 未开发（前后端皆无）。
const route = useRoute()
const router = useRouter()
const isResumeListPage = computed(() => route.path === '/resumes')
const isResumeAnalysisPage = computed(() => /^\/resumes\/\d+\/analysis$/.test(route.path))
const isInterviewReportPage = computed(() => /^\/interviews\/\d+\/report$/.test(route.path))
const isKnowledgeBasePage = computed(() => route.path === '/knowledge')
const isKnowledgeAssistantPage = computed(() => route.path === '/knowledge/ask')
const isLightWorkspace = computed(() => isResumeListPage.value || isResumeAnalysisPage.value || isInterviewReportPage.value || ['/interviews/new', '/interviews', '/review'].includes(route.path) || isKnowledgeBasePage.value || isKnowledgeAssistantPage.value)

async function onLogout(): Promise<void> {
  await logout()
  await router.push('/login')
}

type NavItem = {
  index: string
  label: string
  zone: string
  icon: 'resume' | 'interview' | 'records' | 'review' | 'knowledge' | 'library'
  to?: string
  badge?: '待回填' | '未开发'
}

const mainItems: NavItem[] = [
  { index: '01', label: '我的简历', zone: '简历区', icon: 'resume', to: '/resumes' },
  { index: '02', label: '模拟面试', zone: '面试区', icon: 'interview', to: '/interviews/new' },
  { index: '03', label: '面试记录', zone: '面试区', icon: 'records', to: '/interviews' },
  { index: '04', label: '复习', zone: '练习区', icon: 'review', to: '/review' },
]

const knowledgeItems: NavItem[] = [
  { index: '05', label: '知识库管理', zone: '知识库', icon: 'library', to: '/knowledge' },
  { index: '06', label: '问答助手', zone: '知识库', icon: 'knowledge', to: '/knowledge/ask' },
]

const nickname = getNickname()

function currentZone(path: string): string {
  if (path.startsWith('/interviews')) return '面试区'
  if (path.startsWith('/knowledge')) return '知识库'
  return '简历区'
}

function isItemActive(item: NavItem): boolean {
  if (item.to === '/resumes') return isResumeListPage.value || isResumeAnalysisPage.value
  if (item.to === '/interviews') return route.path === '/interviews' || isInterviewReportPage.value
  if (item.to === '/knowledge') return isKnowledgeBasePage.value
  if (item.to === '/knowledge/ask') return isKnowledgeAssistantPage.value
  return item.to === route.path
}
</script>

<template>
  <div class="shell" :class="{ 'shell--workspace': isLightWorkspace }">
    <aside class="shell__rail">
      <div v-if="isLightWorkspace" class="shell__brand shell__brand--resume">
        <span class="shell__brand-mark" aria-hidden="true"><i /><i /><i /></span>
        <strong>AI 面试助手</strong>
      </div>
      <div v-else class="shell__brand">
        <span class="shell__brand-latin">AI</span>
        <span class="shell__brand-cn">面试系统</span>
      </div>

      <p class="shell__rail-label">{{ isLightWorkspace ? '简历与面试' : '导览目录' }}</p>

      <nav class="shell__nav" aria-label="导览目录">
        <template v-for="item in mainItems" :key="item.index">
          <component
            :is="item.to ? RouterLink : 'span'"
            class="shell__item"
            :class="{ 'shell__item--off': !item.to, 'shell__item--on': isItemActive(item) }"
            :to="item.to"
            active-class=""
            :aria-current="item.to && isItemActive(item) ? 'page' : undefined"
          >
            <svg v-if="isLightWorkspace" class="shell__icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <template v-if="item.icon === 'resume'">
                <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
                <path d="M14 2v6h6M8 13h8M8 17h6" />
              </template>
              <template v-else-if="item.icon === 'interview'">
                <rect x="9" y="2" width="6" height="12" rx="3" />
                <path d="M5 10a7 7 0 0 0 14 0M12 17v5M8 22h8" />
              </template>
              <template v-else-if="item.icon === 'records'">
                <circle cx="12" cy="12" r="9" />
                <path d="M12 7v5l3 2M5.6 5.6 4 4" />
              </template>
              <template v-else-if="item.icon === 'review'">
                <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
                <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
              </template>
              <template v-else-if="item.icon === 'library'">
                <ellipse cx="12" cy="5" rx="8" ry="3" />
                <path d="M4 5v14c0 1.7 3.6 3 8 3s8-1.3 8-3V5" />
                <path d="M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3" />
              </template>
              <template v-else>
                <circle cx="12" cy="12" r="9" />
                <path d="M9.6 9a2.4 2.4 0 1 1 4.3 1.5c-.9 1-1.9 1.3-1.9 2.8M12 17h.01" />
              </template>
            </svg>
            <span v-else class="shell__index">{{ item.index }}</span>
            <span class="shell__label">{{ item.label }}</span>
            <span v-if="item.badge" class="shell__badge">{{ item.badge }}</span>
          </component>
        </template>
      </nav>

      <template v-if="isLightWorkspace">
        <p class="shell__rail-label shell__rail-label--secondary">知识库</p>
        <nav class="shell__nav" aria-label="知识库导航">
          <template v-for="item in knowledgeItems" :key="item.index">
            <component
              :is="item.to ? RouterLink : 'span'"
              class="shell__item"
              :class="{ 'shell__item--off': !item.to, 'shell__item--on': isItemActive(item) }"
              :to="item.to"
              active-class=""
              :aria-current="item.to && isItemActive(item) ? 'page' : undefined"
            >
              <svg class="shell__icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <template v-if="item.icon === 'library'">
                  <ellipse cx="12" cy="5" rx="8" ry="3" />
                  <path d="M4 5v14c0 1.7 3.6 3 8 3s8-1.3 8-3V5" />
                  <path d="M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3" />
                </template>
                <template v-else>
                  <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" />
                  <path d="M8 10h8M8 14h5" />
                </template>
              </svg>
              <span class="shell__label">{{ item.label }}</span>
              <span v-if="item.badge" class="shell__badge">{{ item.badge }}</span>
            </component>
          </template>
        </nav>
      </template>

      <div v-if="!isLightWorkspace" class="shell__legend">
        <p class="shell__legend-label">分区</p>
        <ul class="shell__zones">
          <li><i class="shell__dot shell__dot--resume"></i>简历区</li>
          <li><i class="shell__dot shell__dot--interview"></i>面试区</li>
          <li><i class="shell__dot shell__dot--report"></i>报告区</li>
          <li><i class="shell__dot shell__dot--practice"></i>练习区</li>
        </ul>
      </div>

      <p class="shell__colophon">练习区 · 导览图</p>
      <div v-if="isLightWorkspace" class="shell__profile">
        <span class="shell__profile-avatar" aria-hidden="true">
          {{ nickname ? nickname.charAt(0) : '我' }}
        </span>
        <span class="shell__profile-copy">
          <strong>{{ nickname || '我的账号' }}</strong>
          <small>当前账号</small>
        </span>
        <button class="shell__profile-logout" type="button" @click="onLogout">退出</button>
      </div>
    </aside>

    <div class="shell__main">
      <header v-if="!isLightWorkspace" class="shell__bar">
        <p class="shell__crumb">导览图 / {{ currentZone(route.path) }}</p>
        <div class="shell__user">
          <span v-if="nickname" class="shell__who">{{ nickname }}</span>
          <button class="shell__logout" type="button" @click="onLogout">退出登录</button>
        </div>
      </header>
      <main class="shell__content">
        <slot />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: 248px minmax(0, 1fr);
  min-height: 100dvh;
  background: var(--zoo-water);
  color: var(--zoo-ink);
  font-family: var(--ai-font-sans);
}

/* The rail uses the login page's ink surface. */
.shell__rail {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding: 28px 18px 20px;
  background: var(--dossier-ink);
  color: var(--dossier-paper);
  border-right: 1px solid var(--dossier-ink-2);
}

.shell__brand {
  padding-bottom: 14px;
  border-bottom: 1px solid rgba(245, 245, 241, 0.2);
}

.shell__brand-latin {
  display: block;
  font-family: var(--dossier-serif);
  font-size: 28px;
  font-weight: 700;
  line-height: 1;
}

.shell__brand-cn {
  display: block;
  margin-top: 2px;
  font-family: var(--ai-font-sans);
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 0.28em;
  line-height: 1.2;
}

.shell__rail-label {
  margin: 0;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 10px;
  letter-spacing: 0.18em;
  color: #b8bec4;
}

.shell__nav {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.shell__item {
  position: relative;
  display: grid;
  grid-template-columns: 24px 1fr auto;
  align-items: center;
  gap: 8px;
  height: 38px;
  padding: 0 10px;
  border-radius: var(--zoo-cap);
  color: var(--dossier-paper);
  font-size: 13px;
  text-decoration: none;
}

.shell__item:hover {
  background: rgba(245, 245, 241, 0.08);
}

.shell__item--on,
.shell__item--on:hover {
  background: rgba(245, 245, 241, 0.1);
  color: var(--dossier-paper);
}

.shell__item--on::before {
  position: absolute;
  top: 8px;
  bottom: 8px;
  left: 0;
  width: 2px;
  background: var(--dossier-brass);
  content: '';
}

.shell__item--off {
  cursor: default;
}

.shell__item--off:hover {
  background: transparent;
}

.shell__index {
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 10px;
  letter-spacing: 0.08em;
  opacity: 0.72;
}

.shell__label {
  white-space: nowrap;
}

/* Status badges stay muted against the dark rail. */
.shell__badge {
  padding: 2px 8px;
  border: 1px solid rgba(217, 197, 160, 0.48);
  border-radius: var(--zoo-cap);
  background: rgba(217, 197, 160, 0.14);
  color: #e5d5b8;
  font-size: 10px;
  letter-spacing: 0.06em;
  line-height: 1.4;
  white-space: nowrap;
}

.shell__legend {
  margin-top: auto;
  padding-top: 14px;
  border-top: 1px solid rgba(245, 245, 241, 0.2);
}

.shell__legend-label {
  margin: 0 0 8px;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 10px;
  letter-spacing: 0.18em;
  color: #b8bec4;
}

.shell__zones {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px 10px;
  margin: 0;
  padding: 0;
  list-style: none;
  font-size: 12px;
  color: #e0e3e5;
}

.shell__zones li {
  display: flex;
  align-items: center;
  gap: 7px;
}

.shell__dot {
  display: block;
  width: 8px;
  height: 8px;
  border: 1px solid rgba(245, 245, 241, 0.7);
  border-radius: 50%;
}

.shell__dot--resume {
  background: var(--zoo-coral);
}

.shell__dot--interview {
  background: var(--zoo-sky);
}

.shell__dot--report {
  background: var(--zoo-lilac);
}

.shell__dot--practice {
  background: var(--dossier-brass);
}

.shell__colophon {
  margin: 0;
  font-size: 10px;
  letter-spacing: 0.18em;
  line-height: 1;
  color: #89929b;
}

/* Main work area. */
.shell__main {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.shell__bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  height: 54px;
  padding: 0 36px;
  border-bottom: 1px solid var(--dossier-rule);
  background: var(--zoo-water);
}

.shell__crumb {
  margin: 0;
  font-family: ui-monospace, 'Cascadia Mono', Consolas, monospace;
  font-size: 11px;
  letter-spacing: 0.12em;
  color: var(--zoo-ink-soft);
}

.shell__user {
  display: flex;
  align-items: center;
  gap: 14px;
}

.shell__logout {
  height: 30px;
  padding: 0 14px;
  border: 1px solid #aeb4b8;
  border-radius: var(--zoo-cap);
  background: transparent;
  color: var(--zoo-ink);
  font-family: inherit;
  font-size: 12px;
  line-height: 1;
  cursor: pointer;
}

.shell__logout:hover {
  background: rgba(21, 26, 33, 0.06);
}

.shell__logout:focus-visible {
  outline: 2px solid var(--dossier-brass);
  outline-offset: 2px;
}

.shell__who {
  margin: 0;
  font-size: 12px;
  letter-spacing: 0.06em;
  color: var(--zoo-ink-soft);
}

.shell__content {
  flex: 1;
  min-width: 0;
  padding: 30px 36px 40px;
  background: var(--zoo-water);
}

/* Resume, interview setup, and review share the light-blue workbench shell. */
.shell--workspace {
  grid-template-columns: 236px minmax(0, 1fr);
  background: #f8fafc;
  color: #0f172a;
}

.shell--workspace .shell__rail {
  position: sticky;
  top: 0;
  height: 100vh;
  gap: 0;
  padding: 26px 16px 22px;
  border-right: 1px solid #e2e8f0;
  background: #ffffff;
  color: #0f172a;
}

.shell--workspace .shell__brand--resume {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 10px;
  border: 0;
  font-size: 13px;
}

.shell__brand-mark {
  display: grid;
  width: 26px;
  height: 26px;
  flex: 0 0 auto;
  place-content: center;
  border: 1px solid #2563eb;
}

.shell__brand-mark i {
  display: inline-block;
  width: 2px;
  margin: 0 1px;
  background: #2563eb;
}

.shell__brand-mark i:nth-child(1) { height: 5px; }
.shell__brand-mark i:nth-child(2) { height: 11px; }
.shell__brand-mark i:nth-child(3) { height: 7px; }

.shell--workspace .shell__rail-label {
  margin: 38px 10px 12px;
  color: #94a3b8;
}

.shell--workspace .shell__nav {
  gap: 4px;
}

.shell--workspace .shell__item {
  height: 42px;
  padding: 0 12px;
  border-radius: 10px;
  color: #64748b;
}

.shell--workspace .shell__item:hover {
  background: #f1f5f9;
  color: #0f172a;
}

.shell--workspace .shell__item--on,
.shell--workspace .shell__item--on:hover {
  background: rgba(37, 99, 235, 0.12);
  color: #2563eb;
}

.shell--workspace .shell__item--on::before {
  top: 10px;
  bottom: 10px;
  background: #1d4ed8;
}

.shell--workspace .shell__index {
  color: inherit;
  opacity: 0.72;
}

.shell--workspace .shell__icon {
  display: block;
  width: 17px;
  height: 17px;
  flex: 0 0 auto;
}

.shell--workspace .shell__label {
  font-size: 13px;
}

.shell--workspace .shell__badge {
  border-color: #dbeafe;
  background: #eff6ff;
  color: #475569;
}

.shell--workspace .shell__colophon {
  display: none;
}

.shell__profile {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: auto;
  padding: 16px 10px 0;
  border-top: 1px solid #e2e8f0;
}

.shell__profile-avatar {
  display: grid;
  width: 32px;
  height: 32px;
  flex: 0 0 auto;
  place-items: center;
  border-radius: 50%;
  background: rgba(37, 99, 235, 0.14);
  color: #2563eb;
  font-size: 12px;
  font-weight: 600;
}

.shell__profile-copy {
  display: grid;
  min-width: 0;
  gap: 2px;
}

.shell__profile-copy strong {
  overflow: hidden;
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.shell__profile-copy small {
  color: #94a3b8;
  font-size: 11px;
}

.shell__profile-logout {
  margin-left: auto;
  padding: 5px 0 5px 8px;
  border: 0;
  background: transparent;
  color: #64748b;
  font-size: 11px;
  cursor: pointer;
}

.shell__profile-logout:hover {
  color: #0f172a;
}

.shell__profile-logout:focus-visible {
  outline: 2px solid #2563eb;
  outline-offset: 2px;
}

.shell--workspace .shell__content {
  padding: 0;
  background:
    linear-gradient(135deg, rgba(59, 130, 246, 0.055) 0%, rgba(59, 130, 246, 0) 46%),
    radial-gradient(56% 72% at 6% 4%, rgba(59, 130, 246, 0.055) 0%, rgba(59, 130, 246, 0) 70%),
    #f8fafc;
}

@media (max-width: 980px) {
  .shell--workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .shell--workspace .shell__rail {
    position: static;
    height: auto;
    padding: 14px 18px;
    border-right: 0;
    border-bottom: 1px solid #e2e8f0;
  }

  .shell--workspace .shell__rail-label {
    display: none;
  }

  .shell--workspace .shell__nav {
    display: flex;
    gap: 6px;
    margin-top: 14px;
    overflow-x: auto;
  }

  .shell--workspace .shell__item {
    flex: 0 0 auto;
  }

  .shell--workspace .shell__item--on::before {
    display: none;
  }

  .shell__profile {
    display: none;
  }
}
</style>
