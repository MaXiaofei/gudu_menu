import { ref } from 'vue'
import { getRecipeConsent, confirmRecipeConsent, revokeRecipeConsent, type RecipeConsent } from '@/api/recipeConsent'

export function validRecipeNotice(n: RecipeConsent, family: number): boolean {
  return !!n && n.familyId === family && typeof n.enabled === 'boolean' && typeof n.canManage === 'boolean'
    && Number.isSafeInteger(n.version) && n.version >= 0 && (!n.enabled || n.version > 0)
    && typeof n.disclosure === 'string' && !!n.disclosure.trim()
    && typeof n.noticeVersion === 'string' && !!n.noticeVersion.trim() && n.durationDays === 30
    && (n.expiresAt === null ? n.version === 0 : typeof n.expiresAt === 'string' && Number.isFinite(Date.parse(n.expiresAt.replace(' ', 'T'))))
}

export function useRecipeConsent(
  currentFamily: () => number | undefined,
  familyName: () => string,
  available: () => boolean,
  ask: (title: string, content: string, action: string) => Promise<boolean>,
) {
  const status = ref<RecipeConsent | null>(null)
  const failed = ref(false)
  const busy = ref(false)
  let generation = 0
  function reset() {
    generation++
    status.value = null
    failed.value = false
    busy.value = false
  }
  async function load() {
    reset()
    const family = currentFamily()
    const seq = generation
    if (!family) return
    try {
      const result = await getRecipeConsent()
      if (seq !== generation || family !== currentFamily()) return
      if (!validRecipeNotice(result, family)) throw new Error('授权状态无效')
      status.value = { ...result, confirmation: null }
    } catch {
      if (seq === generation && family === currentFamily()) failed.value = true
    }
  }
  async function act(revoke = false) {
    const family = currentFamily()
    const shown = status.value
    if (!family || busy.value || !shown?.canManage) return
    if (revoke ? !shown.enabled : !available()) return
    const seq = ++generation
    busy.value = true
    const valid = () => seq === generation && family === currentFamily()
    try {
      const notice = await getRecipeConsent()
      if (!valid()) return
      if (!validRecipeNotice(notice, family) || !notice.canManage
        || notice.version !== shown.version || notice.enabled !== shown.enabled
        || notice.noticeVersion !== shown.noticeVersion || notice.expiresAt !== shown.expiresAt
        || notice.disclosure !== shown.disclosure || (!revoke && !notice.confirmation)) {
        uni.showToast({ title: '授权状态已变化，请重新查看', icon: 'none' })
        return
      }
      if (revoke ? !notice.enabled : !available()) return
      const name = familyName()
      if (!name) return
      const accepted = await ask(
        revoke ? '撤回授权' : notice.enabled ? '续期授权' : '菜谱检索授权',
        '家庭：' + name + '\n' + (revoke
          ? (available() ? '撤回后停止本户菜谱的云端语义检索。已发送内容无法撤回。' : '撤回本户现有隐私授权。已处理的信息无法撤回。')
          : notice.disclosure + '\n本次授权期限为 ' + notice.durationDays + ' 天。授权不代表服务已经启用。'),
        revoke ? '确认撤回' : notice.enabled ? '确认续期' : '确认授权',
      )
      if (!accepted || !valid() || (!revoke && !available())) return
      if (revoke) await revokeRecipeConsent(notice.version)
      else await confirmRecipeConsent(notice)
    } catch {
      if (valid()) uni.showToast({ title: '操作失败，请重新查看授权状态', icon: 'none' })
    } finally {
      if (valid()) await load()
    }
  }
  return { status, failed, busy, reset, load, act }
}
