/**
 * knowledge 域 API（合同08 / 合同08增补：个人资料列表与按资料 RAG 问答）。
 * 注意：/ai/kb/ask 必须附 knowledgeBaseId；不允许从个人资料问答静默退回共享题池。
 */
import http from './http'
import type { KnowledgeAskVO, KnowledgeDocumentVO, PageVO, Result } from '@/types/api'

export async function pageKnowledgeDocuments(params: {
  page: number
  size: number
  keyword?: string
  category?: string
  status?: KnowledgeDocumentVO['status']
}): Promise<PageVO<KnowledgeDocumentVO>> {
  const res = await http.get<Result<PageVO<KnowledgeDocumentVO>>>('/knowledge-base/documents/page', {
    params,
  })
  return res.data.data
}

export async function uploadKnowledgeDocument(file: File, category?: string): Promise<KnowledgeDocumentVO> {
  const form = new FormData()
  form.append('file', file)
  if (category) form.append('category', category)
  const res = await http.post<Result<KnowledgeDocumentVO>>('/knowledge-base/documents', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 60000,
  })
  return res.data.data
}

export async function deleteKnowledgeDocument(id: number): Promise<void> {
  await http.delete<Result<null>>(`/knowledge-base/documents/${id}`)
}

export async function retryKnowledgeDocument(id: number): Promise<KnowledgeDocumentVO> {
  const res = await http.post<Result<KnowledgeDocumentVO>>(`/knowledge-base/documents/${id}/retry`)
  return res.data.data
}

export async function downloadKnowledgeDocument(id: number, fileName: string): Promise<void> {
  const res = await http.get(`/knowledge-base/documents/${id}/file`, {
    responseType: 'blob',
    timeout: 60000,
  })
  const blob = res.data as Blob
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export async function askKnowledgeDocument(
  question: string,
  knowledgeBaseId: number,
): Promise<KnowledgeAskVO> {
  const res = await http.post<Result<KnowledgeAskVO>>(
    '/ai/kb/ask',
    { question, knowledgeBaseId },
    { timeout: 90000 },
  )
  return res.data.data
}
