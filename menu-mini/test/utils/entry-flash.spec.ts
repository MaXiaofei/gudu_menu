import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { createApp, h, nextTick, type App, type Component } from 'vue'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { resolve, join } from 'node:path'
import { __testUni } from '../setup'
import {
  entryOn,
  entryStatus,
  featureCover,
  featureState,
  featureStatus,
  FEATURE_CACHE_KEY,
  loadFeatureSwitches,
  restoreFeatureSwitches,
  type FeatureName,
} from '@/utils/featureSwitch'
import '@/utils/request' // 注册 request（featureSwitch 经注入点取）
import UiFeaturePaused from '@/components/ui-feature-paused.vue'
import UiAgentPaused from '@/components/ui-agent-paused.vue'

// AI 入口不闪出：开关状态未知（还没拉到、也没缓存）时入口一律隐藏，暂停页也不先闪。
const NAMES: FeatureName[] = ['agentChat', 'cookAsk', 'vision', 'mealPlan']
const SRC = resolve(__dirname, '../../src')
const read = (p: string) => readFileSync(resolve(SRC, p), 'utf8')
const tpl = (p: string) => {
  const s = read(p)
  return s.slice(0, s.indexOf('<script'))
}
const reply = (data: any) =>
  vi.mocked(__testUni.mocks.request).mockResolvedValueOnce({ statusCode: 200, data: { code: 0, msg: 'x', data: { aiMaster: true, ...data } } } as any)
const setCache = (v: Record<FeatureName, boolean>) => (globalThis as any).uni.setStorageSync(FEATURE_CACHE_KEY, v)

beforeEach(() => {
  __testUni.resetStorage()
  Object.assign(featureStatus, { agentChat: true, cookAsk: true, vision: true, mealPlan: true })
  Object.assign(entryStatus, {
    recipeWrite: true,
    dishDrafts: true,
    shoppingShare: true,
    review: true,
    share: true,
    together: true,
    familyInvite: true,
  })
  featureState.aiMaster = true
  featureState.known = false
  ;(featureState as any).failed = false
  vi.mocked(__testUni.mocks.request).mockReset()
})

describe('entryOn / featureCover 判断', () => {
  it.each(NAMES)('%s：未知隐藏 / 已知开显示 / 已知关隐藏', (n) => {
    expect(entryOn(n)).toBe(false) // 未知（默认 true 也不能显示）
    featureState.known = true
    expect(entryOn(n)).toBe(true)
    featureStatus[n] = false
    expect(entryOn(n)).toBe(false)
  })

  it.each(NAMES)('%s：覆盖层 未知=加载 / 开=无 / 关=暂停；拉取失败且无缓存=不挡页面', (n) => {
    expect(featureCover(n)).toBe('loading')
    featureState.known = true
    expect(featureCover(n)).toBe(null)
    featureStatus[n] = false
    expect(featureCover(n)).toBe('paused')
    featureState.known = false
    ;(featureState as any).failed = true
    expect(featureCover(n)).toBe('paused')
  })

  it('缓存为关的冷启动首帧：入口隐藏，覆盖层直接是暂停（不先闪正常）', () => {
    setCache({ agentChat: false, cookAsk: false, vision: false, mealPlan: false })
    restoreFeatureSwitches()
    for (const n of NAMES) {
      expect(entryOn(n)).toBe(false)
      expect(featureCover(n)).toBe('paused')
    }
  })

  it('拉取成功由未知变开：入口出现；变关：保持隐藏', async () => {
    reply({ agentChat: true, cookAsk: true, vision: true, mealPlan: true })
    expect(entryOn('vision')).toBe(false)
    await loadFeatureSwitches()
    for (const n of NAMES) expect(entryOn(n)).toBe(true)
    reply({ agentChat: true, cookAsk: true, vision: false, mealPlan: false })
    await loadFeatureSwitches()
    expect(entryOn('vision')).toBe(false)
    expect(entryOn('mealPlan')).toBe(false)
    expect(entryOn('agentChat')).toBe(true)
  })

  it('拉取失败且无缓存：入口仍隐藏，覆盖层撤掉（页面可用，后端兜底拦截）', async () => {
    vi.mocked(__testUni.mocks.request).mockRejectedValueOnce(new Error('net'))
    await loadFeatureSwitches()
    expect(entryOn('vision')).toBe(false)
    expect(featureCover('vision')).toBe('paused')
  })

  it('failClosed：拉取失败且无缓存也显示暂停（评价页兜底）', () => {
    featureState.known = false
    ;(featureState as any).failed = true
    expect(featureCover('review')).toBe(null)
    expect(featureCover('review', true)).toBe('paused')
    featureState.known = true
    entryStatus.review = true
    expect(featureCover('review', true)).toBe(null)
    entryStatus.review = false
    expect(featureCover('review', true)).toBe('paused')
  })
})

