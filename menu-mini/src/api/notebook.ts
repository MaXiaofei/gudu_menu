import { computed, ref } from 'vue'
import { onShow, onHide, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/request'
import { getAccountId, getCurrentFamilyId } from '@/utils/family'
import { entryOn, loadFeatureSwitches } from '@/utils/featureSwitch'
import { askModal } from '@/utils/sensitiveConsent'

const base = '/agent/notebook'
type Status = { enabled: boolean; cloud: boolean; owner: boolean; foods: string[]; family: string }
export type Kind = 'PERSONAL' | 'FAMILY' | 'DRAFT'
export type Entry = { id: number; version: number; category: string; state: string; body: string; mine: boolean }
export type Advice = { candidate: { category: string; text: string; status: string } | null; applied: string[] }
export const notebookStatus = () => request<Status>({ url: base + '/status', silent: true })
export const requestId = () => Date.now().toString(36) + Math.random().toString(36).slice(2)

export function useNotebook(initial: Kind, clear: () => void) {
  const status = ref<Status>()
  const ready = computed(() => status.value?.enabled && entryOn('agentChat'))
  const kind = ref(initial)
  const rows = ref<Entry[]>([])
  const more = ref(false)
  const busy = ref(false)
  const message = ref('')
  let epoch = 0
  let account: number | null
  function reset() {
    epoch++
    status.value = undefined
    rows.value = []
    more.value = busy.value = false
    message.value = ''
    clear()
  }
  function current(run: number) {
    if (run !== epoch) return false
    if (!ready.value || account !== getAccountId() || String(getCurrentFamilyId()) !== status.value?.family) {
      reset()
      message.value = '家庭或权限已变化，请重新读取'
      return false
    }
    return true
  }
  function header() {
    return { 'X-Notebook-Family': status.value!.family }
  }
  async function load(run: number, append = false) {
    const offset = append ? rows.value.length : 0
    const page = await request<Entry[]>({
      url: base + '/list', header: header(), data: { kind: kind.value, offset, limit: 50 },
    })
    if (!current(run)) return
    rows.value = append ? rows.value.concat(page) : page
    more.value = page.length === 50
  }
  async function reload(next: Kind = kind.value) {
    reset()
    kind.value = next
    account = getAccountId()
    const run = epoch
    busy.value = true
    try {
      await loadFeatureSwitches()
      if (run !== epoch) return
      if (!entryOn('agentChat')) throw Error()
      const s = await notebookStatus()
      if (run !== epoch) return
      if (!s.enabled) throw Error()
      status.value = s
      if (current(run)) await load(run)
    } catch {
      if (run === epoch) {
        reset()
        message.value = '暂时无法读取，请检查网络和助手权限'
      }
    } finally {
      if (run === epoch) busy.value = false
    }
  }
  async function act(path: string, data: Record<string, unknown>, prompt?: string, receive?: (result: any) => void) {
    const run = epoch
    if (busy.value || !current(run)) return
    busy.value = true
    message.value = ''
    try {
      if (prompt && !(await askModal('确认本次操作', prompt, '确认', '取消'))) return
      if (!current(run)) return
      const result = await request({ url: base + '/' + path, method: 'POST', header: header(), data, noReplay: true,        ...(path === 'create' && data.cloud === true ? { timeout: 45000 } : {}) })
      if (!current(run)) return
      if (receive) receive(result)
      else await reload()
    } catch {
      if (current(run)) {
        reset()
        message.value = '操作未确认完成。请重新读取最新版本后核对，系统不会自动重试。'
      }
    } finally {
      if (run === epoch) busy.value = false
    }
  }
  async function nextPage() {
    const run = epoch
    if (busy.value || !current(run)) return
    busy.value = true
    try { await load(run, true) }
    catch { if (current(run)) { reset(); message.value = '未能加载，请重新读取' } }
    finally { if (run === epoch) busy.value = false }
  }
  onShow(() => reload())
  onHide(reset)
  onUnload(reset)
  return { status, ready, kind, rows, more, busy, message, reload, nextPage, act }
}
