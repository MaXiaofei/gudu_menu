import "@/utils/request"
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { __testUni } from '../setup'
import {
  anyAiEnabled, canSendFor, entryOn, featureCover, featureState, featureStatus,
  loadFeatureSwitches, noteSuspendedCode, restoreFeatureSwitches, FEATURE_CACHE_KEY,
  type FeatureName,
} from '@/utils/featureSwitch'
import { syncAgentTab } from '@/utils/theme'

const names: FeatureName[] = ['agentChat', 'cookAsk', 'vision', 'mealPlan', 'estimate', 'postText']
const reply = (data: unknown) => vi.mocked(__testUni.mocks.request).mockResolvedValueOnce({
  statusCode: 200, data: { code: 0, msg: 'ok', data },
} as any)
beforeEach(() => {
  __testUni.resetStorage()
  featureState.known = featureState.verified = featureState.aiMaster = featureState.failed = false
  vi.mocked(__testUni.mocks.request).mockReset()
  ;(globalThis as any).uni.setTabBarStyle = vi.fn()
  ;(globalThis as any).uni.setTabBarItem = vi.fn()
})

describe('总控与各类别组合', () => {
  for (let mask = 0; mask < 64; mask++) {
    for (const master of [false, true]) {
      it(`组合 ${mask} 总控 ${master}`, async () => {
        const values = Object.fromEntries(names.map((n, i) => [n, !!(mask & (1 << i))])) as Record<FeatureName, boolean>
        reply({ aiMaster: master, ...values })
        await loadFeatureSwitches()
        for (const n of names) expect(entryOn(n)).toBe(master && values[n])
        expect(anyAiEnabled()).toBe(master && mask !== 0)
        expect(canSendFor({ page: 'cook_mode' })).toBe(master && values.agentChat && values.cookAsk)
        __testUni.setStorage('token', 't')
        expect(syncAgentTab()).toBe(master && values.agentChat ? 'agent' : 'recommend')
      })
    }
  }
  it('旧缓存和旧服务端不能开启智能入口', async () => {
    __testUni.setStorage(FEATURE_CACHE_KEY, { agentChat: true, cookAsk: true, vision: true, mealPlan: true })
    restoreFeatureSwitches()
    expect(entryOn('agentChat')).toBe(false)
    reply({ agentChat: true, cookAsk: true, vision: true, mealPlan: true })
    await loadFeatureSwitches()
    expect(entryOn('agentChat')).toBe(false)
    expect(featureCover('agentChat')).toBe('paused')
    expect(anyAiEnabled()).toBe(true)
  })
  it('刷新失败关闭，恢复时保留子项', async () => {
    const values = { aiMaster: true, agentChat: true, vision: false }
    reply(values)
    await loadFeatureSwitches()
    expect(entryOn('agentChat')).toBe(true)
    vi.mocked(__testUni.mocks.request).mockRejectedValueOnce(new Error('offline'))
    await loadFeatureSwitches()
    expect(entryOn('agentChat')).toBe(false)
    reply(values)
    await loadFeatureSwitches()
    expect(entryOn('agentChat')).toBe(true)
    expect(entryOn('vision')).toBe(false)
  })
  it('暂停码丢弃在途旧开响应', async () => {
    let resolve!: (r: any) => void
    vi.mocked(__testUni.mocks.request).mockImplementationOnce(() => new Promise(r => { resolve = r }) as any)
    const pending = loadFeatureSwitches()
    noteSuspendedCode(5032)
    resolve({ statusCode: 200, data: { code: 0, data: { aiMaster: true, agentChat: true } } })
    await pending
    expect(entryOn('agentChat')).toBe(false)
  })
  it('六类暂停码分别关闭对应入口', async () => {
    reply({ aiMaster: true, ...Object.fromEntries(names.map(n => [n, true])) })
    await loadFeatureSwitches()
    names.forEach((n, i) => {
      expect(noteSuspendedCode(5032 + i)).toBe(true)
      expect(featureStatus[n]).toBe(false)
    })
    expect(names.every(n => !entryOn(n))).toBe(true)
  })
  it('请求卡住时超时关闭，后续轮询仍可恢复', async () => {
    vi.useFakeTimers()
    try {
      reply({ aiMaster: true, agentChat: true })
      await loadFeatureSwitches()
      vi.mocked(__testUni.mocks.request).mockImplementationOnce(() => new Promise(() => {}) as any)
      const pending = loadFeatureSwitches()
      await vi.advanceTimersByTimeAsync(8001)
      await pending
      expect(entryOn('agentChat')).toBe(false)
      reply({ aiMaster: true, agentChat: true })
      await loadFeatureSwitches()
      expect(entryOn('agentChat')).toBe(true)
    } finally { vi.useRealTimers() }
  })
  it('5032 立即隐藏全部入口，确认后仅恢复服务端允许项', async () => {
    reply({ aiMaster: true, agentChat: true, vision: true })
    await loadFeatureSwitches()
    let resolve!: (r: any) => void
    vi.mocked(__testUni.mocks.request).mockImplementationOnce(() => new Promise(r => { resolve = r }) as any)
    noteSuspendedCode(5032)
    expect(entryOn('agentChat')).toBe(false)
    expect(entryOn('vision')).toBe(false)
    resolve({ statusCode: 200, data: { code: 0, data: { aiMaster: true, agentChat: false, vision: true } } })
    await new Promise(r => setTimeout(r, 0))
    expect(entryOn('agentChat')).toBe(false)
    expect(entryOn('vision')).toBe(true)
  })

})
