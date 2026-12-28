import { createApp, nextTick } from 'vue'
import { expect, it, vi } from 'vitest'
import Creation from '@/pkg-agent/Creation.vue'
const mocks = vi.hoisted(() => ({ request: vi.fn(), ask: vi.fn(), show: vi.fn() }))
vi.mock('@/utils/request', () => ({ request: mocks.request }))
vi.mock('@/utils/family', () => ({ getAccountId: () => 3, getCurrentFamilyId: () => 9 }))
vi.mock('@/utils/featureSwitch', () => ({ entryOn: () => true, loadFeatureSwitches: async () => {} }))
vi.mock('@/utils/sensitiveConsent', () => ({ askModal: mocks.ask }))
vi.mock('@dcloudio/uni-app', () => ({ onShow: (fn: any) => { mocks.show = fn }, onHide: vi.fn(), onUnload: vi.fn() }))

it.each(['GENERATED', 'CREATION'])('云创作关闭后仍按草稿来源提示并允许取消 %s', async category => {
  mocks.request.mockReset().mockResolvedValueOnce({ enabled:true, family:'9', cloud:false, foods:[] })
    .mockResolvedValueOnce([{id:8, version:1, category, body:JSON.stringify({
      title:'番茄', ingredients:['番茄:1个'], steps:['加蜂蜜'], available:[], missing:[], unknown:[]
    })}])
  mocks.ask.mockReset().mockResolvedValue(false)
  const host = document.createElement('div')
  const app = createApp(Creation)
  app.config.globalProperties.gdThemeStyle = ''
  app.mount(host)
  try {
    await mocks.show()
    await nextTick()
    expect(host.textContent?.includes('没选的食材')).toBe(category === 'GENERATED')
    Array.from(host.querySelectorAll('button')).find(b => b.textContent === '存为家庭菜谱')!.click()
    await nextTick()
    expect(mocks.ask.mock.calls[0][1].includes('没选的食材')).toBe(category === 'GENERATED')
    expect(mocks.request).toHaveBeenCalledTimes(2)
  } finally { app.unmount() }
})
