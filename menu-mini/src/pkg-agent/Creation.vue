<template>
  <page-meta :page-style="gdThemeStyle" />
  <view class="book">
    <view v-if="message" class="sheet">
      <view class="note">{{ message }}</view>
      <button :disabled="busy" @click="reload()">重新读取</button>
    </view>
    <view v-if="busy" class="note">请稍候…</view>
    <template v-if="ready">
      <view v-if="!editing" class="sheet">
        <view class="heading">{{ foods.length ? '主料 · ' + foods[0] : '今天手边有什么？' }}</view>
        <view class="note">先点主料，再选配料，最多 12 样。再点一次可移除。</view>
        <view class="actions">
          <button v-for="food in status?.foods" :key="food" :disabled="busy || (foods.length >= 12 && !foods.includes(food))" :class="{selected: foods.includes(food)}" @click="toggle(food)">{{ food }}</button>
        </view>
        <view class="note">本地固定菜式可选番茄、黄瓜或土豆作主料。</view>
        <button class="selected" :disabled="busy || !local" @click="create(false)">本地创作</button>
        <template v-if="status?.cloud">
          <view class="line">云端创作选项</view>
          <view class="note">清水默认可用，需要油、盐或糖时请一并勾选。</view>
          <view class="note">{{ modelNotice }}</view>
          <view class="actions">
            <button v-for="item in tastes" :key="item" :disabled="busy" :class="{selected:taste === item}" @click="taste = item">{{ item }}</button>
          </view>
          <view class="actions">
            <button v-for="item in methods" :key="item" :disabled="busy" :class="{selected:method === item}" @click="method = item">{{ item }}</button>
          </view>
          <view class="actions">
            <picker :disabled="busy" :range="portions" @change="setPeople"><view class="line">{{ people }} 人份 ▾</view></picker>
            <picker :disabled="busy" :range="durations" @change="setMinutes"><view class="line">{{ minutes }} 分钟 ▾</view></picker>
          </view>
          <button :disabled="busy || !foods.length" @click="create(true)">核对并发送给千问</button>
        </template>
      </view>
      <view v-else class="sheet">
        <view class="heading">修改草稿</view>
        <view v-if="editing.category === 'GENERATED'" class="note">{{ modelNotice }}</view>
        菜名<input v-model="form.title" :disabled="busy" maxlength="100" />
        食材和用量，每行一项
        <textarea v-model="form.ingredients" :disabled="busy" auto-height :maxlength="-1" placeholder="黄瓜:1根" />
        做法，每行一步
        <textarea v-model="form.steps" :disabled="busy" auto-height :maxlength="-1" />
        已有食材，每行一项
        <textarea v-model="form.available" :disabled="busy" auto-height :maxlength="-1" />
        <view class="actions">
          <button class="selected" :disabled="busy" @click="update">保存修改</button>
          <button :disabled="busy" @click="editing = undefined">取消</button>
        </view>
      </view>
      <view v-if="!editing" class="sheet">
        <view class="heading">我的草稿</view>
        <view class="note">创作内容未经实际验证。请核对用量、过敏原和烹饪步骤。</view>
        <view v-if="!busy && !rows.length" class="note">还没有草稿，先选一样主料吧。</view>
        <view v-for="row in drafts" :key="row.id" class="line">
          <template v-if="row.draft">
            <view class="heading">{{ row.draft.title }}</view>
            <view class="note">第 {{ row.version }} 版 · 未验证</view>
            <view v-if="row.category === 'GENERATED'" class="note">{{ modelNotice }}</view>
            <view>{{ row.draft.ingredients.join('、') }}</view>
            <view class="note">缺料 · {{ row.draft.missing.join('、') || '无' }}</view>
            <view v-if="row.draft.unknown.length" class="note">未识别 · {{ row.draft.unknown.join('、') }}</view>
            <view v-for="(step, i) in row.draft.steps" :key="i" class="note">{{ i + 1 }}. {{ step }}</view>
            <view class="actions">
              <button :disabled="busy" @click="edit(row)">修改</button>
              <button class="selected" :disabled="busy" @click="save(row)">存为家庭菜谱</button>
            </view>
          </template>
          <view v-else>草稿格式异常，请重新读取</view>
          <button class="remove" :disabled="busy" @click="remove(row)">删除草稿</button>
        </view>
        <button v-if="more" :disabled="busy" @click="nextPage">查看更多</button>
      </view>
    </template>
  </view>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { useNotebook, requestId, type Entry } from '@/api/notebook'
