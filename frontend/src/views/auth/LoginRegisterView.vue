<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { ArrowRight } from '@element-plus/icons-vue'
import { login, register } from '@/api/auth'
import type { LoginParams, RegisterParams } from '@/types/api'

const router = useRouter()
const activeTab = ref<'login' | 'register'>('login')
const loginFormRef = ref<FormInstance>()
const registerFormRef = ref<FormInstance>()
const loginSubmitting = ref(false)
const registerSubmitting = ref(false)
const elapsedSeconds = ref(12)

const loginForm = reactive<LoginParams>({ username: '', password: '' })
const registerForm = reactive<RegisterParams>({ username: '', password: '', nickname: '' })
const waveformHeights = [12, 20, 30, 44, 30, 58, 68, 62, 70, 66, 56, 46, 64, 54, 42, 58, 46, 34, 50, 40, 30, 44, 36, 24, 38, 30, 20, 34, 26, 18, 30, 22, 14, 24, 18, 12, 20, 14, 9, 17, 11, 15, 23, 17, 12, 8]
let elapsedTimer: number | undefined

const formattedTime = computed(() => {
  const minutes = Math.floor(elapsedSeconds.value / 60)
  const seconds = elapsedSeconds.value % 60
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')} / 03:00`
})

onMounted(() => {
  elapsedTimer = window.setInterval(() => {
    elapsedSeconds.value = elapsedSeconds.value >= 180 ? 0 : elapsedSeconds.value + 1
  }, 1000)
})

onUnmounted(() => {
  if (elapsedTimer !== undefined) window.clearInterval(elapsedTimer)
})

const loginRules: FormRules = {
  username: [{ required: true, message: '用户名不能为空', trigger: 'blur' }],
  password: [{ required: true, message: '密码不能为空', trigger: 'blur' }],
}
const registerRules: FormRules = {
  username: [
    { required: true, message: '用户名不能为空', trigger: 'blur' },
    { min: 3, max: 32, message: '用户名长度3-32', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '密码不能为空', trigger: 'blur' },
    { min: 6, max: 32, message: '密码长度6-32', trigger: 'blur' },
  ],
  nickname: [{ max: 32, message: '昵称最长32字符', trigger: 'blur' }],
}

async function onRegister(): Promise<void> {
  const valid = await registerFormRef.value?.validate().catch(() => false)
  if (!valid || registerSubmitting.value) return
  registerSubmitting.value = true
  try {
    await register(registerForm)
    ElMessage.success('注册成功，请登录')
    loginForm.username = registerForm.username
    loginForm.password = ''
    registerForm.password = ''
    registerForm.nickname = ''
    activeTab.value = 'login'
  } catch {
    // The shared HTTP interceptor owns authentication error messages.
  } finally {
    registerSubmitting.value = false
  }
}

async function onLogin(): Promise<void> {
  const valid = await loginFormRef.value?.validate().catch(() => false)
  if (!valid || loginSubmitting.value) return
  loginSubmitting.value = true
  try {
    const vo = await login(loginForm)
    ElMessage.success('欢迎回来，' + vo.nickname)
    router.push('/resumes')
  } catch {
    // The shared HTTP interceptor owns authentication error messages.
  } finally {
    loginSubmitting.value = false
  }
}
</script>

