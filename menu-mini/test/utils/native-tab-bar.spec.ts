import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { runInNewContext } from 'node:vm'
import { setTheme } from '@/utils/theme'
import { featureState, featureStatus } from '@/utils/featureSwitch'
import { __testUni } from '../setup'

describe('微信自定义底栏', () => {
  it('冷启动无智能入口，确认后显示，关闭后移除，恢复后重新显示', () => {
    const app: { globalData: { gdTabState?: any } } = { globalData: {} }
    let component: any
    const switchTab = vi.fn()
    runInNewContext(readFileSync(resolve(__dirname, '../../native-tab-bar/index.js'), 'utf8'), {
      Component: (definition: any) => { component = definition },
      getApp: () => app,
      getCurrentPages: () => [{ route: 'pages/dish/List' }],
      wx: { switchTab },
    })
    const instance: any = {
      data: {},
      setData(data: any) { Object.assign(this.data, data) },
    }
    const refresh = () => component.methods.refresh.call(instance)
    refresh()
    expect(instance.data.items.map((x: any) => x.text).join(',')).toBe('菜谱,食集,我家余量')
    app.globalData.gdTabState = { agent: true, skin: 'matcha', color: '#648449' }
    refresh()
    expect(instance.data.items[2].text).toBe('咕嘟')
    expect(instance.data.items[2].icon).toContain('agent-matcha')
    component.methods.select.call(instance, { currentTarget: { dataset: { path: '/pages/agent/Index' } } })
    expect(switchTab).toHaveBeenCalledWith({ url: '/pages/agent/Index' })
    app.globalData.gdTabState.agent = false
    refresh()
    expect(instance.data.items.map((x: any) => x.text).join(',')).toBe('菜谱,食集,我家余量')
    app.globalData.gdTabState.agent = true
    refresh()
    expect(instance.data.items).toHaveLength(4)
  })
  it('切换主题更新原生底栏状态并刷新当前实例', () => {
    const refresh = vi.fn()
    const app: any = { globalData: {} }
    vi.stubGlobal('getApp', () => app)
    vi.stubGlobal('getCurrentPages', () => [{ route: 'pages/dish/List', $scope: { getTabBar: () => ({ refresh }) } }])
    ;(globalThis as any).uni.setTabBarStyle = vi.fn()
    ;(globalThis as any).uni.setTabBarItem = vi.fn()
    try {
      __testUni.setStorage('token', 't')
      featureState.known = featureState.aiMaster = true
      featureStatus.agentChat = true
      setTheme('matcha')
      expect(app.globalData.gdTabState).toMatchObject({ skin: 'matcha', agent: true, color: '#648449' })
      expect(refresh).toHaveBeenCalled()
    } finally { vi.unstubAllGlobals(); __testUni.resetStorage() }
  })

})
