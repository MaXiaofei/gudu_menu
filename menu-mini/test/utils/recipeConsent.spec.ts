import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useRecipeConsent } from '@/pkg-family/parts/recipeConsent'
import { getRecipeConsent, confirmRecipeConsent, revokeRecipeConsent } from '@/api/recipeConsent'

vi.mock('@/api/recipeConsent', () => ({
  getRecipeConsent: vi.fn(), confirmRecipeConsent: vi.fn(), revokeRecipeConsent: vi.fn(),
}))
const notice = { familyId: 1, enabled: true, version: 2, noticeVersion: 'v1', expiresAt: '2026-12-30T12:00:00', canManage: true, confirmation: 'secret', disclosure: '说明', durationDays: 30 }
beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(getRecipeConsent).mockResolvedValue(notice)
})
describe('家庭授权管理', () => {
  it('确认前重读告知，列表不保留凭证，取消不写入', async () => {
    const ask = vi.fn().mockResolvedValue(false)
    const c = useRecipeConsent(() => 1, () => '我家', () => true, ask)
    await c.load()
    expect(c.status.value?.confirmation).toBeNull()
    await c.act()
    expect(getRecipeConsent).toHaveBeenCalledTimes(3)
    expect(confirmRecipeConsent).not.toHaveBeenCalled()
  })
  it('关停仍可撤回，不能续期', async () => {
    const c = useRecipeConsent(() => 1, () => '我家', () => false, vi.fn().mockResolvedValue(true))
    await c.load()
    await c.act()
    expect(confirmRecipeConsent).not.toHaveBeenCalled()
    await c.act(true)
    expect(revokeRecipeConsent).toHaveBeenCalledWith(2)
  })
  it('非主理人不能操作', async () => {
    vi.mocked(getRecipeConsent).mockResolvedValue({ ...notice, canManage: false, confirmation: null })
    const ask = vi.fn()
    const c = useRecipeConsent(() => 1, () => '我家', () => true, ask)
    await c.load()
    await c.act()
    await c.act(true)
    expect(ask).not.toHaveBeenCalled()
  })
  it('切换家庭后丢弃迟到响应', async () => {
    let family = 1
    let resolve!: (value: typeof notice) => void
    vi.mocked(getRecipeConsent).mockReturnValueOnce(new Promise(r => { resolve = r }))
    const c = useRecipeConsent(() => family, () => '我家', () => true, vi.fn())
    const pending = c.load()
    family = 2
    vi.mocked(getRecipeConsent).mockResolvedValue({ ...notice, familyId: 2 })
    await c.load()
    resolve({ ...notice, version: 1 })
    await pending
    expect(c.status.value?.version).toBe(2)
  })
  it('确认期间切换家庭不提交', async () => {
    let family = 1
    const c = useRecipeConsent(() => family, () => '我家', () => true, async () => { family = 2; return true })
    await c.load()
    await c.act()
    expect(confirmRecipeConsent).not.toHaveBeenCalled()
  })
})

describe('告知变更保护', () => {
  it.each([
    { familyId: 2 }, { version: 3 }, { enabled: false }, { durationDays: 1 },
    { disclosure: '' }, { noticeVersion: '' }, { confirmation: null }, { expiresAt: 'invalid' },
  ])('重新读取无效或变化时不确认 %j', async (change) => {
    const ask = vi.fn().mockResolvedValue(true)
    const c = useRecipeConsent(() => 1, () => '我家', () => true, ask)
    await c.load()
    vi.mocked(getRecipeConsent).mockResolvedValueOnce({ ...notice, ...change })
    await c.act()
    expect(ask).not.toHaveBeenCalled()
    expect(confirmRecipeConsent).not.toHaveBeenCalled()
  })
  it('续期展示家庭、期限和启用限制', async () => {
    const ask = vi.fn().mockResolvedValue(true)
    const c = useRecipeConsent(() => 1, () => '我家', () => true, ask)
    await c.load()
    await c.act()
    expect(ask).toHaveBeenCalledWith('续期授权', expect.stringContaining('我家'), '确认续期')
    expect(ask.mock.calls[0][1].split('\n')).toHaveLength(3)
    expect(ask.mock.calls[0][1]).toContain('30 天')
    expect(ask.mock.calls[0][1]).toContain('授权不代表服务已经启用')
  })
})