<template>
  <main class="light-login">
    <div class="login-shell">
      <section class="login-scene" aria-label="模拟面试演示">
        <header class="brand-row">
          <span class="brand-mark" aria-hidden="true">
            <i /><i /><i />
          </span>
          <span class="brand-name">AI 面试助手</span>
          <span class="demo-tag">模拟面试演示</span>
        </header>

        <div class="interview-demo">
          <div class="screen-head">
            <span>回答分析</span>
            <span class="screen-time">{{ formattedTime }}</span>
          </div>
          <div class="waveform" aria-hidden="true">
            <i
              v-for="(height, index) in waveformHeights"
              :key="index"
              class="waveform__bar"
              :class="{ 'waveform__bar--hot': height >= 58 }"
              :style="{
                height: `${height}%`,
                animationDelay: `-${(index % 9) * 0.11}s`,
                animationDuration: `${1.1 + (index % 6) * 0.11}s`,
              }"
            />
          </div>
          <div class="screen-rule" />
          <div class="screen-question">
            <small>面试官提问</small>
            <p>讲一个你主导过的项目，结果怎么样？</p>
          </div>
        </div>

        <div class="pitch">
          <h1>听你说完，<br />再告诉你哪里能更好。</h1>
          <p>模拟真实提问，逐步分析表达。薄弱的地方，留到下一轮单独练。</p>
          <div class="pitch-foot">AI 面试助手 <span>/</span> 个人练习空间</div>
        </div>
      </section>

      <section class="auth-card" aria-labelledby="auth-title">
        <div class="auth-inner">
          <header class="auth-heading">
            <h2 id="auth-title">{{ activeTab === 'login' ? '欢迎回来' : '创建账户' }}</h2>
            <p>{{ activeTab === 'login' ? '登录后继续你的面试练习。' : '创建个人账号，保存简历与面试记录。' }}</p>
          </header>

          <el-tabs v-model="activeTab" class="auth-tabs">
            <el-tab-pane label="登录" name="login">
              <el-form
                ref="loginFormRef"
                :model="loginForm"
                :rules="loginRules"
                label-position="top"
                class="auth-form"
                hide-required-asterisk
                @submit.prevent="onLogin"
              >
                <el-form-item label="用户名" prop="username">
                  <el-input
                    v-model="loginForm.username"
                    size="large"
                    autocomplete="username"
                    placeholder="请输入用户名"
                  />
                </el-form-item>
                <el-form-item label="密码" prop="password">
                  <el-input
                    v-model="loginForm.password"
                    type="password"
                    size="large"
                    show-password
                    autocomplete="current-password"
                    placeholder="请输入密码"
                  />
                </el-form-item>
                <el-button
                  type="primary"
                  size="large"
                  class="auth-submit"
                  native-type="submit"
                  :loading="loginSubmitting"
                >
                  <span>登录并继续</span>
                  <el-icon aria-hidden="true"><ArrowRight /></el-icon>
                </el-button>
              </el-form>
              <p class="auth-switch">
                还没有账户？<button type="button" @click="activeTab = 'register'">创建账户</button>
              </p>
            </el-tab-pane>

            <el-tab-pane label="创建账户" name="register">
              <el-form
                ref="registerFormRef"
                :model="registerForm"
                :rules="registerRules"
                label-position="top"
                class="auth-form"
                hide-required-asterisk
                @submit.prevent="onRegister"
              >
                <el-form-item label="用户名" prop="username">
                  <el-input
                    v-model="registerForm.username"
                    size="large"
                    autocomplete="username"
                    placeholder="3-32 个字符"
                  />
                </el-form-item>
                <el-form-item label="密码" prop="password">
                  <el-input
                    v-model="registerForm.password"
                    type="password"
                    size="large"
                    show-password
                    autocomplete="new-password"
                    placeholder="6-32 个字符"
                  />
                </el-form-item>
                <el-form-item label="昵称（可选）" prop="nickname">
                  <el-input
                    v-model="registerForm.nickname"
                    size="large"
                    autocomplete="nickname"
                    placeholder="登录后用来称呼你"
                  />
                </el-form-item>
                <el-button
                  type="primary"
                  size="large"
                  class="auth-submit"
                  native-type="submit"
                  :loading="registerSubmitting"
                >
                  <span>创建账户</span>
                  <el-icon aria-hidden="true"><ArrowRight /></el-icon>
                </el-button>
              </el-form>
              <p class="auth-switch">
                已有账户？<button type="button" @click="activeTab = 'login'">返回登录</button>
              </p>
            </el-tab-pane>
          </el-tabs>

          <footer class="auth-foot">账号用于保存简历与面试记录</footer>
        </div>
      </section>
    </div>
  </main>
</template>

<style scoped>
.light-login {
  --login-brand: #2563eb;
  --login-brand-deep: #1d4ed8;
  --login-brand-light: #93c5fd;
  --login-brand-soft: #60a5fa;
  --login-brand-wash: rgba(37, 99, 235, 0.18);
  --login-bg: #f8fafc;
  --login-ink: #0f172a;
  --login-muted: #64748b;
  --login-dim: #94a3b8;
  --login-rule: #e2e8f0;
  --login-error: #ac4638;
  --el-color-primary: var(--login-brand);
  --el-color-primary-dark-2: var(--login-brand-deep);
  --el-color-primary-light-3: var(--login-brand-soft);
  --el-color-primary-light-5: var(--login-brand-light);
  --el-color-primary-light-7: #bfdbfe;
  --el-color-primary-light-8: #dbeafe;
  --el-color-primary-light-9: #eff6ff;
  --el-color-danger: var(--login-error);
  min-height: 100dvh;
  color: var(--login-ink);
  background:
    radial-gradient(56% 72% at 10% 8%, rgba(59, 130, 246, 0.085) 0%, rgba(59, 130, 246, 0) 70%),
    radial-gradient(42% 46% at 32% 40%, rgba(59, 130, 246, 0.075) 0%, rgba(59, 130, 246, 0) 72%),
    radial-gradient(50% 50% at 6% 92%, rgba(37, 99, 235, 0.055) 0%, rgba(37, 99, 235, 0) 70%),
    var(--login-bg);
  background-attachment: fixed;
  font-family: Inter, 'Noto Sans SC', 'PingFang SC', 'Microsoft YaHei', sans-serif;
  -webkit-font-smoothing: antialiased;
}

