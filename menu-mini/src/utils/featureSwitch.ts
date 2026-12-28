/**
 * 小程序智能功能仅在本次服务端确认总控及对应子项开放后显示。
 * 独立页面入口仍可恢复缓存。收到关停码时丢弃在途旧响应并通知底栏。
 */
import { reactive } from 'vue'
import { bridgedRequest } from './requestBridge'

export const AGENT_SUSPENDED = 5032
export const COOK_ASK_SUSPENDED = 5033
export const VISION_SUSPENDED = 5034
export const MEALPLAN_SUSPENDED = 5035
// 5036（营养估算）和 5037（发帖帮写）统一在 CODE_TO_FEATURE 处理。
export const MSG_AGENT_SUSPENDED = '咕嘟助手暂停服务，其他功能不受影响'
export const MSG_COOK_ASK_SUSPENDED = '问咕嘟暂停服务，跟做模式其他功能照常使用'
export const MSG_VISION_SUSPENDED = '拍照识别暂停服务，其他功能不受影响'
export const MSG_MEALPLAN_SUSPENDED = '一周餐程暂停服务，其他功能不受影响'
export const MSG_RECIPE_WRITE_SUSPENDED = '写菜谱暂停服务，其他功能不受影响'
export const MSG_DISH_DRAFTS_SUSPENDED = '草稿箱暂停服务，其他功能不受影响'
export const MSG_SHOPPING_SHARE_SUSPENDED = '采购清单分享暂停服务，其他功能不受影响'
export const MSG_REVIEW_SUSPENDED = '评价暂停服务，其他功能不受影响'
export const MSG_SHARE_SUSPENDED = '分享暂停服务，其他功能不受影响'
export const MSG_TOGETHER_SUSPENDED = '一起吃暂停服务，其他功能不受影响'
export const MSG_FAMILY_INVITE_SUSPENDED = '家庭邀请暂停服务，其他功能不受影响'

/** AI（featureStatus）与页面入口（entryStatus）分开存放，入口关闭不影响 anyAiEnabled 等 AI 判定。 */
export type FeatureName = 'agentChat' | 'cookAsk' | 'vision' | 'mealPlan' | 'estimate' | 'postText'
export type EntryName =
  | 'recipeWrite'
  | 'dishDrafts'
  | 'shoppingShare'
  | 'review'
  | 'share'
  | 'together'
  | 'familyInvite'

/** 各类别暂停时的提示语。 */
export const SUSPENDED_MESSAGE: Record<FeatureName | EntryName, string> = {
  agentChat: MSG_AGENT_SUSPENDED,
  cookAsk: MSG_COOK_ASK_SUSPENDED,
  vision: MSG_VISION_SUSPENDED,
  mealPlan: MSG_MEALPLAN_SUSPENDED,
  estimate: '营养估算暂停服务',
  postText: 'AI 帮写暂停服务',
  recipeWrite: MSG_RECIPE_WRITE_SUSPENDED,
  dishDrafts: MSG_DISH_DRAFTS_SUSPENDED,
  shoppingShare: MSG_SHOPPING_SHARE_SUSPENDED,
  review: MSG_REVIEW_SUSPENDED,
  share: MSG_SHARE_SUSPENDED,
  together: MSG_TOGETHER_SUSPENDED,
  familyInvite: MSG_FAMILY_INVITE_SUSPENDED,
}

const CODE_TO_FEATURE: Record<number, FeatureName> = {
  [AGENT_SUSPENDED]: 'agentChat',
  [COOK_ASK_SUSPENDED]: 'cookAsk',
  [VISION_SUSPENDED]: 'vision',
  [MEALPLAN_SUSPENDED]: 'mealPlan',
  5036: 'estimate',
  5037: 'postText',
}

const AI_NAMES: FeatureName[] = ['agentChat', 'cookAsk', 'vision', 'mealPlan', 'estimate', 'postText']
const ENTRY_NAMES: EntryName[] = [
  'recipeWrite',
  'dishDrafts',
  'shoppingShare',
  'review',
  'share',
  'together',
  'familyInvite',
]

/** true = 可用（默认开）。 */
export const featureStatus = reactive<Record<FeatureName, boolean>>({
  agentChat: true,
  cookAsk: true,
  vision: true,
  mealPlan: true,
  estimate: false,
  postText: false,
})

/** 页面入口（写菜谱 / 草稿箱 / 采购清单分享）开关，默认开；与 AI 独立。 */
export const entryStatus = reactive<Record<EntryName, boolean>>({
  recipeWrite: true,
  dishDrafts: true,
  shoppingShare: true,
  review: true,
  share: true,
  together: true,
  familyInvite: true,
})

function isEntry(name: FeatureName | EntryName): name is EntryName {
  return (ENTRY_NAMES as string[]).includes(name)
}

function enabledOf(name: FeatureName | EntryName): boolean {
  return isEntry(name) ? entryStatus[name] : featureStatus[name]
}

