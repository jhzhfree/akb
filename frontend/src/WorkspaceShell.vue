<template>
<div class="kos-shell">
<AppHeader :base-name="activeBase?.name" :visibility="visibilityLabel(activeBase?.visibility)"
  v-model:keyword="globalKeyword" :avatar="avatarText" :display-name="me?.user?.displayName||me?.user?.username"
  :role-title="roleTitle" :logged-in="!!me?.user" :role-accent="roleAccent"
  :view-mode="adminView?'admin':'user'" :can-switch-view="canAdminView" @set-view="setViewMode"
  @switch-base="showBases=true" @search="globalSearch" @logout="doLogout"/>
<div class="kos-body">
<!-- 设计 §1 / §2.2：左侧只放业务一级入口，且不挂任何二级菜单；
     Chunk、Assertion、Graph、Evaluation、凭证等全部进入模块页面内部的 Tab、卡片与抽屉。
     一级入口按业务域分组：工作台（知识概览）/ 知识库（知识生成、知识检索）/ 系统集成（接口服务）。
     系统配置属于低频平台配置，收进侧栏底部的用户工具区（设置图标），不再占用业务导航。 -->
<AppSidebar :groups="navGroups" :active-section="activeSection" :badge="sectionBadge"
  :role-brief="me?.user?roleBrief:''" :role-name="me?.user?roleName:''"
  :user-name="me?.user?(me.user.displayName||me.user.username):''"
  :avatar="avatarText" :role-accent="roleAccent" :can-system="canSystem"
  :actions="roleQuickActions" :logged-in="!!me?.user"
  :system-active="activeSection==='system'" :system-hint="systemHint"
  :environment="environmentLabel" :version="APP_VERSION"
  @enter="enterSection" @enter-system="enterSystem" @go="key=>goto(key)" @logout="doLogout"/>