.login-shell {
  display: grid;
  width: min(100%, 1320px);
  min-height: 100dvh;
  grid-template-columns: minmax(0, 1fr) 420px;
  align-items: center;
  gap: clamp(48px, 7vw, 120px);
  margin: 0 auto;
  padding: clamp(40px, 7vw, 110px) clamp(28px, 7vw, 110px);
}

.login-scene {
  min-width: 0;
}

.brand-row {
  display: flex;
  align-items: center;
  gap: 11px;
  font-size: 13px;
  font-weight: 500;
}

.brand-mark {
  display: flex;
  width: 26px;
  height: 26px;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  gap: 2px;
  border: 1px solid var(--login-brand);
}

.brand-mark i {
  display: block;
  width: 2px;
  background: var(--login-brand);
}

.brand-mark i:nth-child(1) { height: 4px; }
.brand-mark i:nth-child(2) { height: 10px; }
.brand-mark i:nth-child(3) { height: 6px; }

.brand-name {
  white-space: nowrap;
}

.demo-tag {
  margin-left: auto;
  color: var(--login-muted);
  font-size: 11px;
}

.interview-demo {
  width: min(100%, 560px);
  margin-top: 84px;
}

.screen-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  color: var(--login-muted);
  font-family: ui-monospace, 'Cascadia Code', Consolas, monospace;
  font-size: 11px;
}

.screen-time {
  color: var(--login-brand);
  font-variant-numeric: tabular-nums;
}

.waveform {
  display: flex;
  height: 148px;
  align-items: center;
  gap: 5px;
  margin: 26px 0 22px;
  filter: drop-shadow(0 0 8px rgba(59, 130, 246, 0.22));
}

.waveform__bar {
  display: block;
  min-width: 2px;
  max-width: 9px;
  flex: 1 1 0;
  transform: scaleY(0.42);
  transform-origin: center;
  border-radius: 999px;
  background: linear-gradient(180deg, var(--login-brand-soft) 0%, #3b82f6 100%);
  animation: waveform-breathe 1.3s ease-in-out infinite;
  will-change: transform;
}

.waveform__bar--hot {
  background: linear-gradient(180deg, var(--login-brand-light) 0%, var(--login-brand) 100%);
}

.screen-rule {
  height: 1px;
  background: var(--login-rule);
}

.screen-question {
  margin-top: 16px;
}

.screen-question small {
  color: var(--login-muted);
  font-family: ui-monospace, 'Cascadia Code', Consolas, monospace;
  font-size: 11px;
}

.screen-question p {
  margin: 8px 0 0;
  color: var(--login-ink);
  font-size: 17px;
  font-weight: 500;
  line-height: 1.6;
}

.pitch {
  margin-top: 96px;
}

.pitch h1 {
  margin: 0;
  color: var(--login-ink);
  font-size: 52px;
  font-weight: 700;
  line-height: 1.32;
}

.pitch p {
  max-width: 30em;
  margin: 18px 0 0;
  color: var(--login-muted);
  font-size: 13px;
  line-height: 1.9;
}

.pitch-foot {
  margin-top: 34px;
  color: var(--login-dim);
  font-family: ui-monospace, 'Cascadia Code', Consolas, monospace;
  font-size: 10px;
}

.pitch-foot span {
  padding: 0 5px;
}

.auth-card {
  width: 100%;
  padding: 48px 52px;
  border: 1px solid rgba(255, 255, 255, 0.8);
  border-radius: 24px;
  background: #fff;
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.05);
}

.auth-inner {
  width: 100%;
}

.auth-heading h2 {
  margin: 0;
  color: var(--login-ink);
  font-size: 27px;
  font-weight: 700;
  line-height: 1.3;
}

.auth-heading p {
  margin: 9px 0 0;
  color: var(--login-muted);
  font-size: 12px;
  line-height: 1.7;
}

.auth-tabs {
  margin-top: 26px;
}

.auth-tabs :deep(.el-tabs__header) {
  margin: 0 0 8px;
}

.auth-tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}

.auth-tabs :deep(.el-tabs__active-bar) {
  height: 2px;
  border-radius: 2px;
  background: var(--login-brand);
}

.auth-tabs :deep(.el-tabs__item) {
  height: 38px;
  padding: 0 12px;
  color: var(--login-dim);
  font-size: 13px;
  transition: color 160ms ease;
}

.auth-tabs :deep(.el-tabs__item.is-active) {
  color: var(--login-ink);
  font-size: 16px;
  font-weight: 600;
}

.auth-tabs :deep(.el-tabs__item:focus-visible) {
  outline: 2px solid var(--login-brand);
  outline-offset: 2px;
}

.auth-form :deep(.el-form-item) {
  margin-bottom: 20px;
}