/** 本地缓存键：上次从服务端拿到的 AI 与页面入口开关，启动时先用它，再以服务端为准。 */
export const FEATURE_CACHE_KEY = 'feature_switches_cache'

/**
 * 开关状态是否「已知」：本次启动已从服务端拉到过，或本地有上次的缓存。
 * known 可以来自普通入口缓存。智能入口还需要本次确认的 aiMaster。
 */
export const featureState = reactive({ known: false, failed: false, aiMaster: false, verified: false })

/**
 * 入口（AI 按钮 / 页面入口）是否显示：状态已知且该类别开才显示，未知时隐藏。
 * featureStatus 默认全是 true，页面绝不能直接用它判断入口显隐，否则开关关闭时入口会在状态拉到前先闪出来。
 */
export function entryOn(name: FeatureName | EntryName): boolean {
  return featureState.known && (isEntry(name) || featureState.aiMaster) && enabledOf(name)
}

/**
 * 页面盖层状态：未知 -> 'loading'（骨架屏，不闪可操作按钮也不闪暂停提示）；已知关 -> 'paused'；已知开 -> null。
 * 智能功能读取失败时一律关闭。普通入口无缓存时保留原回退行为。
 * failClosed=true 时失败也显示暂停（评价等没有后端拦截的入口用）。
 */
export function featureCover(name: FeatureName | EntryName, failClosed = false): 'loading' | 'paused' | null {
  if (!isEntry(name) && (!featureState.known || !featureState.aiMaster)) return featureState.failed || featureState.known ? 'paused' : 'loading'
  if (!featureState.known) {
    if (featureState.failed) return failClosed ? 'paused' : null
    return 'loading'
  }
  return enabledOf(name) ? null : 'paused'
}

/** 前台节流窗口：底部标签页 onShow 在此窗口内不重复请求。 */
export const FEATURE_THROTTLE_MS = 10_000
/** 前台轮询周期：用户停在页面不操作时，最迟这么久感知到后台改动。 */
export const FEATURE_POLL_MS = 60_000
/** 服务端开关读缓存 TTL（FeatureSwitchAppService.CACHE_TTL = 15 秒，其他实例最迟此时间生效）。 */
export const SERVER_CACHE_TTL_MS = 15_000
/** 后台改开关后，前台用户最长多久能看到（服务端缓存 + 轮询周期）；回前台 / 切页 / 进 AI 页时更快。 */
export const FEATURE_MAX_STALE_MS = SERVER_CACHE_TTL_MS + FEATURE_POLL_MS

type Listener = () => void
const listeners = new Set<Listener>()
let suspensionRefresh = false
/** 订阅开关状态变化（拉取完成 / 收到暂停码 / 恢复缓存）；返回取消订阅函数。theme.ts 用它实时同步底部标签。 */
export function onFeatureStatusChange(cb: Listener): () => void {
  listeners.add(cb)
  return () => listeners.delete(cb)
}
function notify(): void {
  listeners.forEach((cb) => {
    try {
      cb()
    } catch {
      // 订阅者异常不影响开关状态
    }
  })
}

function persist(): void {
  try {
    const snapshot: Partial<Record<FeatureName | EntryName, boolean>> = {}
    AI_NAMES.forEach((k) => (snapshot[k] = featureStatus[k]))
    ENTRY_NAMES.forEach((k) => (snapshot[k] = entryStatus[k]))
    uni.setStorageSync(FEATURE_CACHE_KEY, snapshot)
  } catch {
    // 存储不可用时忽略
  }
}

/** 启动时恢复上次的开关状态（App.onLaunch 最先调用）；缓存缺失 / 损坏则保持「未知」。 */
export function restoreFeatureSwitches(): void {
  let c: any
  try {
    c = uni.getStorageSync(FEATURE_CACHE_KEY)
  } catch {
    return
  }
  if (!c || typeof c !== 'object' || !['agentChat', 'cookAsk', 'vision', 'mealPlan'].every((k) => typeof c[k] === 'boolean')) return
  // 旧缓存只能恢复普通入口。AI 必须等待本次服务端确认。
  AI_NAMES.forEach((k) => (featureStatus[k] = false))
  // 旧缓存没有三个页面入口：缺省按开
  ENTRY_NAMES.forEach((k) => (entryStatus[k] = typeof c[k] === 'boolean' ? c[k] : true))
  featureState.known = true
  featureState.aiMaster = false
  featureState.verified = false
  notify()
}

/** 5032 ~ 5037 → 切到对应暂停状态；返回是否识别为暂停码。 */
export function noteSuspendedCode(code: unknown): boolean {
  const f = CODE_TO_FEATURE[Number(code)]
  if (!f) return false
  ++loadSeq // 暂停码之后丢弃此前发出的开关响应
  featureStatus[f] = false
  // 5032 也可能来自总控关停，先隐藏全部智能入口，再向服务端确认各项状态。
  if (f === 'agentChat') {
    featureState.aiMaster = false
    featureState.verified = false
    featureState.failed = true
  }
  if (featureState.known) persist()
  notify()
  if (f === 'agentChat' && !suspensionRefresh) {
    suspensionRefresh = true
    void loadFeatureSwitches().finally(() => { suspensionRefresh = false })
  }
  return true
}

