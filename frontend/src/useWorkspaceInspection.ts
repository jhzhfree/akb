import { ref, shallowRef, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getContentUnitDetail,
  getEvidenceDetail,
  getIntegrationCallDetail,
  getKnowledgeObjectDetail,
  getTrace,
  unwrap,
} from './api/knowledge'
import type { EvidenceDetail, IntegrationCallDetail, KnowledgeObjectDetail, QueryCitation, QueryTrace } from './types'

type DetailMode = 'CARD' | 'CLAIM' | 'CHUNK'

function inspection<T>(reportError: (error: unknown) => void) {
  const value = shallowRef<T | null>(null)
  const visible = ref(false)
  const loading = ref(false)
  let activeRequest: symbol | undefined

  async function open(load: () => Promise<T | null>) {
    const request = Symbol()
    activeRequest = request
    value.value = null
    visible.value = true
    loading.value = true
    try {
      const result = await load()
      if (activeRequest === request) value.value = result
    } catch (error) {
      if (activeRequest === request) reportError(error)
    } finally {
      if (activeRequest === request) loading.value = false
    }
  }

  function reset() {
    activeRequest = undefined
    value.value = null
    visible.value = false
    loading.value = false
  }

  return { value, visible, loading, open, reset }
}

export function useWorkspaceInspection(knowledgeBaseId: Ref<number>, err: (error: unknown) => void) {
  const trace = inspection<QueryTrace>(err)
  const apiCall = inspection<IntegrationCallDetail>(err)
  const evidence = inspection<EvidenceDetail>(err)
  const detail = inspection<KnowledgeObjectDetail>(err)
  const detailMode = ref<DetailMode>('CARD')
  const detailCode = ref('')

  function openEvidence(evidenceCode: string) {
    return evidence.open(async () => unwrap(await getEvidenceDetail(knowledgeBaseId.value, evidenceCode), null))
  }

  async function openCitation(citation: QueryCitation) {
    if (citation.evidenceCode) return openEvidence(citation.evidenceCode)
    if (citation.contentUnitId) {
      const { contentUnitId } = citation
      return evidence.open(async () => unwrap(await getContentUnitDetail(knowledgeBaseId.value, contentUnitId), null))
    }
    const type = String(citation.objectType || '').toUpperCase()
    const code = String(citation.objectCode || citation.objectId || '')
    if ((type === 'CARD' || type === 'CLAIM' || type === 'CHUNK') && code) return openDetail(type, code)
    ElMessage.info('该引用暂未返回证据/对象定位标识')
  }

  function openTrace(queryId: string) {
    return trace.open(async () => unwrap(await getTrace(queryId), null))
  }

  function openCallTrace(traceId: string) {
    return apiCall.open(async () => unwrap(await getIntegrationCallDetail(traceId), null))
  }

  function openDetail(mode: DetailMode, code: string) {
    detailMode.value = mode
    detailCode.value = code
    return detail.open(async () => unwrap(await getKnowledgeObjectDetail(knowledgeBaseId.value, mode, code), null))
  }

  function resetInspection() {
    trace.reset()
    apiCall.reset()
    evidence.reset()
    detail.reset()
  }

  return {
    queryTrace: trace.value,
    traceVisible: trace.visible,
    traceLoading: trace.loading,
    apiCallDetail: apiCall.value,
    apiCallVisible: apiCall.visible,
    apiCallLoading: apiCall.loading,
    evidenceDetail: evidence.value,
    evidenceVisible: evidence.visible,
    evidenceLoading: evidence.loading,
    detailVisible: detail.visible,
    detailLoading: detail.loading,
    detailMode,
    detailCode,
    knowledgeDetail: detail.value,
    openEvidence,
    openCitation,
    openTrace,
    openCallTrace,
    openDetail,
    resetInspection,
  }
}
