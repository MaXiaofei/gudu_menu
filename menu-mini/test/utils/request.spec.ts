import { describe, it, expect, vi, beforeEach } from 'vitest'
import { __testUni } from '../setup'
import { resetPromptState } from '@/utils/guest'
import { request, BASE } from '@/utils/request'

// utils/request：统一解包 R{code,msg,data}。
// 401 清 token+reLaunch；code!=0 toast+抛错；正常返 data。
// uni.* 由 setup.ts 全局 mock。
describe('utils/request', () => {
  beforeEach(() => {
    __testUni.resetStorage()
    vi.mocked(__testUni.mocks.reLaunch).mockClear()
    vi.mocked(__testUni.mocks.showModal).mockClear()
    resetPromptState()
    vi.mocked(__testUni.mocks.showToast).mockClear()
    vi.mocked(__testUni.mocks.request).mockReset()
  })

  it('code==0 → 返回 data', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 0, msg: 'ok', data: { id: 1 } },
      statusCode: 200,
    } as any)

    const r = await request({ url: '/x', method: 'GET' })

    expect(r).toEqual({ id: 1 })
    // 请求头带 Authorization（空 token 时不带，但 header 仍构造）
    expect(__testUni.mocks.request).toHaveBeenCalledWith(
      expect.objectContaining({
        url: BASE + '/x',
        header: expect.any(Object),
      }),
    )
  })

  it('有 token 时请求头带 Authorization', async () => {
    __testUni.setStorage('token', 'tok123')
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 0, data: null },
      statusCode: 200,
    } as any)

    await request({ url: '/y', method: 'GET' })

    expect(__testUni.mocks.request).toHaveBeenCalledWith(
      expect.objectContaining({
        header: expect.objectContaining({ Authorization: 'tok123' }),
      }),
    )
  })

  it('code==401（有 token 失效）→ 清 token + 提示登录（不自动跳）+ reject', async () => {
    __testUni.setStorage('token', 'abc')
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 401, msg: '未登录' },
      statusCode: 200,
    } as any)

    await expect(request({ url: '/x', method: 'GET' })).rejects.toThrow('未登录')
    expect(__testUni.getStorage('token')).toBeUndefined()
    expect(__testUni.mocks.reLaunch).not.toHaveBeenCalled()
    expect(__testUni.mocks.showModal).toHaveBeenCalled()
  })

  it('游客 401：动作类请求提示登录；silent 请求静默；不弹报错 toast、不跳登录页', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({ data: { code: 401, msg: '未登录' }, statusCode: 200 } as any)
    await expect(request({ url: '/x', method: 'GET', silent: true })).rejects.toThrow('未登录')
    expect(__testUni.mocks.showModal).not.toHaveBeenCalled()
    await expect(request({ url: '/x', method: 'POST' })).rejects.toThrow('未登录')
    expect(__testUni.mocks.showModal).toHaveBeenCalledTimes(1)
    expect(__testUni.mocks.showToast).not.toHaveBeenCalled()
    expect(__testUni.mocks.reLaunch).not.toHaveBeenCalled()
  })

  it('其它非 0 code → toast + reject', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 500, msg: '服务器错误' },
      statusCode: 200,
    } as any)

    await expect(request({ url: '/x', method: 'GET' })).rejects.toThrow('服务器错误')
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith(
      expect.objectContaining({ title: '服务器错误', icon: 'none' }),
    )
    // 未登录场景才 reLaunch，业务错误不 reLaunch
    expect(__testUni.mocks.reLaunch).not.toHaveBeenCalled()
  })

  it('url 拼接 /gudu 前缀', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 0, data: null },
      statusCode: 200,
    } as any)

    await request({ url: '/auth/login', method: 'POST' })

    expect(__testUni.mocks.request).toHaveBeenCalledWith(
      expect.objectContaining({ url: BASE + '/auth/login' }),
    )
  })
})

