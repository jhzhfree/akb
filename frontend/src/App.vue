<template>
  <div v-if="authState === 'loading'" class="flex h-screen items-center justify-center text-[13px] text-ink-500">
    正在进入工作台…
  </div>
  <div v-else-if="authState === 'unavailable'" class="flex h-screen flex-col items-center justify-center gap-3">
    <p>暂时无法读取登录状态。</p>
    <button class="rounded border px-3 py-1" type="button" @click="checkAuthentication">重试</button>
  </div>
  <LoginView v-else-if="needLogin" :hint="loginHint" :mode="loginMode" @switch-mode="setLoginMode" @success="onLogin" />
  <WorkspaceShell v-else :key="me?.user?.id ?? 'anonymous'" :me="me" :groups="groups" @logout="doLogout" />
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { AUTH_EXPIRED_EVENT, getAuthStatus, getMe, getToken, listGroups, logout, setToken } from './api/auth'
import { unwrap } from './api/knowledge'
import LoginView from './components/LoginView.vue'
import type { AuthMe, AuthStatus, UserGroupRow } from './types'
import { errorMessage } from './utils/feedback'
import WorkspaceShell from './WorkspaceShell.vue'

const authState = ref<'loading' | 'ready' | 'unavailable'>('loading')
const authStatus = ref<AuthStatus | null>(null)
const me = ref<AuthMe | null>(null)
const groups = ref<UserGroupRow[]>([])
const needLogin = computed(() => !!authStatus.value?.enabled && !me.value?.user)
const loginHint = computed(() => authStatus.value && !authStatus.value.initialized
  ? '系统尚未创建管理员账号：请查看后端启动日志中的初始密码'
  : '登录后可访问自己创建、所属用户组与公开的知识库')

function initialLoginMode(): 'user' | 'admin' {
  if (location.hash === '#/admin') return 'admin'
  try {
    return localStorage.getItem('kos.loginMode') === 'admin' ? 'admin' : 'user'
  } catch {
    return 'user'
  }
}

const loginMode = ref(initialLoginMode())

function setLoginMode(mode: 'user' | 'admin') {
  loginMode.value = mode
  try {
    localStorage.setItem('kos.loginMode', mode)
  } catch {
    // The current selection still applies when browser storage is unavailable.
  }
}

function clearSession() {
  setToken('')
  groups.value = []
  me.value = null
}

async function loadIdentity() {
  const token = getToken()
  const identity = unwrap(await getMe(), null)
  const memberships = identity?.user ? await listGroups().then(response => unwrap(response, [])).catch(() => []) : []
  if (!token || getToken() !== token) return
  groups.value = memberships
  me.value = identity
}

async function checkAuthentication() {
  authState.value = 'loading'
  try {
    const settings = unwrap(await getAuthStatus(), null)
    if (!settings) throw new Error('Authentication status is missing')
    authStatus.value = settings
  } catch {
    authState.value = 'unavailable'
    return
  }
  if (authStatus.value.enabled && getToken()) {
    try {
      await loadIdentity()
    } catch {
      clearSession()
    }
  }
  authState.value = 'ready'
}

async function onLogin() {
  try {
    await loadIdentity()
    if (loginMode.value === 'admin' && me.value?.user && me.value.user.role !== 'ADMIN') {
      ElMessage.warning('该账号不是平台管理员，已进入普通用户视图')
    }
  } catch (error) {
    clearSession()
    ElMessage.error(errorMessage(error, '读取员工信息失败'))
  }
}

async function doLogout() {
  try {
    await logout()
  } catch (error) {
    ElMessage.warning(errorMessage(error, '服务端会话结束确认失败'))
  } finally {
    clearSession()
  }
}

onMounted(() => {
  window.addEventListener(AUTH_EXPIRED_EVENT, clearSession)
  void checkAuthentication()
})
onUnmounted(() => window.removeEventListener(AUTH_EXPIRED_EVENT, clearSession))
</script>

<style src="./app.css"></style>
