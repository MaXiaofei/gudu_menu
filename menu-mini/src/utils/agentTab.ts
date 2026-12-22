/**
 * 微信自定义底栏仅在已登录且本次验证通过时显示咕嘟，其余情况直接移除该项。
 * 原页面和其他端保留推荐模式，用于旧路径或非微信底栏的兼容回退。
 */
import { reactive } from 'vue'

export type AgentTabMode = 'agent' | 'recommend'

/** 咕嘟 Tab 的图标前缀（static/tabbar/{icon}-{theme}[-on].png）：咕嘟 agent，推荐 recommend。 */
export const AGENT_TAB_ITEMS: Record<AgentTabMode, { text: string; icon: string }> = {
  agent: { text: '咕嘟', icon: 'agent' },
  recommend: { text: '推荐', icon: 'recommend' },
}

/**
 * 推荐模式在微信底栏不占位置。
 * 只看咕嘟助手（agentChat），问咕嘟 / 拍照识别 / 一周餐程的组合绝不影响标签。
 */
export function resolveAgentTabMode(loggedIn: boolean, agentChat: boolean, known = true): AgentTabMode {
  return loggedIn && agentChat && known ? 'agent' : 'recommend'
}

/** 当前模式（响应式；tabBar 同步见 utils/theme.syncAgentTab）。 */
export const agentTabState = reactive<{ mode: AgentTabMode }>({ mode: 'recommend' })