// S14：登录校验开启后 403/429/网络异常的统一提示
describe('utils/request 错误码提示', () => {
  beforeEach(() => {
    __testUni.resetStorage()
    vi.mocked(__testUni.mocks.reLaunch).mockClear()
    vi.mocked(__testUni.mocks.showToast).mockClear()
    vi.mocked(__testUni.mocks.request).mockReset()
  })

  it('默认带 15s timeout，调用方可覆盖', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({ data: { code: 0, data: 1 }, statusCode: 200 } as any)
    await request({ url: '/x', method: 'GET' })
    expect(__testUni.mocks.request).toHaveBeenLastCalledWith(expect.objectContaining({ timeout: 15000 }))
    await request({ url: '/x', method: 'GET', timeout: 60000 })
    expect(__testUni.mocks.request).toHaveBeenLastCalledWith(expect.objectContaining({ timeout: 60000 }))
  })

  it('code==403 → toast 服务端 msg，不清 token、不跳登录', async () => {
    __testUni.setStorage('token', 'abc')
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 403, msg: '无权操作该家庭数据' },
      statusCode: 200,
    } as any)
    await expect(request({ url: '/x', method: 'GET' })).rejects.toThrow('无权操作该家庭数据')
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith({ title: '无权操作该家庭数据', icon: 'none' })
    expect(__testUni.getStorage('token')).toBe('abc')
    expect(__testUni.mocks.reLaunch).not.toHaveBeenCalled()
  })

  it('code==429 → toast「操作太频繁，请稍后再试」', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 429, msg: 'Too Many Requests' },
      statusCode: 200,
    } as any)
    await expect(request({ url: '/x', method: 'POST' })).rejects.toThrow()
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith({ title: '操作太频繁，请稍后再试', icon: 'none' })
  })

  it('code==429 且后端给了中文提示（次数用完）→ 原样 toast，不说太频繁', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 429, msg: '今日拍照识别次数已用完，明天再试' },
      statusCode: 200,
    } as any)
    await expect(request({ url: '/vision/jobs', method: 'POST' })).rejects.toThrow('今日拍照识别次数已用完，明天再试')
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith({ title: '今日拍照识别次数已用完，明天再试', icon: 'none' })
  })

  it('code==453（全站今日额度用完）→ toast 后端提示', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 453, msg: 'AI 服务今日额度已用完，明天自动恢复' },
      statusCode: 200,
    } as any)
    await expect(request({ url: '/ai/menu/recommend', method: 'POST' })).rejects.toThrow('AI 服务今日额度已用完，明天自动恢复')
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith({ title: 'AI 服务今日额度已用完，明天自动恢复', icon: 'none' })
  })

  it('code==503（AI 计数服务故障被拒）→ toast 后端提示', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({
      data: { code: 503, msg: 'AI 服务暂时不可用，请稍后再试' },
      statusCode: 200,
    } as any)
    await expect(request({ url: '/mealplan/drafts', method: 'POST' })).rejects.toThrow('AI 服务暂时不可用，请稍后再试')
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith({ title: 'AI 服务暂时不可用，请稍后再试', icon: 'none' })
  })

  it('网关 HTTP 429 非 R 响应 → 同样提示太频繁', async () => {
    vi.mocked(__testUni.mocks.request).mockResolvedValue({ data: '<html>429</html>', statusCode: 429 } as any)
    await expect(request({ url: '/x', method: 'GET' })).rejects.toThrow('操作太频繁，请稍后再试')
  })

  it('网络失败（uni.request reject）→ toast「网络异常，请检查网络」', async () => {
    vi.mocked(__testUni.mocks.request).mockRejectedValue({ errMsg: 'request:fail timeout' })
    await expect(request({ url: '/x', method: 'GET' })).rejects.toThrow('网络异常，请检查网络')
    expect(__testUni.mocks.showToast).toHaveBeenCalledWith({ title: '网络异常，请检查网络', icon: 'none' })
  })

  it('超时且调用方给了 timeoutMsg → 用专用提示；非超时失败仍是通用网络异常', async () => {
    vi.mocked(__testUni.mocks.request).mockRejectedValue({ errMsg: 'request:fail timeout' })
    await expect(request({ url: '/x', method: 'POST', timeoutMsg: '排餐时间较长，请稍后点「重新排」' }))
      .rejects.toThrow('排餐时间较长，请稍后点「重新排」')
    expect(__testUni.mocks.showToast).toHaveBeenLastCalledWith({ title: '排餐时间较长，请稍后点「重新排」', icon: 'none' })
    vi.mocked(__testUni.mocks.request).mockRejectedValue({ errMsg: 'request:fail dns' })
    await expect(request({ url: '/x', method: 'POST', timeoutMsg: '排餐时间较长' })).rejects.toThrow('网络异常，请检查网络')
  })
})

it('明确确认的写操作遇到 401 不自动重登重放', async () => {
  __testUni.resetStorage()
  __testUni.setStorage('token', 'abc')
  __testUni.setStorage('login_via', 'wx')
  vi.mocked(__testUni.mocks.request).mockReset().mockResolvedValue({
    data: { code: 401, msg: '登录失效' }, statusCode: 200,
  } as any)
  await expect(request({ url: '/family/current/recipe-index-consent', method: 'PUT', noReplay: true })).rejects.toThrow()
  expect(__testUni.mocks.request).toHaveBeenCalledTimes(1)
})
