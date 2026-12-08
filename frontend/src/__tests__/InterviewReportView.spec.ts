import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { ReportVO } from '@/types/api'

const { getReportMock, routerPushMock, routeMock } = vi.hoisted(() => ({
  getReportMock: vi.fn(),
  routerPushMock: vi.fn(),
  routeMock: { params: { id: '42' }, query: { resumeId: '99' } },
}))

vi.mock('vue-router', () => ({
  useRoute: () => routeMock,
  useRouter: () => ({ push: routerPushMock }),
}))

vi.mock('@/api/interview', () => ({
  getReport: getReportMock,
  rebuildReport: vi.fn(),
}))

vi.mock('@/composables/usePolling', async () => {
  const { ref } = await import('vue')
  return {
    usePolling: () => ({
      isFailed: ref(false),
      retry: vi.fn(),
      start: vi.fn(),
      stop: vi.fn(),
    }),
  }
})

import InterviewReportView from '@/views/interview/InterviewReportView.vue'

function readyReport(overrides: Partial<ReportVO> = {}): ReportVO {
  return {
    reportStatus: 2,
    overallScore: 70,
    scoredCount: 3,
    totalCount: 3,
    summary: '本场报告总结。',
    weakPoints: [],
    details: [],
    sessionMeta: { resumeId: null, targetJob: null, createTime: '2026-12-07T10:00:00' },
    headline: null,
    dimensions: null,
    strengths: [],
    improvements: [],
    ...overrides,
  }
}

describe('InterviewReportView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    routeMock.params.id = '42'
    routeMock.query.resumeId = '99'
  })

  it('读取报告失败时停留在报告页并提供重试', async () => {
    getReportMock.mockRejectedValueOnce(new Error('temporary failure'))
      .mockResolvedValueOnce(readyReport())

    const wrapper = mount(InterviewReportView)
    await flushPromises()

    expect(wrapper.text()).toContain('暂时无法读取报告')
    expect(routerPushMock).not.toHaveBeenCalled()

    const retryButton = wrapper.findAll('button').find((button) => button.text().includes('重试读取'))
    expect(retryButton).toBeDefined()
    await retryButton!.trigger('click')
    await flushPromises()

    expect(getReportMock).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('暂时无法读取报告')
  })

  it('sessionMeta 明确无简历时再面不会沿用 URL 中的简历', async () => {
    getReportMock.mockResolvedValueOnce(readyReport())
    const wrapper = mount(InterviewReportView)
    await flushPromises()

    const repeatButton = wrapper.findAll('button').find((button) => button.text().includes('再面一次'))
    expect(repeatButton).toBeDefined()
    await repeatButton!.trigger('click')

    expect(routerPushMock).toHaveBeenCalledWith({ path: '/interviews/new', query: {} })
  })

  it('再面使用报告快照中的简历 ID', async () => {
    getReportMock.mockResolvedValueOnce(readyReport({
      sessionMeta: { resumeId: 123, targetJob: 'Java 后端工程师', createTime: '2026-12-07T10:00:00' },
    }))
    const wrapper = mount(InterviewReportView)
    await flushPromises()

    const repeatButton = wrapper.findAll('button').find((button) => button.text().includes('再面一次'))
    expect(repeatButton).toBeDefined()
    await repeatButton!.trigger('click')

    expect(routerPushMock).toHaveBeenCalledWith({
      path: '/interviews/new',
      query: { resumeId: '123' },
    })
  })

  it('旧报告缺少维度数据时不误称样本不足', async () => {
    getReportMock.mockResolvedValueOnce(readyReport({ scoredCount: 4 }))
    const wrapper = mount(InterviewReportView)
    await flushPromises()

    expect(wrapper.text()).toContain('这份历史报告未保存多维评分数据。')
    expect(wrapper.text()).not.toContain('已评分主问题不足3道')
  })
})
