import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { createApp, ref, nextTick, type App } from 'vue'
import Chat from '@/pkg-agent/Chat.vue'
import Voice from '@/pkg-agent/Voice.vue'
import { featureState, featureStatus } from '@/utils/featureSwitch'

const mocks = vi.hoisted(() => ({
  hooks: {} as Record<string, Function>,
  init: vi.fn(), send: vi.fn(), stop: vi.fn(), upload: vi.fn(),
  load: vi.fn(), recorder: {} as any,
}))
vi.mock('@dcloudio/uni-app', () => ({
  onLoad: (fn: Function) => { mocks.hooks.load = fn },
  onShow: (fn: Function) => { mocks.hooks.show = fn },
  onHide: (fn: Function) => { mocks.hooks.hide = fn },
  onUnload: (fn: Function) => { mocks.hooks.unload = fn },
}))
vi.mock('@/utils/featureSwitch', async importOriginal => ({
  ...await importOriginal<typeof import('@/utils/featureSwitch')>(),
  loadFeatureSwitches: mocks.load,
}))
vi.mock('@/composables/useAgentChat', () => ({
  useAgentChat: () => ({
    messages: [], sending: { value: false }, busyAction: { value: '' },
    init: mocks.init, send: mocks.send, stop: mocks.stop,
  }),
}))
vi.mock('@/api/agent', async original => ({
  ...await original<typeof import('@/api/agent')>(), uploadAudio: mocks.upload,
}))
vi.mock('@/api/member', () => ({ listMembers: async () => [] }))

let app: App | undefined
let root: HTMLElement
function mount(component: any) {
  root = document.createElement('div')
  document.body.appendChild(root)
  app = createApp(component)
  app.config.warnHandler = () => {}
  app.mount(root)
}
beforeEach(() => {
  vi.clearAllMocks()
  mocks.hooks = {}
  featureState.known = featureState.aiMaster = featureState.verified = true
  featureStatus.agentChat = true
  mocks.load.mockResolvedValue(undefined)
  mocks.init.mockResolvedValue(undefined)
  mocks.send.mockResolvedValue(undefined)
  mocks.recorder = { onStop: vi.fn(), onError: vi.fn(), start: vi.fn(), stop: vi.fn() }
  ;(globalThis as any).uni.getRecorderManager = () => mocks.recorder
})
afterEach(() => { app?.unmount(); root?.remove() })

describe('关停中的旧链接和录音', () => {
  it('旧对话链接在开关确认前不初始化，初始化期间关闭不发送', async () => {
    let resolve!: () => void
    mocks.init.mockImplementationOnce(() => new Promise<void>(r => { resolve = r }))
    mount(Chat)
    const pending = mocks.hooks.load({ q: '今晚吃什么' })
    await Promise.resolve()
    await Promise.resolve()
    expect(mocks.init).toHaveBeenCalled()
    featureState.aiMaster = false
    resolve()
    await pending
    await nextTick()
    expect(mocks.send).not.toHaveBeenCalled()
    expect(root.querySelector('[data-testid="chat-input"]')).toBeNull()
  })
  it('录音停止回调在关停或卸载后不上传', async () => {
    mount(Voice)
    await mocks.hooks.load()
    const onStop = mocks.recorder.onStop.mock.calls[0][0]
    featureState.aiMaster = false
    await nextTick()
    await onStop({ tempFilePath: 'tmp.mp3', duration: 2000 })
    expect(root.querySelector('[data-testid="voice-hold"]')).toBeNull()
    mocks.hooks.unload()
    featureState.aiMaster = true
    await onStop({ tempFilePath: 'tmp.mp3', duration: 2000 })
    expect(mocks.upload).not.toHaveBeenCalled()
  })
  it('上传期间关闭后不发送语音', async () => {
    let resolve!: (id: number) => void
    mocks.upload.mockImplementationOnce(() => new Promise<number>(r => { resolve = r }))
    mount(Voice)
    await mocks.hooks.load()
    const pending = mocks.recorder.onStop.mock.calls[0][0]({ tempFilePath: 'tmp.mp3', duration: 2000 })
    featureState.aiMaster = false
    await nextTick()
    resolve(1)
    await pending
    expect(mocks.send).not.toHaveBeenCalled()
  })
})
