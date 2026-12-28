import { describe, it, expect, vi, beforeEach } from 'vitest'
import { useNotebook } from '@/api/notebook'
const state = vi.hoisted(() => ({
  request: vi.fn(), ask: vi.fn(), family: 9, allow: true, hide: undefined as undefined | (() => void)
}))
vi.mock('@/utils/request', () => ({ request: state.request }))
vi.mock('@/utils/sensitiveConsent', () => ({ askModal: state.ask }))
vi.mock('@/utils/featureSwitch', () => ({ entryOn: () => state.allow, loadFeatureSwitches: async () => {} }))
vi.mock('@/utils/family', () => ({ getCurrentFamilyId: () => state.family, getAccountId: () => 3 }))
vi.mock('@dcloudio/uni-app', () => ({ onShow: vi.fn(), onHide: (fn: () => void) => { state.hide = fn }, onUnload: vi.fn() }))
describe('咕嘟记忆和创作', () => {
  beforeEach(() => {
    state.family = 9
    state.allow = true
    state.ask.mockReset()
    state.request.mockReset().mockResolvedValueOnce({ family: '9', enabled: true, owner: false, cloud: true })
      .mockResolvedValueOnce([{ id: 5, version: 1, body: '少糖' }])
  })
  it('取消授权不发送，确认后绑定家庭且禁止自动重放', async () => {
    const n = useNotebook('DRAFT',vi.fn())
    await n.reload()
    state.ask.mockResolvedValueOnce(false)
    await n.act('create',{confirmed:true},'发给千问？')
    expect(state.request).toHaveBeenCalledTimes(2)
    state.ask.mockResolvedValueOnce(true)
    state.request.mockRejectedValueOnce(new Error())
    await n.act('create',{confirmed:true},'发给千问？')
    expect(state.request).toHaveBeenCalledTimes(3)
    expect(state.request).toHaveBeenLastCalledWith(expect.objectContaining({
      noReplay:true,method:'POST',url:'/agent/notebook/create',header:{'X-Notebook-Family':'9'}
    }))
    expect(n.busy.value).toBe(false)
    expect(n.message.value).toBeTruthy()
  })
  it('确认期间切家不写入并清除正文', async () => {
    const n = useNotebook('PERSONAL',vi.fn())
    await n.reload()
    expect(n.rows.value).toHaveLength(1)
    state.ask.mockImplementationOnce(async () => {state.family = 12; return true})
    await n.act('delete',{id:5},'删除？')
    expect(n.rows.value).toEqual([])
    expect(state.request).toHaveBeenCalledTimes(2)
  })
  it('关闭时不拉取，隐藏后丢弃迟到结果', async () => {
    const n = useNotebook('PERSONAL',vi.fn())
    state.allow = false
    await n.reload()
    expect(state.request).not.toHaveBeenCalled()
    state.allow = true
    await n.reload()
    state.request.mockImplementationOnce(async () => {state.hide?.(); return '迟到'})
    const callback = vi.fn()
    await n.act('advise',{},undefined,callback)
    expect(callback).not.toHaveBeenCalled()
    expect(n.rows.value).toEqual([])
  })
})
