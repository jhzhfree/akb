import { computed, onUnmounted, ref, type Ref } from 'vue'
import { ElMessage, type UploadFile } from 'element-plus'
import {
  cancelBatch as cancelBatchRequest,
  getBatchStatus,
  getDocuments,
  getIngestionRun,
  getIngestionRuns,
  getSourcePreview,
  getSources,
  listBatches,
  retryBatch as retryBatchRequest,
  unwrap,
  uploadDocument,
  uploadDocuments,
} from './api/knowledge'
import type {
  BatchIngestStatus,
  IngestionRun,
  IngestionRunDetail,
  KnowledgeDocument,
  KnowledgeSource,
  SourcePreview,
} from './types'
import { errorMessage } from './utils/feedback'

export function useWorkspaceIngestion(
  knowledgeBaseId: Ref<number>,
  failure: Ref<string>,
  loadOverview: () => Promise<void>,
  err: (error: unknown, fallback?: string) => void,
) {
  const sources = ref<KnowledgeSource[]>([])
  const documents = ref<KnowledgeDocument[]>([])
  const file = ref<File | null>(null)
  const authority = ref(0.85)
  const sourcePermissionTags = ref('')

  const runs = ref<IngestionRun[]>([]),
    runDetail = ref<IngestionRunDetail | null>(null),
    selectedRunId = ref<number | null>(null)

  /** 源文件预览：选中资料后单独加载，失败只在页面内提示，不打断摄入流程。 */
  const preview = ref<SourcePreview | null>(null),
    previewLoading = ref(false),
    previewError = ref(''),
    previewId = ref<number | null>(null)
  /** 摄入实时跟踪：上传是一个长请求，轮询让 Source→Parse→Persist→Extract 的日志逐条展开。 */
  const ingestLive = ref(false),
    ingestStage = ref(''),
    ingestMessage = ref('')
  let liveTimer: ReturnType<typeof setInterval> | undefined
  let liveBaseline = 0,
    liveBusy = false

  const uploading = ref(false)

  /**
   * 上传复位令牌：一次摄入结束后自增，摄入面板收到后清空 el-upload 内部文件列表。
   * 面板已下沉到模块页面内部，App 拿不到组件实例，改用令牌广播（limit=1 时否则无法继续选文件）。
   */
  const uploadReset = ref(0)

  /**
   * 批量接入状态：单文件上传是同步请求（等一次返回结果），
   * 多文件走批次——后端异步执行，这里持有批次视图并轮询到终态，
   * 期间批次卡片显示每个文件的成功/失败，避免「点了没反应」的黑盒。
   */
  const batchStatus = ref<BatchIngestStatus | null>(null)
  let batchTimer: ReturnType<typeof setInterval> | undefined
  const batchRunning = computed(() => batchStatus.value?.status === 'RUNNING')
  let scopeRevision = 0

  function requestScope() {
    const revision = scopeRevision
    const baseId = knowledgeBaseId.value
    return { baseId, isCurrent: () => revision === scopeRevision && baseId === knowledgeBaseId.value }
  }

  function pick(f: UploadFile) {
    file.value = f.raw || null
  }
  function remove() {
    file.value = null
  }

  /** 任务列表：顶栏红点需要失败任务数，因此登录后即加载一次。 */
  async function loadTasks() {
    const scope = requestScope()
    try {
      const rows = unwrap(await getIngestionRuns(scope.baseId), runs.value)
      if (scope.isCurrent()) runs.value = rows
    } catch {
      /* 任务列表失败不影响主流程 */
    }
  }
  async function loadData() {
    const scope = requestScope()
    const r = await Promise.allSettled([
      getSources(scope.baseId),
      getDocuments(scope.baseId),
      getIngestionRuns(scope.baseId),
    ])
    if (!scope.isCurrent()) return
    if (r[0].status === 'fulfilled') sources.value = unwrap(r[0].value, [])
    if (r[1].status === 'fulfilled') documents.value = unwrap(r[1].value, [])
    if (r[2].status === 'fulfilled') {
      runs.value = unwrap(r[2].value, [])
      if (runs.value.length && !selectedRunId.value) await selectRun(runs.value[0].id)
    }
    if (scope.isCurrent()) void resumeBatch()
  }
  /**
   * 刷新后接续仍在跑的批次：批量会持续好几分钟，
   * 重载页面后进度若凭空消失，用户大概率会再提交一次同一批文件。
   */
  async function resumeBatch() {
    if (batchStatus.value || batchTimer !== undefined) return
    const scope = requestScope()
    try {
      const running = unwrap(await listBatches(scope.baseId, 5), []).find(
        (item) => item.status === 'RUNNING',
      )
      if (!scope.isCurrent() || !running || batchStatus.value) return
      batchStatus.value = running
      startBatchWatch()
    } catch {
      /* 恢复监视只是增强：拿不到批次回归普通使用，不该弹错打扰 */
    }
  }
  async function selectRun(id: number) {
    const scope = requestScope()
    selectedRunId.value = id
    try {
      const detail = unwrap(await getIngestionRun(id), null)
      if (scope.isCurrent() && selectedRunId.value === id) runDetail.value = detail
    } catch (e) {
      if (scope.isCurrent() && selectedRunId.value === id) err(e)
    }
  }
  /** 文档重跑结束后：状态、Chunk revision 与运行日志都已变化，一并刷新。 */
  async function reloadAfterRetry() {
    try {
      await Promise.all([loadData(), loadOverview()])
    } catch (e) {
      err(e, '刷新失败')
    }
  }
  /** 拉取最新一次运行的阶段与事件；基线之前的运行属于历史，不参与跟踪。 */
  async function pollLiveRun() {
    const scope = requestScope()
    const list = unwrap(await getIngestionRuns(scope.baseId), runs.value)
    if (!scope.isCurrent() || !ingestLive.value) return
    runs.value = list
    const run = list.find((v) => v.id > liveBaseline)
    if (!run) return
    selectedRunId.value = run.id
    const detail = unwrap(await getIngestionRun(run.id), null)
    if (!scope.isCurrent() || !detail || selectedRunId.value !== run.id) return
    runDetail.value = detail
    ingestStage.value = detail.currentStage || ''
    const last = detail.events[detail.events.length - 1]
    ingestMessage.value = last ? String(last.message || last.eventType) : ''
  }
  function stopLive() {
    if (liveTimer !== undefined) {
      clearInterval(liveTimer)
      liveTimer = undefined
    }
    liveBusy = false
    ingestLive.value = false
  }
  async function startLive() {
    stopLive()
    const scope = requestScope()
    const before = unwrap(await getIngestionRuns(scope.baseId), [])
    if (!scope.isCurrent()) return
    liveBaseline = before.length ? Math.max(...before.map((v) => v.id)) : 0
    ingestLive.value = true
    ingestStage.value = ''
    ingestMessage.value = ''
    liveTimer = setInterval(() => {
      if (liveBusy) return
      liveBusy = true
      void pollLiveRun()
        .catch(() => undefined)
        .finally(() => {
          if (scope.isCurrent()) liveBusy = false
        })
    }, 500)
  }
  async function previewSource(id: number) {
    const scope = requestScope()
    const isCurrent = () => scope.isCurrent() && previewId.value === id
    previewId.value = id
    preview.value = null
    previewError.value = ''
    if (!id) return
    previewLoading.value = true
    try {
      const result = unwrap(await getSourcePreview(scope.baseId, id), null)
      if (isCurrent()) preview.value = result
    } catch (e) {
      if (isCurrent()) previewError.value = errorMessage(e, '源文件预览加载失败')
    } finally {
      if (isCurrent()) previewLoading.value = false
    }
  }
  function resetPreview() {
    previewId.value = null
    preview.value = null
    previewError.value = ''
    previewLoading.value = false
  }

  async function upload() {
    const selected = file.value
    if (!selected) return ElMessage.warning('请先选择文件')
    if (uploading.value) return
    const scope = requestScope()
    const sourceAuthority = authority.value
    const tags = sourcePermissionTags.value.split(',').map((tag) => tag.trim()).filter(Boolean)
    uploading.value = true
    failure.value = ''
    // 上传尚未返回 runId，先记录基线运行，随后跟踪本次新建的那一次。
    try {
      await startLive().catch(() => undefined)
      if (!scope.isCurrent()) return
      const d = unwrap(await uploadDocument(scope.baseId, selected, sourceAuthority, tags), {})
      if (!scope.isCurrent()) return
      ElMessage.success(`处理完成：${Number(d.chunkCount || 0)} 个内容块，可继续上传下一个文件`)
      // 复位上传区：清空 el-upload 内部文件列表与已选文件，否则 limit=1 会占着名额无法再选。
      file.value = null
      uploadReset.value++
      selectedRunId.value = Number(d.runId || 0) || null
      await Promise.all([loadData(), loadOverview()])
      if (scope.isCurrent() && selectedRunId.value) await selectRun(selectedRunId.value)
    } catch (e) {
      if (scope.isCurrent()) err(e)
    } finally {
      if (scope.isCurrent() && ingestLive.value) await pollLiveRun().catch(() => undefined)
      if (scope.isCurrent()) {
        stopLive()
        uploading.value = false
      }
    }
  }
  /**
   * 批量上传：一次提交多个文件，后台按队列解析。
   * 单文件仍走上面的同步路径——实时阶段跟踪依赖那一次运行的 runId，
   * 只有多文件才需要批次（若干个文件一个个串行等待会超出请求超时）。
   */
  async function uploadFiles(files: File[]) {
    if (uploading.value) return
    const picked = files.filter(Boolean)
    if (!picked.length) return ElMessage.warning('请先选择文件')
    if (picked.length === 1) {
      file.value = picked[0]
      await upload()
      return
    }
    uploading.value = true
    failure.value = ''
    const scope = requestScope()
    try {
      const uploaded = unwrap(
        await uploadDocuments(
          scope.baseId,
          picked,
          authority.value,
          sourcePermissionTags.value
            .split(',')
            .map((x) => x.trim())
            .filter(Boolean),
        ),
        null,
      )
      if (!scope.isCurrent()) return
      batchStatus.value = uploaded
      ElMessage.success(`已提交 ${batchStatus.value?.fileCount || picked.length} 个文件，正在后台按队列解析`)
      uploadReset.value++
      startBatchWatch()
    } catch (e) {
      if (scope.isCurrent()) err(e)
    } finally {
      if (scope.isCurrent()) uploading.value = false
    }
  }
  function startBatchWatch() {
    stopBatchWatch()
    if (!batchStatus.value) return
    batchTimer = setInterval(() => {
      void watchBatch()
    }, 2000)
    void watchBatch()
  }
  function stopBatchWatch() {
    if (batchTimer !== undefined) {
      clearInterval(batchTimer)
      batchTimer = undefined
    }
  }
  /** 轮询批次状态：终态到达即停止，随后刷新来源/文档/统计。 */
  async function watchBatch() {
    if (!batchStatus.value) return stopBatchWatch()
    const scope = requestScope()
    const { batchCode } = batchStatus.value
    const isCurrent = () => scope.isCurrent() && batchStatus.value?.batchCode === batchCode
    try {
      const data = unwrap(await getBatchStatus(batchCode), null)
      if (!data || !isCurrent()) return
      batchStatus.value = data
      if (data.status !== 'RUNNING') await settleBatch(data)
    } catch (e) {
      if (!isCurrent()) return
      stopBatchWatch()
      err(e, '批量进度查询失败')
    }
  }
  async function settleBatch(data: BatchIngestStatus) {
    const scope = requestScope()
    stopBatchWatch()
    // 列表刷新失败不该掩盖批量结果：进度轮询已给出结论，这里只补足列表展现。
    await Promise.all([loadData(), loadOverview()]).catch(() => undefined)
    if (!scope.isCurrent() || batchStatus.value?.batchCode !== data.batchCode) return
    if (data.failedCount) {
      failure.value =
        `批量接入完成：成功 ${data.succeededCount} 个，失败 ${data.failedCount} 个` +
        `${data.canceledCount ? `，取消 ${data.canceledCount} 个` : ''}；失败项可在批次卡片上一键重跑。`
      ElMessage.warning(`批量完成，${data.failedCount} 个文件解析失败`)
    } else {
      ElMessage.success(`批量完成：${data.succeededCount || data.fileCount} 个文件已生成知识`)
    }
  }
  /** 取消批次：排队的文件不再启动，已在解析的文件会跑完自己的事务。 */
  async function cancelBatch(code: string) {
    const scope = requestScope()
    try {
      await cancelBatchRequest(code)
      const updated = unwrap(await getBatchStatus(code), null)
      if (updated && scope.isCurrent() && batchStatus.value?.batchCode === code) batchStatus.value = updated
    } catch (e) {
      if (scope.isCurrent()) err(e, '取消批次失败')
    }
  }
  /** 重跑批次内的失败文件：成功文件的 Chunk 与引用保持原样。 */
  async function retryBatch(code: string) {
    const scope = requestScope()
    try {
      await retryBatchRequest(code)
      const updated = unwrap(await getBatchStatus(code), null)
      if (!updated || !scope.isCurrent() || batchStatus.value?.batchCode !== code) return
      batchStatus.value = updated
      startBatchWatch()
    } catch (e) {
      if (scope.isCurrent()) err(e, '重跑失败文件失败')
    }
  }

  function resetIngestion() {
    scopeRevision++
    stopLive()
    stopBatchWatch()
    resetPreview()
    file.value = null
    uploading.value = false
    uploadReset.value++
    batchStatus.value = null
    runs.value = []
    runDetail.value = null
    selectedRunId.value = null
    sources.value = []
    documents.value = []
  }

  onUnmounted(() => {
    scopeRevision++
    stopLive()
    stopBatchWatch()
  })

  return {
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
  }
}