<main class="kos-main">
  <div v-if="failure" class="mb-3 flex items-start gap-3 rounded-lg border px-4 py-3" style="background:var(--danger-bg);border-color:var(--danger)">
    <span class="text-[13px] leading-5 text-[color:var(--danger)]">⚠</span>
    <div class="min-w-0 flex-1">
      <b class="text-[12px] text-[color:var(--danger)]">操作失败</b>
      <pre class="mt-1 whitespace-pre-wrap break-words font-sans text-[11px] leading-5 text-[color:var(--danger)]">{{failure}}</pre>
    </div>
    <button class="text-[12px] text-[color:var(--danger)] hover:text-[color:var(--danger)]" @click="failure=''">✕</button>
  </div>
  <!-- 主页面顶部的当前知识库栏：所有右侧主页面统一在最上方显示「当前知识库 + 环境 + 索引状态」，
       不再只限于需要知识库上下文的页面——停在哪个页面都能看到、也能一键切换知识库。 -->
  <SpaceContextBar
    :base="activeBase" :environment="environmentLabel" :index="indexState" :loading="contextLoading"
    @switch="showBases=true" @refresh="loadSpaceContext"/>

  <!-- 角色信息（角色名 / 职责说明 / 常用入口）收在侧栏底部用户块里，点用户名展开查看与操作，
       主页面顶部不再叠加横幅，把首屏留给页面自己的内容。 -->

  <!-- 一级入口条：进入「知识概览」后由页面顶部横向切换首页 / 工作台 / 资产浏览 / 版本 / 质量。
       统一放在主内容最上方，页面内部的欢迎区与标题都排在它下面，避免入口条随内容沉到下方。 -->
  <ModuleTabs
    v-if="activeSection==='workbench'" label="知识概览" :leaves="shell.tabs('workbench')" :active="active"
    @select="selectKey"/>

  <!-- 首页：登录后的主页面（原型 dashboard）——数据总览、最近访问的知识库。 -->
  <HomeDashboard
    v-if="active==='home'"
    :bases="bases" :base-stats="baseStats" :recent-ids="recentIds"
    :loading="basesLoading||baseStatsLoading" :can-create="canCreateBase"
    @create="showBases=true" @open-bases="showBases=true" @open-base="openHomeBase"/>

  <!-- 设计 §1：五个一级页面各自内部用 Tab 组织能力，App 只负责选择模块页面。 -->
  <WorkbenchPage
    v-if="activeSection==='workbench'"
    :active="active" :knowledge-base-id="knowledgeBaseId"
    :overview="overview" :capabilities="capabilities"
    :summary="dashboard" :lifecycle="lifecycle" :governance="governance"
    :asset-type="assetType" @update:asset-type="assetType=$event"
    @select="selectKey"/>

  <GeneratePage
    v-else-if="activeSection==='create'"
    :active="active" :knowledge-base-id="knowledgeBaseId"
    :pending-reviews="pendingReviews" :conflicts="conflicts" :assessments="assessments"
    :adjudicating="adjudicating" :regenerating="regenerating"
    :selected-conflict-id="selectedConflictId" :conflict-detail="conflictDetail"
    :conflict-detail-loading="conflictDetailLoading"
    :selected-review="selectedReview" :review-detail="reviewDetail"
    :authority="authority" @update:authority="authority=$event"
    :permission-tags="sourcePermissionTags" @update:permission-tags="sourcePermissionTags=$event"
    :documents="documents" :sources="sources"
    :runs="runs" :run-detail="runDetail" :selected-run-id="selectedRunId"
    :uploading="uploading"
    :ingest-live="ingestLive" :ingest-stage="ingestStage" :ingest-message="ingestMessage"
    :preview="preview" :preview-loading="previewLoading" :preview-error="previewError" :preview-id="previewId"
    :reset-token="uploadReset" :batch-status="batchStatus" :batch-running="batchRunning"
    @select="selectKey"/>

  <SearchPage
    v-else-if="activeSection==='search'"
    :active="active" :knowledge-base-id="knowledgeBaseId"
    :default-query="activeBase?.defaultQuery||''"
    :query="q" @update:query="q=$event"
    :result="result" :asking="asking"
    :history="queryHistory" :history-loading="historyLoading"
    :graph-code="graphCode" @update:graph-code="graphCode=$event"
    :answer-format="answerFormat" @update:answer-format="answerFormat=$event"
    @select="selectKey" @ask="ask" @refresh-history="loadQueryHistory"/>

  <IntegrationPage
    v-else-if="activeSection==='integration'"
    :active="active" :knowledge-base-id="knowledgeBaseId" :bases="bases"
    @select="selectKey"/>

  <SystemPage
    v-else
    :active="active" :knowledge-base-id="knowledgeBaseId" :base-name="activeBase?.name||''"
    :bases="bases" :overview="overview"
    :acl-subjects="aclSubjects" :acl-roles="aclRoles" :acl-changes="aclChanges" :acl-audits="aclAudits"
    :change-total="changeTotal" :change-page="changePage" :change-size="changeSize"
    :audit-total="auditTotal" :audit-page="auditPage" :audit-size="auditSize"
    :can-manage-users="!!me?.canManageUsers&&adminView"
    @select="selectKey" @acl-change="changeAcl" @acl-log-page="p=>onAclLogPage(p.which,p.page,p.size)"
    @select-base="selectBase" @create-base="showBases=true" @refresh="loadOverview"/>

  <!-- 版本与授权信息：所有主页面共用同一条底部说明，侧栏不再单独放版本号。 -->
  <AppFooter :product-version="APP_VERSION" :environment="environmentLabel"/>
</main>
</div>
<KnowledgeBaseDialog
  :visible="showBases" :bases="bases" :groups="groups" :active-id="knowledgeBaseId"
  :can-manage="canCreateBase" :current-user-id="me?.user?.id??null"
  @close="showBases=false" @select="selectBase" @create="createBase" @update="updateBase"/>
<TaskCenterDrawer v-model:visible="taskCenterVisible" :knowledge-base-id="knowledgeBaseId"
  @navigate="navigate" @open-run="openRun"/>
