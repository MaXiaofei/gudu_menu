import { describe, expect, it } from 'vitest'
import type { FeatureSwitchState } from '@/api/featureSwitch'
import { buildMatrix, miniAiMaster, platformBatchCopy, platformUpdate } from './featureSwitch'

const master = (enabled: boolean): FeatureSwitchState => ({
  category: 'aiMaster', key: 'ai.master.enabled.mp', platform: 'mp', enabled, label: '小程序智能功能',
  reason: null, updatedAt: null, updatedBy: null, updatedByName: null, recentChanges: [],
})

describe('小程序紧急关停与恢复', () => {
  const off: FeatureSwitchState = { ...master(false), category: 'vision', key: 'ai.vision.enabled.mp', label: '拍照识别' }
  const other: FeatureSwitchState = { ...off, key: 'ai.vision.enabled.app', platform: 'app', enabled: true }
  it('只收到总开关状态时，保留此前停用的子项和其他端', () => {
    const paused = platformUpdate([off, other, master(true)], [master(false)], 'mp', false)
    expect(miniAiMaster(paused)?.enabled).toBe(false)
    const restored = platformUpdate(paused, [master(true)], 'mp', true)
    expect(miniAiMaster(restored)?.enabled).toBe(true)
    expect(buildMatrix(restored)).toEqual([{ category: 'vision', label: '拍照识别', mp: off, app: other }])
  })
  it('旧后台缺总控、重复状态和未确认的响应均不能显示为恢复成功', () => {
    expect(miniAiMaster([off])).toBeNull()
    expect(miniAiMaster([master(true),master(false)])).toBeNull()
    expect(() => platformUpdate([master(false)], [off], 'mp', true)).toThrow()
    expect(() => platformUpdate([master(false)], [master(false)], 'mp', true)).toThrow()
    expect(() => platformUpdate([master(false)], [master(true),other], 'mp', true)).toThrow()
  })
  it('总控操作不能夹带覆盖其他端或子项的回执', () => {
    const current = [master(true), off, other]
    for (const extra of [{ ...other, platform: 'mp' as const, enabled: false }, { ...off, enabled: true }]) {
      expect(() => platformUpdate(current, [master(false), extra], 'mp', false)).toThrow()
      expect(current).toEqual([master(true), off, other])
    }
  })
  it('恢复文案说明仍然关闭的子项和已撤销的家庭不会自动启用', () => {
    expect(platformBatchCopy('mp',true).message).toMatch(/原.*设置/)
    expect(platformBatchCopy('mp',true).message).toContain('撤回')
    expect(platformBatchCopy('mp',false).message).toContain('模型')
  })
})