/** 某个对话上下文当前是否可发消息：咕嘟助手关停则全部不可发；跟做模式（cook_mode）还需问咕嘟开放（与后端一致）。 */
export function canSendFor(context?: { page?: string } | null): boolean {
  if (!entryOn('agentChat')) return false
  return context?.page === 'cook_mode' ? entryOn('cookAsk') : true
}

/**
 * 本端六类智能功能是否有任一开放。
 * 协议、成员档案说明据此选版本：六类全关才显示「无 AI 版」，任一开着显示完整版（宁可多披露）。
 */
export function anyAiEnabled(): boolean {
  // 未经本次服务端确认时，协议保留完整告知。
  return !featureState.verified || AI_NAMES.some((k) => entryOn(k))
}

let loadSeq = 0
let lastAttemptAt = 0
let inflight: Promise<void> | null = null

/** 回前台先关闭智能入口，待本次服务端确认后恢复。 */
export function invalidateAiSwitches(): void {
  ++loadSeq
  featureState.aiMaster = false
  featureState.verified = false
  featureState.failed = false
  inflight = null
  lastAttemptAt = 0
  notify()
}


/** 仅测试用：清节流时钟与在途请求。 */
export function resetFeatureRefreshClock(): void {
  lastAttemptAt = 0
  inflight = null
}

/**
 * 拉取本端状态（强制，不节流）。游客（无 token）也拉取：后端 GET /feature-switches 免登录、只返回布尔值
 * （六类智能功能及普通入口），游客也可获取状态。
 * - 并发时以「最后发起」的请求为准：序号落后的晚到响应直接丢弃，不覆盖新结果；
 * - 失败时关闭智能入口，普通入口保留已知状态，并通知订阅者；
 * - 成功后写入本地缓存。
 */
export async function loadFeatureSwitches(): Promise<void> {
  const seq = ++loadSeq
  lastAttemptAt = Date.now()
  try {
    // 经注入点取 request（避免与 request.ts 循环依赖；小程序不支持动态 import）
    let timer: ReturnType<typeof setTimeout> | undefined
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new Error('开关请求超时')), 8000)
    })
    let r: Partial<Record<FeatureName | EntryName | 'aiMaster', boolean>> | null
    try {
      r = await Promise.race([
        bridgedRequest<typeof r>({ url: '/feature-switches', method: 'GET', silent: true, timeout: 8000 }),
        timeout,
      ])
    } finally {
      if (timer) clearTimeout(timer)
    }
    if (seq !== loadSeq) return // 过期响应
    // 空响应沿用网络失败路径，避免把缺失的普通入口误当作默认开启。
    if (!r || typeof r !== 'object' || Array.isArray(r) ||
      !(['aiMaster', ...AI_NAMES, ...ENTRY_NAMES] as const).some((key) => typeof r[key] === 'boolean')) {
      throw new Error('开关状态无效')
    }
    featureState.aiMaster = r.aiMaster === true
    featureStatus.agentChat = r?.agentChat === true
    featureStatus.cookAsk = r?.cookAsk === true
    featureStatus.vision = r?.vision === true
    featureStatus.mealPlan = r?.mealPlan === true
    featureStatus.estimate = r?.estimate === true
    featureStatus.postText = r?.postText === true
    for (const key of ENTRY_NAMES) {
      const value = r[key]
      if (typeof value === 'boolean') entryStatus[key] = value
    }
    featureState.known = true
    featureState.verified = typeof r?.aiMaster === 'boolean'
    featureState.failed = !featureState.verified
    persist()
  } catch {
    // 拉取失败不阻塞：沿用已知状态
    if (seq === loadSeq) {
      featureState.failed = true
      featureState.aiMaster = false
      featureState.verified = false
    }
    if (seq === loadSeq) lastAttemptAt = 0 // 失败不算成功，下次 onShow 立即重试
  }
  if (seq === loadSeq) notify()
}

/** 节流版：窗口内（FEATURE_THROTTLE_MS）已成功拉过则跳过；在途请求共用。底部标签页 onShow 用。 */
export function refreshFeatureSwitchesThrottled(): Promise<void> {
  if (inflight) return inflight
  if (lastAttemptAt && Date.now() - lastAttemptAt < FEATURE_THROTTLE_MS) return Promise.resolve()
  inflight = loadFeatureSwitches().finally(() => (inflight = null))
  return inflight
}

let pollTimer: ReturnType<typeof setInterval> | null = null
/** 前台轮询（App.onShow 开启、onHide 停止）：重复调用只保留一个定时器。 */
export function startFeaturePolling(): void {
  if (pollTimer) return
  pollTimer = setInterval(() => void loadFeatureSwitches(), FEATURE_POLL_MS)
}
export function stopFeaturePolling(): void {
  if (pollTimer) clearInterval(pollTimer)
  pollTimer = null
}