.auth-form :deep(.el-form-item__label) {
  padding-bottom: 6px;
  color: var(--login-ink);
  font-size: 12px;
  line-height: 1.5;
}

.auth-form :deep(.el-input__wrapper) {
  min-height: 46px;
  padding: 0 14px;
  border: 1px solid var(--login-rule);
  border-radius: 8px;
  background: #fff;
  box-shadow: none;
  transition: border-color 160ms ease, box-shadow 160ms ease;
}

.auth-form :deep(.el-input__wrapper:hover) {
  border-color: #b8c7dc;
  box-shadow: none;
}

.auth-form :deep(.el-input__wrapper.is-focus) {
  border-color: var(--login-brand);
  outline: none;
  box-shadow: 0 0 0 4px var(--login-brand-wash);
}

.auth-form :deep(.el-input__inner) {
  color: var(--login-ink);
  font-size: 14px;
}

.auth-form :deep(.el-input__inner::placeholder) {
  color: var(--login-dim);
}

.auth-form :deep(.el-form-item.is-error .el-input__wrapper) {
  border-color: var(--login-error);
  box-shadow: 0 0 0 3px rgba(172, 70, 56, 0.12);
}

.auth-form :deep(.el-form-item__error) {
  padding-top: 5px;
  color: var(--login-error);
  font-size: 11px;
}

.auth-submit {
  display: flex;
  width: 100%;
  min-height: 48px;
  justify-content: center;
  gap: 8px;
  margin-top: 2px;
  border: 0;
  border-radius: 12px;
  background: var(--login-brand);
  color: #fff;
  font-size: 14px;
  font-weight: 600;
  box-shadow: 0 6px 18px rgba(37, 99, 235, 0.3);
  transition: background-color 160ms ease, box-shadow 160ms ease, transform 160ms ease;
  --el-button-bg-color: var(--login-brand);
  --el-button-border-color: var(--login-brand);
  --el-button-text-color: #fff;
  --el-button-hover-bg-color: var(--login-brand-deep);
  --el-button-hover-border-color: var(--login-brand-deep);
  --el-button-hover-text-color: #fff;
  --el-button-active-bg-color: #1e40af;
  --el-button-active-border-color: #1e40af;
  --el-button-active-text-color: #fff;
}

.auth-submit:hover {
  transform: translateY(-1px);
  box-shadow: 0 8px 24px rgba(37, 99, 235, 0.36);
}

.auth-submit:active {
  transform: translateY(0);
}

.auth-submit:focus-visible {
  outline: 2px solid var(--login-brand);
  outline-offset: 3px;
}

.auth-submit .el-icon {
  transition: transform 160ms ease;
}

.auth-submit:hover .el-icon {
  transform: translateX(3px);
}

.auth-switch {
  margin: 16px 0 0;
  color: var(--login-muted);
  font-size: 12px;
}

.auth-switch button {
  padding: 0;
  border: 0;
  background: none;
  color: var(--login-brand);
  font: inherit;
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}

.auth-switch button:hover {
  color: var(--login-brand-deep);
}

.auth-switch button:focus-visible {
  outline: 2px solid var(--login-brand);
  outline-offset: 3px;
}

.auth-foot {
  margin-top: 24px;
  padding-top: 16px;
  border-top: 1px solid var(--login-rule);
  color: var(--login-dim);
  font-size: 11px;
}

@keyframes waveform-breathe {
  0%, 100% { transform: scaleY(0.42); opacity: 0.76; }
  50% { transform: scaleY(1); opacity: 1; }
}

@media (max-width: 920px) {
  .login-shell {
    grid-template-columns: minmax(0, 1fr);
    gap: 44px;
    padding: 44px 28px 56px;
  }

  .interview-demo {
    max-width: none;
    margin-top: 46px;
  }

  .waveform {
    height: 82px;
    margin: 18px 0 16px;
  }

  .pitch {
    margin-top: 52px;
  }

  .pitch h1 {
    font-size: 42px;
  }

  .auth-card {
    width: min(100%, 460px);
    justify-self: center;
    padding: 38px 34px;
  }
}

@media (max-width: 560px) {
  .login-shell {
    gap: 34px;
    padding: 30px 20px 40px;
  }

  .interview-demo {
    margin-top: 38px;
  }

  .waveform {
    gap: 4px;
  }

  .pitch {
    margin-top: 44px;
  }

  .pitch h1 {
    font-size: 34px;
  }

  .pitch p {
    font-size: 12px;
  }

  .auth-card {
    padding: 32px 25px;
    border-radius: 18px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .waveform__bar,
  .auth-submit,
  .auth-submit .el-icon,
  .auth-tabs :deep(.el-tabs__item),
  .auth-form :deep(.el-input__wrapper) {
    animation: none;
    transition: none;
  }

  .waveform__bar {
    transform: scaleY(0.72);
    opacity: 1;
  }
}
</style>