const modelNotice = '大模型可能在做法中加入你没选的食材。请逐步核对，尤其留意过敏原和忌口。'
type Draft = { title: string; ingredients: string[]; steps: string[]; available: string[]; missing: string[]; unknown: string[] }
type Row = Entry & { draft?: Draft }
const foods = ref<string[]>([])
const local = computed(() => ['番茄','黄瓜','土豆'].includes(foods.value[0]))
const tastes = ['清淡','家常','微辣']
const methods = ['炒','蒸','煮','凉拌']
const portions = Array.from({ length: 10 }, (_, i) => i + 1)
const durations = Array.from({ length: 51 }, (_, i) => i + 10)
const taste = ref('家常')
const method = ref('炒')
const people = ref(2)
const minutes = ref(20)
function setPeople(e: any) { people.value = portions[e.detail.value] }
function setMinutes(e: any) { minutes.value = durations[e.detail.value] }
const editing = ref<Entry>()
const empty = () => ({ title: '', ingredients: '', steps: '', available: '' })
const form = ref(empty())
function clear() {
  foods.value = []
  taste.value = '家常'
  method.value = '炒'
  people.value = 2
  minutes.value = 20
  editing.value = undefined
  form.value = empty()
}
const { status, ready, rows, more, busy, message, reload, nextPage, act } = useNotebook('DRAFT', clear)
const drafts = computed<Row[]>(() => rows.value.map(row => {
  try {
    const draft = JSON.parse(row.body)
    if (['ingredients','steps','available','missing','unknown'].every(k => Array.isArray(draft[k]))) return { ...row, draft }
  } catch { /* 保留无法解析的记录供本人处理 */ }
  return row
}))
function toggle(food: string) {
  foods.value = foods.value.includes(food) ? foods.value.filter(f => f !== food) : [...foods.value, food]
}
function create(cloud: boolean) {
  const selected = [...foods.value]
  const summary = selected.join('、')
  const prompt = cloud
    ? '仅本次向千问发送带临时编号的公共食材「' + summary + '」及选项「' + [taste.value, method.value, people.value + '人', minutes.value + '分钟'].join('、') + '」。不发送个人记忆或家庭资料。确认生成未验证草稿？'
    : '使用「' + summary + '」本地创作未验证草稿？'
  act('create', { request: requestId(), foods: selected, taste: taste.value, method: method.value,
    people: people.value, minutes: minutes.value, cloud, confirmed: true }, prompt)
}
function edit(row: Row) {
  const d = row.draft
  if (!d) return
  editing.value = row
  form.value = { title: d.title, ingredients: d.ingredients.join('\n'), steps: d.steps.join('\n'), available: d.available.join('\n') }
  uni.pageScrollTo({ scrollTop: 0 })
}
const lines = (s: string) => s.split('\n').map(v => v.trim()).filter(Boolean)
function update() {
  if (!editing.value) return
  const { id, version } = editing.value
  const { title, ingredients, steps, available } = form.value
  act('edit', { id, version, draft: { title, ingredients: lines(ingredients.replace(/：/g, ':')), steps: lines(steps), available: lines(available) } }, '保存修改并重新核对缺料？')
}
function save({ id, version, draft, category }: Row) {
  const notice = category === 'GENERATED' ? modelNotice + '\n' : ''
  act('save', { id, version, confirmed: true }, notice + '把「' + draft?.title + '」第 ' + version + ' 版存入当前家庭菜谱？家庭成员可见，沿用家庭检索授权。保存不会标记为做过。', dishId => {
    uni.navigateTo({ url: '/pages/dish/Detail?id=' + dishId })
  })
}
function remove({ id, version }: Entry) {
  act('delete', { kind: 'DRAFT', id, version }, '删除这份草稿？此操作无法撤销。')
}
</script>
<style scoped src="./notebook.css"></style>
