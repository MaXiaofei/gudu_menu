import { expect, it, vi } from 'vitest'
import { request } from '@/utils/request'
import { getRecipeConsent, confirmRecipeConsent, revokeRecipeConsent } from '@/api/recipeConsent'
vi.mock('@/utils/request', () => ({ request: vi.fn() }))
it('只发送接口规定字段并拒绝无效凭证和版本', async () => {
  const url = '/family/current/recipe-index-consent'
  await getRecipeConsent()
  const notice = { familyId: 1, enabled: false, version: 0, canManage: true, confirmation: 'token', noticeVersion: 'v1', durationDays: 30, disclosure: '说明', expiresAt: null }
  await confirmRecipeConsent(notice)
  await revokeRecipeConsent(3)
  expect(request).toHaveBeenNthCalledWith(1, { url, method: 'GET' })
  expect(request).toHaveBeenNthCalledWith(2, { url, method: 'PUT', noReplay: true, data: { confirmation: 'token', noticeVersion: 'v1', durationDays: 30 } })
  expect(request).toHaveBeenNthCalledWith(3, { url, method: 'DELETE', noReplay: true, data: { version: 3 } })
  await expect(confirmRecipeConsent({ ...notice, confirmation: null })).rejects.toThrow()
  await expect(revokeRecipeConsent(0)).rejects.toThrow()
})
