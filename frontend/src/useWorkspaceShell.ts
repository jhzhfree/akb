import { computed, onMounted, provide, reactive, ref, watch, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import type {
  AssessmentRow,
  Capabilities,
  ConflictRow,
  KnowledgeBase,
  Overview,
  AclSubject,
  AclRole,
  AclAudit,
  AclChange,
  AclLogPage,
  ConflictDetail,
  QueryHistoryItem,
  QueryResult,
  ReviewRow,
  AuthMe,
  IndexState,
  OutboxStats,
  DriftResult,
  DashboardSummary,
  DashboardLifecycle,
  DashboardGovernance,
} from './types'
import type { AnswerFormat } from './api/contracts'
import type { KbScenarioProfile } from './types/knowledge'
import type { AssetType } from './components/AssetBrowserPanel.vue'
import { KOS_SHELL, type KosShell, type RegenerationProgress } from './shell'
import {
  changeResourceAcl,
  createKnowledgeBase,
  updateKnowledgeBase,
  getKnowledgeBases,
  getOverview,
  getPendingReviews,
  getOpenConflicts,
  getCapabilities,
  getAssessments,
  queryKnowledge,
  runAdjudication,
  reviewKnowledge,
  regenerateKnowledge,
  startRegeneration,
  getTaskDetail,
  resolveKnowledgeConflict,
  getConflictTargets,
  adjudicateConflict,
  getAclSubjects,
  getAclRoles,
  getAclAudits,
  getAclChanges,
  getKnowledgeObjectDetail,
  getQueryHistory,
  unwrap,
  getEnvironment,
  getOutboxStats,
  getIndexDrift,
  getDashboardSummary,
  getDashboardLifecycle,
  getDashboardGovernance,
} from './api/knowledge'
import {
  NAV_SECTIONS,
  defaultLeafOf,
  isAdminView,
  leavesOfSection,
  locate,
  normalizeViewKey,
  visibleGroups,
  visibleLeaves,
  type NavLeaf,
  type NavSection,
} from './navigation'
import { PERM, hasPermission } from './permissions'
import { roleExperience } from './role-experience'
import { errorMessage } from './utils/feedback'
import { useWorkspaceIngestion } from './useWorkspaceIngestion'
import { useWorkspaceInspection } from './useWorkspaceInspection'

type KbBasePayload = {
  name: string
  description: string
  visibility: string
  ownerGroupId: number | null
  scenario: string
  defaultQuery: string
  profile: KbScenarioProfile | null
}

export function useWorkspaceShell(me: Ref<AuthMe | null>) {
  /**
   * 当前视图：取 IA 二级入口 key（见 navigation.ts），旧的 tab 值会自动归一化。
   * 初值留空——登录前拿不到角色权限，不能沿用上次会话的页面（可能是当前角色无权访问的页面），
   * 真正取值在认证探测完成后的 resolveInitialView()。
   */
  const active = ref<string>('')
  const knowledgeBaseId = ref(Number(localStorage.getItem('llmkb.kbId') || 1))
  const showBases = ref(false)
  const bases = ref<KnowledgeBase[]>([])
  const aclSubjects = ref<AclSubject[]>([]),
    aclRoles = ref<AclRole[]>([]),
    aclAudits = ref<AclAudit[]>([]),
    aclChanges = ref<AclChange[]>([])
  /** 审计流水只增不减：审计与变更各自记住页码，翻页由 SystemPage 回传。 */
  const auditPage = ref(1),
    auditSize = ref(20),
    auditTotal = ref(0)
  const changePage = ref(1),
    changeSize = ref(20),
    changeTotal = ref(0)
  const overview = ref<Overview>({
    knowledgeBaseId: 1,
    sourceCount: 0,
    documentCount: 0,
    chunkCount: 0,
    cardCount: 0,
    effectiveCardCount: 0,
    claimCount: 0,
    pendingReviewCount: 0,
    openConflictCount: 0,
    assessmentCount: 0,
  })
  const pendingReviews = ref<ReviewRow[]>([]),
    conflicts = ref<ConflictRow[]>([]),
    assessments = ref<AssessmentRow[]>([])
  /** 裁决工作台选中态：冲突选中的是双方对照，待审核选中的是对象详情与证据链。 */
  const selectedConflictId = ref<number | null>(null),
    conflictDetail = ref<ConflictDetail | null>(null),
    conflictDetailLoading = ref(false),
    selectedReview = ref<ReviewRow | null>(null),
    reviewDetail = ref<Record<string, unknown> | null>(null)
  const queryHistory = ref<QueryHistoryItem[]>([])
  const capabilities = ref<Capabilities | null>(null),
    q = ref('知识为什么需要裁决？'),
    result = ref<QueryResult | null>(null),
    graphCode = ref('')
  /** 问答的返回格式：默认 / markdown / 纯文本 / html，随提问一起提交。
    默认取 markdown（服务端规范化后的正文 + 引用原文章节），与嵌入组件 public/embed/kos-chat.js
    的默认 answerFormat 保持一致 —— 两边取不同格式时，同一个问题会拿到两份不同的文本，
    排版再怎么对齐也还是「不一样」。 */
  const answerFormat = ref<AnswerFormat>('markdown')
  /** 工作台三个投影：KPI / 生命周期 / 治理待办，与通用 overview 并存（设计 §3）。 */
  const dashboard = ref<DashboardSummary | null>(null),
    lifecycle = ref<DashboardLifecycle | null>(null),
    governance = ref<DashboardGovernance | null>(null)
  /** 资产浏览的当前对象类型：工作台 KPI 下钻时带入。 */
  const assetType = ref<AssetType>('card')
  /** 顶栏全局搜索关键词与任务中心抽屉。 */
  const globalKeyword = ref(''),
    taskCenterVisible = ref(false)
  const asking = ref(false),
    adjudicating = ref(false)
  /**
   * 重新生成的进度：整库重跑是异步任务，这里保存任务中心回读的阶段与计数，
   * 生成概览与生成配置两处展示的都是这一份状态，不会出现两个页面进度不一致。
   */
  const regeneration = reactive<RegenerationProgress>({
    running: false,
    taskCode: '',
    status: '',
    stage: '',
    progress: 0,
    documentCount: 0,
    processed: 0,
    failed: 0,
    skipped: 0,
    cardCount: 0,
    claimCount: 0,
    currentDocument: '',
    error: '',
  })
  const regenerating = computed(() => regeneration.running)
  /** 最近一次操作失败信息：错误需要在页面上停留可见，而不是一闪而过的 toast。 */
  const failure = ref('')
  const {
    authority,
    sourcePermissionTags,
    sources,
    documents,
    runs,
    runDetail,
    selectedRunId,
    uploading,
    ingestLive,
    ingestStage,
    ingestMessage,
    preview,
    previewLoading,
    previewError,
    previewId,
    uploadReset,
    batchStatus,
    batchRunning,
    loadTasks,
    loadData,
    reloadAfterRetry,
    selectRun,
    previewSource,
    resetIngestion,
    upload,
    pick,
    remove,
    uploadFiles,
    cancelBatch,
    retryBatch,
  } = useWorkspaceIngestion(knowledgeBaseId, failure, loadOverview, err)
  const {
    queryTrace,
    traceVisible,
    traceLoading,
    apiCallDetail,
    apiCallVisible,
    apiCallLoading,
    evidenceDetail,
    evidenceVisible,
    evidenceLoading,
    detailVisible,
    detailLoading,
    detailMode,
    detailCode,
    knowledgeDetail,
    openEvidence,
    openCitation,
    openTrace,
    openCallTrace,
    openDetail,
    resetInspection,
  } = useWorkspaceInspection(knowledgeBaseId, err)
  const activeBase = computed(() => bases.value.find((v) => v.id === knowledgeBaseId.value))
  /** 顶部上下文条：环境一次加载即可；索引状态随知识库与刷新动作更新。 */
  const environment = ref<Record<string, unknown> | null>(null)
  const environmentLabel = computed(() => {
    const raw = environment.value
    if (!raw) return ''
    const env = String(raw.environment || raw.profile || '')
    const version = String(raw.version || '')
    return version ? `${env} · ${version}` : env
  })
  const indexState = ref<IndexState>({ drift: 0, pending: 0, dead: 0, loading: false })
  const contextLoading = ref(false)
  const historyLoading = ref(false)
  async function loadEnvironment() {
    try {
      environment.value = unwrap(await getEnvironment(), null)
    } catch {
      environment.value = null
    }
  }
  /** 索引状态：漂移来自一致性检测，积压与死信来自 Outbox 统计，任一缺失都不阻塞页面。 */
  async function loadSpaceContext() {
    contextLoading.value = true
    indexState.value = { ...indexState.value, loading: true }
    try {
      const [stats, drift] = await Promise.all([
        getOutboxStats(knowledgeBaseId.value).catch(() => null),
        getIndexDrift(knowledgeBaseId.value).catch(() => null),
      ])
      const s = stats ? unwrap(stats, {} as OutboxStats) : {}
      const d = drift ? unwrap(drift, {} as DriftResult) : {}
      indexState.value = {
        drift: Number(d.driftCount ?? d.drifted ?? d.driftTotal ?? 0) || 0,
        pending: Number(s.pending ?? 0) || 0,
        dead: Number(s.dead ?? 0) || 0,
        loading: false,
      }
    } finally {
      contextLoading.value = false
      indexState.value = { ...indexState.value, loading: false }
    }
  }
  /** 各知识库的概览统计：主页面的汇总数字按库聚合，拉取失败的库按 0 计入。 */
  const baseStats = ref<Record<number, Overview>>({})
  const baseStatsLoading = ref(false)
  /** 知识库列表的加载态：首屏骨架由主页面自己呈现，避免先空后填的跳动。 */
  const basesLoading = ref(false)
  /** 最近访问的知识库 id：主页面「最近访问」按它排序。 */
  const recentIds = ref<number[]>(readRecentIds())
  function readRecentIds(): number[] {
    try {
      const raw = JSON.parse(localStorage.getItem('kos.recentBases') || '[]')
      return Array.isArray(raw) ? raw.filter((v) => typeof v === 'number') : []
    } catch {
      return []
    }
  }
  function pushRecentBase(id: number) {
    recentIds.value = [id, ...recentIds.value.filter((v) => v !== id)].slice(0, 8)
    try {
      localStorage.setItem('kos.recentBases', JSON.stringify(recentIds.value))
    } catch {
      /* 忽略：仅影响排序 */
    }
  }
  async function loadBaseStats() {
    if (!bases.value.length) {
      baseStats.value = {}
      return
    }
    baseStatsLoading.value = true
    try {
      const pairs = await Promise.all(
        bases.value.map(async (base) => {
          try {
            const stat = unwrap(await getOverview(base.id), null as unknown as Overview)
            return stat ? ([base.id, stat] as const) : null
          } catch {
            return null
          }
        }),
      )
      const map: Record<number, Overview> = {}
      for (const pair of pairs) if (pair) map[pair[0]] = pair[1]
      baseStats.value = map
    } finally {
      baseStatsLoading.value = false
    }
  }
  /** 知识库管理权限：主页面的「创建知识库」入口按它裁剪。 */
  const canCreateBase = computed(() => can(PERM.SYSTEM_SPACE))
  /** 主页面点知识库卡片：选中该库、记入最近访问，再进入工作台。 */
  function openHomeBase(id: number) {
    selectBase(id)
    goto('workbench')
  }
  const avatarText = computed(
    () =>
      String(me.value?.user?.displayName || activeBase.value?.name || '知识库')
        .trim()
        .slice(0, 1) || 'K',
  )
  /**
   * 权限判定：后端按角色下发权限码，未开启认证时 me 为空，此时按全权限处理，
   * 与后端 PermissionInterceptor 对空 AuthContext 的放行保持一致。
   */
  const can = (code: string) => hasPermission(me.value?.permissions, code)
  /**
   * 角色决定模块内 Tab 的详略：管理员（ADMIN / KNOWLEDGE_ADMIN）看完整流水线，
   * 其余角色只看「干活」的那几个入口（如知识生成只剩文档导入 / 知识裁决 / 知识衍生）。
   * 角色缺省表示未开启认证或 me 尚未就绪，此时按管理员视图渲染，与权限全放行保持一致。
   */
  const role = computed(() => me.value?.user?.role)
  /**
   * 顶栏视图切换：管理员登录即管理视图，可一键切到用户视图核对普通成员看到的界面；
   * 普通账号固定用户视图（顶栏仍显示当前视图，但不可切换）。选择记在本地，刷新后保持。
   */
  type ViewMode = 'user' | 'admin'
  const viewMode = ref<ViewMode>(readViewMode())
  function readViewMode(): ViewMode {
    try {
      return localStorage.getItem('kos.viewMode') === 'user' ? 'user' : 'admin'
    } catch {
      return 'admin'
    }
  }
  /** 只有管理员角色才有管理视图可切；普通账号永远停在用户视图。 */
  const canAdminView = computed(() => isAdminView(role.value))
  const adminView = computed(() => canAdminView.value && viewMode.value === 'admin')
  /**
   * 导航裁剪用的「有效角色」：管理视图按真实角色渲染完整入口，
   * 用户视图按普通成员渲染（adminOnly 的运维/测评入口全部收起）。
   */
  const navRole = computed(() => (adminView.value ? role.value || 'ADMIN' : 'KNOWLEDGE_VIEWER'))
  function setViewMode(mode: ViewMode) {
    if (!canAdminView.value || viewMode.value === mode) return
    viewMode.value = mode
    try {
      localStorage.setItem('kos.viewMode', mode)
    } catch {
      /* 隐私模式记不住，本次会话内仍生效 */
    }
    // 切到用户视图后当前页可能是管理员专属入口：回落到当前模块的默认页，避免停在无权页面。
    const current = locate(active.value)
    if (current && !canLeaf(current.leaf))
      active.value = defaultLeafOf(current.section, can, navRole.value).key
  }
  /**
   * 一级导航：IA 的业务模块，二级入口全部下沉到模块页面内部的 Tab。
   * 左侧按业务域分组展示：工作台（知识概览）/ 知识库（知识生成、知识检索）/ 系统集成（接口服务）。
   * 「系统配置」不再作为业务一级入口，改由侧栏底部的设置图标进入（低频平台配置不占业务导航）。
   */
  const navGroups = computed(() => visibleGroups(can, role.value))
  /** 系统配置模块本身：只在底部工具区使用，是否展示由该模块内是否有可见 Tab 决定。 */
  const systemSection = NAV_SECTIONS.find((section) => section.key === 'system')
  /** 无任何系统配置权限时不展示设置入口，避免点进去处处 403。 */
  const canSystem = computed(
    () => !!systemSection && visibleLeaves(systemSection, can, navRole.value).length > 0,
  )
  const activeLocation = computed(() => locate(active.value))
  const activeSection = computed(() => activeLocation.value?.section.key || 'workbench')
  /** 一级菜单收起二级后，把该模块内所有待处理计数汇总到一级入口上。 */
  function sectionBadge(section: NavSection): string {
    let total = 0
    for (const leaf of leavesOf(section)) {
      const value = leafBadge(leaf)
      if (typeof value === 'number') total += value
    }
    return total ? String(total) : ''
  }
  /** 模块页内 Tab：按角色与权限裁剪，避免普通账号看到运维入口与无权操作的入口。 */
  function leavesOf(section: NavSection) {
    return visibleLeaves(section, can, navRole.value)
  }
  /** 进入一级模块：落到该角色可见的第一个 Tab（普通成员进知识生成即到文档导入）。 */
  function enterSection(section: NavSection) {
    active.value = defaultLeafOf(section, can, navRole.value).key
  }
  /** 点击侧栏底部设置图标：进入系统配置的默认页（按权限取第一个可见 Tab）。 */
  function enterSystem() {
    if (!systemSection) return
    goto(defaultLeafOf(systemSection, can, navRole.value).key)
  }
  /** 模块页面回传的视图 key：规划中与无权访问的入口不进入，避免落到未实现页面。 */
  function selectKey(key: string) {
    const leaf = locate(key)?.leaf
    if (!leaf || leaf.planned) return
    if (!canLeaf(leaf)) return
    active.value = key
  }
  function canLeaf(leaf: NavLeaf) {
    if (leaf.adminOnly && !adminView.value) return false
    return !leaf.permission || can(leaf.permission)
  }
  /** 页面内的快捷跳转（KPI 下钻、治理待办、质量页）先用它裁剪，无权的目标置灰而不是点了才报错。 */
  function canNavigate(key: string) {
    const leaf = locate(normalizeViewKey(key))?.leaf
    return !leaf || canLeaf(leaf)
  }
  /** 顶栏角色名：优先用后端下发的中文名，避免出现角色码。 */
  const currentRoleExperience = computed(() =>
    roleExperience(me.value?.user?.role, me.value?.roleLabel || me.value?.user?.roleLabel),
  )
  const roleName = computed(() => currentRoleExperience.value.name)
  const roleBrief = computed(() => currentRoleExperience.value.brief)
  /** 系统配置入口不可点时的说明：入口置灰保留可见，需说明是角色限制而非功能缺失。 */
  const systemHint = computed(() => `当前角色（${roleName.value}）无权访问系统配置`)
  /** 角色身份色：接入顶栏头像底色 / 侧栏 / 欢迎区视觉标识（纯展示，不参与权限判定）。 */
  const roleAccent = computed(() => currentRoleExperience.value.accent)
  /** 顶栏头像 hover 说明：角色名与职责从顶栏收起后仍可查，但不再占顶栏位置。 */
  const roleTitle = computed(() => (me.value?.user ? `${roleName.value} · ${roleBrief.value}` : '未登录'))
  /** 角色欢迎区常用入口：按当前角色权限预置常用目标，无权者置灰而非隐藏。 */
  const roleQuickActions = computed(() => {
    const Actions: { key: string; label: string; icon: string; disabled?: boolean }[] = []
    /** 图标直接取 IA 里的图标名，避免同一入口在菜单与常用入口里出现两套图标。 */
    const push = (key: string, label: string) => {
      const leaf = locate(normalizeViewKey(key))?.leaf
      if (!leaf) return
      Actions.push({ key: leaf.key, label, icon: leaf.icon, disabled: !canLeaf(leaf) })
    }
    const r = me.value?.user?.role
    if (r === 'ADMIN') {
      push('system.audit', '审计日志')
      push('system.schema', '知识Schema')
    } else if (r === 'KNOWLEDGE_ADMIN') {
      push('system.space', '知识空间')
      push('system.schema', '知识Schema')
      push('workbench.assets', '资产浏览')
    } else if (r === 'KNOWLEDGE_OPERATOR') {
      push('create.import', '上传文档')
      push('create.derive', '知识衍生')
      push('search.query', '知识检索')
    } else if (r === 'KNOWLEDGE_AUDITOR') {
    /** 检索评测只在管理视图开放，用户视图下换成同域可用的知识检索，不放一个永远点不动的入口。 */
      push('create.judgment', '知识裁决')
      push(adminView.value ? 'search.benchmark' : 'search.query', adminView.value ? '检索评测' : '知识检索')
    } else {
      push('workbench.assets', '资产浏览')
      push('search.query', '知识检索')
    }
    return Actions
  })
  /** 角标只用于需要人工介入的入口：待审核与未解决冲突。 */
  function leafBadge(leaf: NavLeaf): number | string {
    if (leaf.badge === 'pendingReview') return pendingReviews.value.length || ''
    if (leaf.badge === 'openConflict') return conflicts.value.length || ''
    return ''
  }
  /**
   * 统一跳转入口：所有改 active 的地方都走这里，无权访问的页面直接拦下并提示，
   * 避免进入页面后每个数据接口都返回 403 刷屏。
   */
  function goto(key: string, silent = false): boolean {
    const target = normalizeViewKey(key)
    const leaf = locate(target)?.leaf
    if (leaf && !canLeaf(leaf)) {
      if (!silent) ElMessage.warning(`当前角色（${roleName.value}）无权访问「${leaf.label}」`)
      return false
    }
    active.value = target
    return true
  }
  const navigate = (tab: string) => {
    goto(tab)
  }
  /** 工作台 KPI 下钻：按对象类型进入资产浏览（设计 §3.1）。 */
  function openAssets(type: AssetType) {
    if (!goto('workbench.assets', true)) return
    assetType.value = type
  }
  /** 任务中心 / 创建首页点击任务：选中该次运行并进入文档中心（生成任务已合并进文档导入）。 */
  function openRun(runId: number) {
    if (!goto('create.import', true)) return
    selectedRunId.value = runId
    void selectRun(runId)
  }
  /** 顶栏全局搜索：进入搜索页并直接执行一次检索，减少一次点击。 */
  async function globalSearch() {
    const keyword = globalKeyword.value.trim()
    if (!keyword) return
    if (!goto('search.query', true)) return
    q.value = keyword
    await ask()
  }
  /**
   * 全局失败处理：toast 之外把完整文案（含 traceId）留在页面顶部，
   * 便于用户复制给运维。全站统一走 utils/feedback 的 errorMessage，
   * 避免各处重复解析信封导致有的地方看得到后端原因、有的看不到。
   */
  function err(e: unknown, fallback = '操作失败') {
    failure.value = errorMessage(e, fallback)
    ElMessage.error(failure.value)
  }
  async function loadBases() {
    basesLoading.value = true
    try {
      bases.value = unwrap(await getKnowledgeBases(), [])
      if (!bases.value.some((v) => v.id === knowledgeBaseId.value) && bases.value.length)
        knowledgeBaseId.value = bases.value[0].id
    } finally {
      basesLoading.value = false
    }
  }
  async function createBase(payload: KbBasePayload) {
    try {
      const base = unwrap(
        await createKnowledgeBase(
          payload.name,
          payload.description,
          payload.visibility,
          payload.ownerGroupId,
          payload.scenario,
          payload.defaultQuery,
        ),
        null as unknown as KnowledgeBase,
      )
      await loadBases()
      selectBase(base.id)
      showBases.value = false
      ElMessage.success('知识库已创建')
    } catch (e) {
      err(e)
    }
  }
  /** 编辑知识库：改名 / 改描述 / 调整可见范围，改的是当前库时顺带刷新概览。 */
  async function updateBase(payload: KbBasePayload & { id: number }) {
    try {
      unwrap(
        await updateKnowledgeBase(payload.id, {
          name: payload.name,
          description: payload.description,
          visibility: payload.visibility,
          ownerGroupId: payload.ownerGroupId,
          scenario: payload.scenario,
          defaultQuery: payload.defaultQuery,
        }),
        null as unknown as KnowledgeBase,
      )
      await loadBases()
      if (payload.id === knowledgeBaseId.value) await loadOverview()
      ElMessage.success('知识库已更新')
    } catch (e) {
      err(e)
    }
  }
  function selectBase(id: number) {
    knowledgeBaseId.value = id
    pushRecentBase(id)
    showBases.value = false
  }
  /** 主体与角色是全量字典；审计与变更按页取，因此拆成两个互不阻塞的加载。 */
  async function loadAcl() {
    const r = await Promise.allSettled([getAclSubjects(), getAclRoles()])
    if (r[0].status === 'fulfilled') aclSubjects.value = unwrap(r[0].value, [])
    if (r[1].status === 'fulfilled') aclRoles.value = unwrap(r[1].value, [])
    await loadAclLogs()
  }
  async function loadAclLogs() {
    const r = await Promise.allSettled([
      getAclAudits(knowledgeBaseId.value, auditPage.value, auditSize.value),
      getAclChanges(knowledgeBaseId.value, changePage.value, changeSize.value),
    ])
    const empty = { items: [], total: 0, page: 1, size: 20, pageCount: 0 }
    if (r[0].status === 'fulfilled') {
      const d = unwrap(r[0].value, empty as AclLogPage<AclAudit>)
      aclAudits.value = d.items || []
      auditTotal.value = d.total || 0
      auditPage.value = d.page || auditPage.value
    }
    if (r[1].status === 'fulfilled') {
      const d = unwrap(r[1].value, empty as AclLogPage<AclChange>)
      aclChanges.value = d.items || []
      changeTotal.value = d.total || 0
      changePage.value = d.page || changePage.value
    }
  }
  /** 审计/变更翻页：页码由面板回传，换页后重新取当前页。 */
  function onAclLogPage(which: 'audit' | 'change', page: number, size: number) {
    if (which === 'audit') {
      auditPage.value = page
      auditSize.value = size
    } else {
      changePage.value = page
      changeSize.value = size
    }
    loadAclLogs()
  }
  async function changeAcl(p: {
    resourceType: string
    resourceCode: string
    permissionTags: string[]
    reason: string
  }) {
    try {
      unwrap(
        await changeResourceAcl(
          knowledgeBaseId.value,
          p.resourceType,
          p.resourceCode,
          p.permissionTags,
          p.reason,
        ),
        {},
      )
      ElMessage.success('ACL 已保存并写入传播队列')
      // 新变更插在队首，回到第一页才能看到它。
      auditPage.value = 1
      changePage.value = 1
      await loadAcl()
    } catch (e) {
      err(e)
    }
  }
  async function loadOverview() {
    const [o, c] = await Promise.allSettled([getOverview(knowledgeBaseId.value), getCapabilities()])
    if (o.status === 'fulfilled') overview.value = unwrap(o.value, overview.value)
    if (c.status === 'fulfilled') capabilities.value = unwrap(c.value, null)
  }
  /** 工作台聚合：三块数据相互独立，任一失败只影响对应卡片，不阻塞整页。 */
  async function loadDashboard() {
    const [s, l, g] = await Promise.allSettled([
      getDashboardSummary(knowledgeBaseId.value),
      getDashboardLifecycle(knowledgeBaseId.value),
      getDashboardGovernance(knowledgeBaseId.value),
    ])
    if (s.status === 'fulfilled') dashboard.value = unwrap(s.value, null as DashboardSummary | null)
    if (l.status === 'fulfilled') lifecycle.value = unwrap(l.value, null as DashboardLifecycle | null)
    if (g.status === 'fulfilled') governance.value = unwrap(g.value, null as DashboardGovernance | null)
  }
  async function loadReview() {
    const r = await Promise.allSettled([
      getPendingReviews(knowledgeBaseId.value),
      getOpenConflicts(knowledgeBaseId.value),
      getAssessments(knowledgeBaseId.value),
    ])
    if (r[0].status === 'fulfilled') pendingReviews.value = unwrap(r[0].value, [])
    if (r[1].status === 'fulfilled') conflicts.value = unwrap(r[1].value, [])
    if (r[2].status === 'fulfilled') assessments.value = unwrap(r[2].value, [])
  }
  /** 各视图需要的后台数据：进入模块 Tab 时按需加载，避免一次性拉取全站数据。 */
  const DATA_KEYS = ['create.overview', 'create.import', 'create.connector']
  const REVIEW_KEYS = ['create.judgment']
  const QUERY_KEYS = ['search.query', 'search.test', 'search.trace']
  const ACL_KEYS = ['system.acl', 'system.audit']
  async function loadActive() {
    try {
      if (active.value === 'home') await loadBaseStats()
      else if (active.value === 'workbench') await Promise.all([loadOverview(), loadDashboard()])
      else if (DATA_KEYS.includes(active.value)) await loadData()
      else if (REVIEW_KEYS.includes(active.value)) await loadReview()
      else if (QUERY_KEYS.includes(active.value)) await loadQueryHistory()
      else if (ACL_KEYS.includes(active.value)) await loadAcl()
    } catch (e) {
      err(e)
    }
  }
  async function ask() {
    if (!q.value.trim()) return
    asking.value = true
    try {
      result.value = unwrap(
        await queryKnowledge(knowledgeBaseId.value, q.value, [], answerFormat.value),
        null,
      )
      await loadQueryHistory()
    } catch (e) {
      err(e)
    } finally {
      asking.value = false
    }
  }
  async function loadQueryHistory() {
    historyLoading.value = true
    try {
      queryHistory.value = unwrap(await getQueryHistory(knowledgeBaseId.value), [])
    } catch (e) {
      err(e)
    } finally {
      historyLoading.value = false
    }
  }
  /**
   * 重新生成：抽取只在文档导入时跑一次，抽取逻辑改进后旧产物不会自动重算。
   * 这里用已入库的正文对整个知识库重跑一次抽取，不需要重新上传文件。
   */
  /** 任务中心的 result 落成的是 JSON 文本，读回来要看它是字符串还是已经解析过的对象。 */
  function parseTaskResult(raw: unknown): Record<string, unknown> | null {
    if (typeof raw === 'string') {
      try {
        const v = JSON.parse(raw)
        return v && typeof v === 'object' ? v : null
      } catch {
        return null
      }
    }
    return raw && typeof raw === 'object' ? (raw as Record<string, unknown>) : null
  }
  /**
   * 重新生成：提交任务后轮询任务中心，而不是让这条请求挂在那里等几分钟。
   * 期间进度、阶段与计数写进 regeneration，生成概览与生成配置两处都读它，
   * 任务中心里也能看到同一条任务。
   */
  async function runRegeneration(purgeUnpublished: boolean) {
    if (regeneration.running) {
      ElMessage.info('已有一个重新生成任务在进行中')
      return
    }
    regeneration.running = true
    regeneration.error = ''
    regeneration.progress = 0
    regeneration.failed = 0
    regeneration.processed = 0
    regeneration.skipped = 0
    regeneration.cardCount = 0
    regeneration.claimCount = 0
    regeneration.stage = '正在提交任务…'
    regeneration.status = 'QUEUED'
    try {
      const d = unwrap(await startRegeneration(knowledgeBaseId.value, purgeUnpublished), {
        taskCode: '',
        documentCount: 0,
        status: '',
      })
      const taskCode = String(d.taskCode || '')
      /** 拿不到任务码时退回同步调用：没有进度，但至少还有结果。 */
      if (!taskCode) {
        await runRegenerationSync(purgeUnpublished)
        return
      }
      regeneration.taskCode = taskCode
      regeneration.documentCount = Number(d.documentCount || 0)
      await watchRegeneration(taskCode)
    } catch (e) {
      /** 后端还没升级出 start 接口（404/405）时退回同步重跑：宁可没有进度，也不能用不了。 */
      const httpStatus = Number((e as { response?: { status?: number } } | null)?.response?.status || 0)
      if (httpStatus === 404 || httpStatus === 405) {
        await runRegenerationSync(purgeUnpublished)
        return
      }
      regeneration.running = false
      err(e)
    }
  }
  /** 轮询到终态为止：中途一次读失败只是丢了一次采样，继续下一次。 */
  async function watchRegeneration(taskCode: string) {
    const deadline = Date.now() + 60 * 60 * 1000
    let last: Record<string, unknown> | null = null
    while (Date.now() < deadline) {
      await new Promise((r) => setTimeout(r, 1500))
      let task: Record<string, unknown> = {}
      try {
        task = unwrap(await getTaskDetail(taskCode), {})
      } catch {
        continue
      }
      const status = String(task.status || '')
      regeneration.status = status
      regeneration.stage = String(task.stage || task.currentStage || '')
      regeneration.progress = Number(task.progress || 0)
      const result = parseTaskResult(task.result)
      if (result) {
        last = result
        regeneration.processed = Number(result.processed || 0)
        regeneration.failed = Number(result.failed || 0)
        regeneration.skipped = Number(result.skipped || 0)
        regeneration.cardCount = Number(result.cardCount || 0)
        regeneration.claimCount = Number(result.claimCount || 0)
        regeneration.documentCount = Number(result.documentCount || regeneration.documentCount || 0)
        regeneration.currentDocument = String(result.currentDocument || '')
      }
      if (['SUCCEEDED', 'FAILED', 'DEAD', 'CANCELED'].indexOf(status) >= 0) break
    }
    regeneration.running = false
    if (regeneration.status === 'SUCCEEDED') {
      const failed = regeneration.failed
      ElMessage[failed > 0 ? 'warning' : 'success'](
        `重新生成完成：处理 ${regeneration.processed} 篇，卡片 ${regeneration.cardCount}、断言 ${regeneration.claimCount}` +
          (failed > 0 ? `，${failed} 篇失败` : '') +
          (regeneration.skipped > 0 ? `，跳过 ${regeneration.skipped} 篇` : ''),
      )
    } else {
      ElMessage.error(
        `重新生成${regeneration.status === 'CANCELED' ? '已取消' : '失败'}：${
          regeneration.stage || '请到任务中心查看失败原因'
        }`,
      )
    }
    try {
      await Promise.all([loadReview(), loadOverview(), loadTasks()])
    } catch (e) {
      err(e)
    }
    void last
  }
  /** 同步兜底：拿不到任务码时走原来的整库重跑，结果一样，只是没有过程可见。 */
  async function runRegenerationSync(purgeUnpublished: boolean) {
    try {
      const d = unwrap(await regenerateKnowledge(knowledgeBaseId.value, purgeUnpublished), {})
      const failed = Number(d.failed || 0)
      ElMessage[failed > 0 ? 'warning' : 'success'](
        `重新生成完成：处理 ${Number(d.processed || 0)} 篇，新增卡片 ${Number(
          d.cardCount || 0,
        )}、断言 ${Number(d.claimCount || 0)}` +
          (failed > 0 ? `，${failed} 篇失败` : '') +
          (Number(d.skipped || 0) > 0 ? `，跳过 ${Number(d.skipped || 0)} 篇` : ''),
      )
      await Promise.all([loadReview(), loadOverview()])
    } catch (e) {
      err(e)
    } finally {
      regeneration.running = false
    }
  }
  async function runIntelligentAdjudication() {
    adjudicating.value = true
    try {
      const d = unwrap(await runAdjudication(knowledgeBaseId.value), {})
      ElMessage.success(
        `裁决完成：自动批准 ${Number(d.autoApproved || 0)}，人工复核 ${Number(d.requiresHumanReview || 0)}`,
      )
      await Promise.all([loadReview(), loadOverview()])
    } catch (e) {
      err(e)
    } finally {
      adjudicating.value = false
    }
  }
  async function review(row: ReviewRow, decision: string, comment = '') {
    try {
      await reviewKnowledge(row, decision, comment)
      ElMessage.success('裁决已提交')
      selectedReview.value = null
      reviewDetail.value = null
      await Promise.all([loadReview(), loadOverview()])
    } catch (e) {
      err(e)
    }
  }
  async function resolveConflict(row: ConflictRow, status: string) {
    try {
      await resolveKnowledgeConflict(row.id, status)
      await loadReview()
    } catch (e) {
      err(e)
    }
  }
  /** 选中冲突：拉取双方的值 / 条件 / 版本 / 置信度与各自证据，裁决才有依据（设计 §4.4）。 */
  async function selectConflict(id: number) {
    selectedConflictId.value = id
    selectedReview.value = null
    reviewDetail.value = null
    conflictDetailLoading.value = true
    try {
      conflictDetail.value = unwrap(await getConflictTargets(id), null)
    } catch (e) {
      err(e)
      conflictDetail.value = null
    } finally {
      conflictDetailLoading.value = false
    }
  }
  /** 选中待审核对象：详情接口带 Evidence 与历史裁决记录，右栏据此展示原文与权威度。 */
  async function selectReview(row: ReviewRow) {
    selectedReview.value = row
    selectedConflictId.value = null
    conflictDetail.value = null
    const type = String(row.objectType || '').toUpperCase()
    const code = String(row.objectCode || '')
    if ((type === 'CARD' || type === 'CLAIM') && code) {
      try {
        reviewDetail.value = unwrap(
          await getKnowledgeObjectDetail(knowledgeBaseId.value, type as 'CARD' | 'CLAIM', code),
          null,
        ) as unknown as Record<string, unknown>
      } catch (e) {
        err(e)
        reviewDetail.value = null
      }
      return
    }
    reviewDetail.value = null
  }
  async function adjudicateConflicted(id: number, decision: string, comment = '') {
    try {
      await adjudicateConflict(id, decision, comment)
      ElMessage.success('冲突裁决已提交')
      selectedConflictId.value = null
      conflictDetail.value = null
      await Promise.all([loadReview(), loadOverview()])
    } catch (e) {
      err(e)
    }
  }
  /** 打开图谱：V2.1 基线变更②——知识图谱归入知识检索，起点编码写入 graphCode 后由图谱面板加载邻域。 */
  function openGraph(code: string) {
    graphCode.value = code
    active.value = 'search.graph'
  }
  /**
   * 模块页面统一从这里取动作：左侧导航收起二级菜单后，
   * 跳转详情、打开 Trace、执行裁决等跨模块能力不必在页面间层层透传。
   */
  const shell: KosShell = {
    navigate,
    openAssets,
    openGraph,
    openRun,
    openTrace,
    openCallTrace,
    openDetail,
    openEvidence,
    openCitation,
    can,
    canNavigate,
    tabs: (key) => leavesOfSection(key, can, navRole.value),
    adminView: () => adminView.value,
    upload,
    pick,
    remove,
    uploadFiles: (files) => {
      void uploadFiles(files)
    },
    cancelBatch: (code) => {
      void cancelBatch(code)
    },
    retryBatch: (code) => {
      void retryBatch(code)
    },
    selectRun: (id) => {
      void selectRun(id)
    },
    refresh: () => {
      void loadOverview()
    },
    reloadAfterRetry: () => {
      void reloadAfterRetry()
    },
    adjudicate: () => {
      void runIntelligentAdjudication()
    },
    regenerate: (purgeUnpublished: boolean) => {
      void runRegeneration(purgeUnpublished)
    },
    regeneration,
    review: (row, decision, comment) => {
      void review(row, decision, comment)
    },
    resolveConflict: (row, status) => {
      void resolveConflict(row, status)
    },
    selectConflict: (id) => {
      void selectConflict(id)
    },
    selectReview: (row) => {
      void selectReview(row)
    },
    adjudicateConflict: (id, decision, comment) => {
      void adjudicateConflicted(id, decision, comment)
    },
    previewSource: (id) => {
      void previewSource(id)
    },
  }
  provide(KOS_SHELL, shell)

  async function initialLoad() {
    try {
      await loadBases()
      await Promise.all([loadOverview(), loadReview(), loadDashboard(), loadTasks(), loadBaseStats()])
      if (active.value !== 'workbench') await loadActive()
      void loadEnvironment()
      void loadSpaceContext()
    } catch (e) {
      err(e)
    }
  }
  watch(active, (v) => {
    if (!v) return
    localStorage.setItem('kos.activeView', v)
    /* 顶部知识库栏在所有主页面都显示，切页时同样要刷新索引状态。 */
    void loadSpaceContext()
    void loadActive()
  })
  watch(knowledgeBaseId, (v) => {
    localStorage.setItem('llmkb.kbId', String(v))
    auditPage.value = 1
    changePage.value = 1
    result.value = null
    graphCode.value = ''
    resetIngestion()
    resetInspection()
    void loadDashboard()
    void loadTasks()
    void loadSpaceContext()
    void loadActive()
  })
  /**
   * 决定登录后的第一个页面：沿用上次访问的位置，但它可能已无权访问（换账号或角色被调整），
   * 这时回到主页面。没有历史位置时一律进主页面——主页面是登录后统一的首屏，
   * 角色专属的深入入口（系统配置 / 裁决 / 连接器）由侧栏与页面内快捷入口承担。
   * 必须在拿到 /auth/me 的权限之后执行，否则会按「未知角色」渲染出无权页面。
   */
  function resolveInitialView() {
    const remembered = localStorage.getItem('kos.activeView') || localStorage.getItem('llmkb.activeTab')
    const leaf = remembered ? locate(normalizeViewKey(remembered))?.leaf : undefined
    if (leaf && canLeaf(leaf)) {
      active.value = leaf.key
      return
    }
    active.value = 'home'
  }

  onMounted(async () => {
    resolveInitialView()
    await initialLoad()
  })

  return {
    active,
    activeBase,
    activeSection,
    adminView,
    apiCallDetail,
    apiCallLoading,
    apiCallVisible,
    ask,
    asking,
    answerFormat,
    assetType,
    auditPage,
    auditSize,
    auditTotal,
    authority,
    avatarText,
    bases,
    baseStats,
    basesLoading,
    baseStatsLoading,
    batchStatus,
    batchRunning,
    canAdminView,
    canCreateBase,
    canSystem,
    capabilities,
    changeAcl,
    changePage,
    changeSize,
    changeTotal,
    aclAudits,
    aclChanges,
    aclRoles,
    aclSubjects,
    adjudicating,
    conflicts,
    conflictDetail,
    conflictDetailLoading,
    contextLoading,
    createBase,
    dashboard,
    detailCode,
    detailLoading,
    detailMode,
    detailVisible,
    documents,
    enterSection,
    enterSystem,
    environmentLabel,
    evidenceDetail,
    evidenceLoading,
    evidenceVisible,
    failure,
    globalKeyword,
    globalSearch,
    goto,
    governance,
    graphCode,
    historyLoading,
    indexState,
    ingestLive,
    ingestMessage,
    ingestStage,
    knowledgeBaseId,
    knowledgeDetail,
    lifecycle,
    loadOverview,
    loadQueryHistory,
    loadSpaceContext,
    navGroups,
    navigate,
    onAclLogPage,
    openCitation,
    openEvidence,
    openGraph,
    openHomeBase,
    openRun,
    overview,
    pendingReviews,
    assessments,
    preview,
    previewError,
    previewId,
    previewLoading,
    q,
    queryHistory,
    queryTrace,
    recentIds,
    regenerating,
    result,
    reviewDetail,
    roleAccent,
    roleBrief,
    roleName,
    roleQuickActions,
    roleTitle,
    runDetail,
    runs,
    sectionBadge,
    selectBase,
    selectKey,
    selectedConflictId,
    selectedReview,
    selectedRunId,
    setViewMode,
    shell,
    showBases,
    sourcePermissionTags,
    sources,
    systemHint,
    taskCenterVisible,
    traceLoading,
    traceVisible,
    updateBase,
    uploadReset,
    uploading,
  }
}