describe('源码守卫：入口显隐统一走 entryOn', () => {
  const vueFiles: string[] = []
  const walk = (d: string) => {
    for (const f of readdirSync(d)) {
      const p = join(d, f)
      if (statSync(p).isDirectory()) walk(p)
      else if (p.endsWith('.vue')) vueFiles.push(p)
    }
  }
  walk(SRC)

  it('任何 .vue 都不得直接引用 featureStatus（暂停页也走 featureCover）', () => {
    const bad = vueFiles.filter((p) => readFileSync(p, 'utf8').includes('featureStatus'))
    expect(bad.map((p) => p.replace(SRC + '/', ''))).toEqual([])
  })

  const ENTRIES: Array<[string, string, string]> = [
    ['pages/pantry/List.vue', "entryOn('vision')", 'fab-scan'],
    ['pages/agent/Index.vue', "entryOn('vision')", 'agent-scan'],
    ['pkg-agent/Chat.vue', "entryOn('vision')", 'chat-scan'],
    ['pages/menu/List.vue', "entryOn('mealPlan')", 'go-weekplan'],
    ['pkg-ai/Nutrition.vue', "entryOn('mealPlan')", 'swap-into-plan'],
    ['pkg-agent/parts/AssistantMessage.vue', "entryOn('mealPlan')", "c.type === 'plan'"],
    ['pages/agent/Index.vue', "entryOn('agentChat')", 'hero-swap'],
    ['pkg-community/Topic.vue', "entryOn('agentChat')", 'topic-ask'],
    ['pages/dish/List.vue', "entryOn('recipeWrite')", 'fab-create'],
    ['pages/shopping/List.vue', "entryOn('shoppingShare')", 'shopping-share'],
    ['pages/menu/Detail.vue', "entryOn('review')", 'menu-review'],
    ['pages/foodlog/Detail.vue', "entryOn('review')", 'review-box'],
    ['pages/dish/Detail.vue', "entryOn('share')", 'dish-share'],
    ['pkg-family/Index.vue', "entryOn('familyInvite')", 'invite-card'],
    ['pkg-family/Switch.vue', "entryOn('familyInvite')", 'v-if="entryOn(\'familyInvite\')" class="card"'],
  ]
  it.each(ENTRIES)('%s 用 %s 控制 %s', (file, expr, marker) => {
    const line = tpl(file)
      .split('\n')
      .find((l) => l.includes(marker))!
    expect(line, `${file} 找不到 ${marker}`).toBeTruthy()
    expect(line).toContain(expr)
  })
  it('「我的」页用 entryOn 控制写菜谱 / 草稿箱 / 我的评价入口', () => {
    const src = read('pages/profile/Profile.vue')
    expect(src).toContain("i.label !== '写菜谱' || entryOn('recipeWrite')")
    expect(src).toContain("i.label !== '草稿箱' || entryOn('dishDrafts')")
    expect(src).toContain("i.label !== '我的评价' || entryOn('review')")
  })
  it('协议/隐私页按评价开关隐藏点评描述', () => {
    expect(read('pages/profile/Legal.vue')).toContain("entryOn('review')")
  })
  it('一起吃 Tab 与聚餐落地页按开关隐藏', () => {
    const menu = read('pages/menu/Detail.vue')
    expect(menu).toContain("v-else-if=\"tab === 3 && entryOn('together')\"")
    expect(menu).toContain("if (entryOn('together')) list.push")
    expect(menu).toContain("if (entryOn('together')) togetherCount")
    expect(tpl('pages/together/Pick.vue')).toContain('<ui-feature-paused feature="together" fail-closed />')
  })
  it('已建食集主卡的一起吃进度按开关隐藏', () => {
    const card = read('pages/menu/parts/ActiveMenuCard.vue')
    expect(card).toContain("v-if=\"entryOn('together')\" class=\"bar\"")
    expect(card).toContain("if (entryOn('together')) togetherCount")
  })
  it('菜谱/食集分享与家庭邀请开关会同步隐藏微信转发菜单', () => {
    for (const f of ['pages/dish/Detail.vue', 'pages/menu/Detail.vue', 'pkg-family/Index.vue']) {
      const src = read(f)
      expect(src).toContain('uni.hideShareMenu')
      expect(src).toContain('uni.showShareMenu')
    }
  })
  it('家庭邀请落地页挂覆盖层', () => {
    expect(tpl('pkg-family/Invite.vue')).toContain('<ui-feature-paused feature="familyInvite" fail-closed />')
  })
  it('写菜谱 / 草稿箱 / 评价页面挂覆盖层，兜底直达与返回栈', () => {
    expect(tpl('pages/dish/Create.vue')).toContain('<ui-feature-paused feature="recipeWrite" fail-closed />')
    expect(tpl('pages/dish/Preview.vue')).toContain('<ui-feature-paused feature="recipeWrite" fail-closed />')
    expect(tpl('pages/dish/Drafts.vue')).toContain('<ui-feature-paused feature="dishDrafts" />')
    for (const f of ['pages/review/Form.vue', 'pages/review/MenuReview.vue', 'pages/review/Mine.vue']) {
      expect(tpl(f)).toContain('<ui-feature-paused feature="review" fail-closed />')
    }
  })
  it('写菜谱预览与发布前都再校验一次开关', () => {
    expect(read('pages/dish/Create.vue')).toContain("if (!entryOn('recipeWrite')) return")
    expect(read('pages/dish/Preview.vue')).toContain("if (!entryOn('recipeWrite')) return")
  })
  it('咕嘟页：快捷提问过滤 / 临期按钮 / 问咕嘟 askOn 用 entryOn', () => {
    expect(read('pages/agent/Index.vue')).toContain("entryOn('vision') || !(p.includes('拍')")
    expect(tpl('pages/agent/Index.vue')).toMatch(/v-if="entryOn\('agentChat'\)" class="exp-btn"/)
    expect(read('pkg-ai/CookMode.vue')).toContain("entryOn('cookAsk') && entryOn('agentChat') && isLoggedIn()")
  })
  it('各 AI 页面都挂了覆盖层，并在进入时强制拉取', () => {
    for (const f of ['pkg-ai/Scan.vue', 'pkg-ai/ScanResult.vue', 'pkg-ai/WeekPlan.vue', 'pkg-agent/Chat.vue', 'pkg-agent/Voice.vue']) {
      expect(tpl(f)).toMatch(/<ui-(feature|agent)-paused/)
      expect(read(f)).toContain('loadFeatureSwitches()')
    }
    expect(read('pkg-ai/CookMode.vue')).toContain('loadFeatureSwitches()')
    for (const f of ['pages/pantry/List.vue', 'pages/agent/Index.vue', 'pkg-community/Topic.vue']) {
      expect(read(f)).toContain('loadFeatureSwitches()')
    }
    // 食集页入口靠底部标签同步拉取
    expect(read('pages/menu/List.vue')).toContain('useAgentTabSync()')
  })
})

