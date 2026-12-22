import { request } from '@/utils/request'

export interface RecipeConsent {
  familyId: number
  enabled: boolean
  version: number
  noticeVersion: string
  expiresAt: string | null
  canManage: boolean
  confirmation: string | null
  disclosure: string
  durationDays: number
}

const url = '/family/current/recipe-index-consent'

export function getRecipeConsent(): Promise<RecipeConsent> {
  return request({ url, method: 'GET' })
}

export function confirmRecipeConsent(notice: RecipeConsent): Promise<void> {
  if (!notice.canManage || !notice.confirmation || !notice.noticeVersion || notice.durationDays !== 30)
    return Promise.reject(new Error('授权告知已失效，请重新读取'))
  return request({
    url, method: 'PUT', noReplay: true,
    data: { confirmation: notice.confirmation, noticeVersion: notice.noticeVersion, durationDays: notice.durationDays },
  })
}

export function revokeRecipeConsent(version: number): Promise<void> {
  if (!Number.isSafeInteger(version) || version < 1) return Promise.reject(new Error('授权版本无效'))
  return request({ url, method: 'DELETE', noReplay: true, data: { version } })
}