<KnowledgeDetailWorkspace
    :visible="detailVisible"
    :mode="detailMode"
    :code="detailCode"
    :detail="knowledgeDetail"
    :loading="detailLoading"
    @close="detailVisible=false"
    @open-graph="openGraph"
    @open-evidence="openEvidence"/>
<QueryTracePanel :visible="traceVisible" :trace="queryTrace" :loading="traceLoading"
  @close="traceVisible=false" @open-candidate="openCitation"/>
<ApiCallTracePanel :visible="apiCallVisible" :detail="apiCallDetail" :loading="apiCallLoading"
  @close="apiCallVisible=false"/>
<EvidenceViewer :visible="evidenceVisible" :detail="evidenceDetail" :loading="evidenceLoading" @close="evidenceVisible=false"/>
</div>
</template>
<script setup lang="ts">
import { toRef } from 'vue'
import { visibilityLabel, type AuthMe, type UserGroupRow } from './types'
import { APP_VERSION } from './version'
import { useWorkspaceShell } from './useWorkspaceShell'
import TaskCenterDrawer from './components/TaskCenterDrawer.vue'
import SpaceContextBar from './components/SpaceContextBar.vue'
import AppHeader from './components/AppHeader.vue'
import AppSidebar from './components/AppSidebar.vue'
import AppFooter from './components/AppFooter.vue'
import KnowledgeBaseDialog from './components/KnowledgeBaseDialog.vue'
import KnowledgeDetailWorkspace from './components/KnowledgeDetailWorkspace.vue'
import QueryTracePanel from './components/QueryTracePanel.vue'
import ApiCallTracePanel from './components/ApiCallTracePanel.vue'
import EvidenceViewer from './components/EvidenceViewer.vue'
import HomeDashboard from './components/HomeDashboard.vue'
import ModuleTabs from './components/ModuleTabs.vue'
import WorkbenchPage from './components/WorkbenchPage.vue'
import GeneratePage from './components/GeneratePage.vue'
import SearchPage from './components/SearchPage.vue'
import IntegrationPage from './components/IntegrationPage.vue'
import SystemPage from './components/SystemPage.vue'

const props = defineProps<{ me: AuthMe | null; groups: UserGroupRow[] }>()
const emit = defineEmits<{ logout: [] }>()
const doLogout = () => emit('logout')
const {
    active, activeBase, activeSection, adminView, apiCallDetail, apiCallLoading, apiCallVisible,
    ask, asking, answerFormat, assetType, auditPage, auditSize, auditTotal, authority, avatarText,
    bases, baseStats, basesLoading, baseStatsLoading, batchStatus, batchRunning, canAdminView, canCreateBase,
    canSystem, capabilities, changeAcl, changePage, changeSize, changeTotal, aclAudits, aclChanges, aclRoles,
    aclSubjects, adjudicating, conflicts, conflictDetail, conflictDetailLoading, contextLoading, createBase,
    dashboard, detailCode, detailLoading, detailMode, detailVisible, documents, enterSection, enterSystem,
    environmentLabel, evidenceDetail, evidenceLoading, evidenceVisible, failure, globalKeyword, globalSearch,
    goto, governance, graphCode, historyLoading, indexState, ingestLive, ingestMessage, ingestStage, knowledgeBaseId,
    knowledgeDetail, lifecycle, loadOverview, loadQueryHistory, loadSpaceContext, navGroups, navigate, onAclLogPage,
    openCitation, openEvidence, openGraph, openHomeBase, openRun, overview, pendingReviews, assessments,
    preview, previewError, previewId, previewLoading, q, queryHistory, queryTrace, recentIds, regenerating, result,
    reviewDetail, roleAccent, roleBrief, roleName, roleQuickActions, roleTitle, runDetail, runs, sectionBadge,
    selectBase, selectKey, selectedConflictId, selectedReview, selectedRunId, setViewMode, shell, showBases,
    sourcePermissionTags, sources, systemHint, taskCenterVisible, traceLoading, traceVisible, updateBase,
    uploadReset, uploading
} = useWorkspaceShell(toRef(props, 'me'))
</script>