describe('暂停页：未知时不先闪暂停提示', () => {
  let app: App | null = null
  let root: HTMLElement
  async function mount(comp: Component, props: Record<string, unknown>) {
    root = document.createElement('div')
    document.body.appendChild(root)
    app = createApp({ render: () => h(comp, props) })
    app.config.warnHandler = () => {}
    app.component('ui-icon', { render: () => h('i') })
    app.component('ui-state', {
      props: ['mode', 'text'],
      render() {
        return h('span', { class: 'state', 'data-mode': (this as any).mode }, (this as any).text)
      },
    })
    app.mount(root)
    await nextTick()
    return root
  }
  afterEach(() => {
    app?.unmount()
    root?.remove()
    app = null
  })

  it('ui-feature-paused：未知=加载态（无暂停提示）；已知开=不渲染；已知关=暂停提示', async () => {
    const el = await mount(UiFeaturePaused, { feature: 'vision' })
    expect(el.querySelector('[data-mode="loading"]')).not.toBeNull()
    expect(el.textContent).not.toContain('暂停服务')
    featureState.known = true
    await nextTick()
    expect(el.querySelector('.ap')).toBeNull()
    featureStatus.vision = false
    await nextTick()
    expect(el.textContent).toContain('此服务暂不可用')
  })

  it('ui-agent-paused：未知=加载态且无 agent-paused 标记；已知关=暂停', async () => {
    const el = await mount(UiAgentPaused, {})
    expect(el.querySelector('.state[data-mode="loading"]')).not.toBeNull()
    expect(el.textContent).not.toContain('暂停服务')
    featureState.known = true
    featureStatus.agentChat = false
    await nextTick()
    expect(el.querySelector('[data-testid="agent-paused"]')).not.toBeNull()
  })

  it('缓存为关的冷启动首帧直接是暂停页；拉取成功变开后消失', async () => {
    setCache({ agentChat: true, cookAsk: true, vision: false, mealPlan: true })
    restoreFeatureSwitches()
    const el = await mount(UiFeaturePaused, { feature: 'vision' })
    expect(el.textContent).toContain('此服务暂不可用')
    reply({ agentChat: true, cookAsk: true, vision: true, mealPlan: true })
    await loadFeatureSwitches()
    await nextTick()
    expect(el.querySelector('.ap')).toBeNull()
  })
})
