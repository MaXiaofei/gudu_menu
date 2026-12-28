<template>
  <page-meta :page-style="gdThemeStyle" />
  <view class="book">
    <view v-if="message" class="sheet">
      <view class="note">{{ message }}</view>
      <button :disabled="busy" @click="reload()">重新读取</button>
    </view>
    <view v-if="busy" class="note">请稍候…</view>
    <template v-if="ready">
      <view class="actions">
        <button :disabled="busy" :class="{selected: personal}" @click="reload('PERSONAL')">我的口味</button>
        <button :disabled="busy" :class="{selected: !personal}" @click="reload('FAMILY')">家庭提议</button>
      </view>
      <view class="sheet">
        <view class="heading">{{ editing ? '修改个人偏好' : personal ? '有什么特别的口味？' : '全家一起吃' }}</view>
        <view class="note">{{ personal ? '仅本人在当前家庭可见。忘记个人偏好不会撤回家庭提议。' : '待审时仅你和主理人可见，通过后全家可见。个人记忆与家庭提议分别保存、分别撤回。' }}</view>
        <view v-if="personal && !editing" class="actions">
          <button v-for="(label, code) in labels" :key="code" :class="{selected: category === code}" @click="category = String(code)">{{ label }}</button>
        </view>
        <input v-model="text" :disabled="busy" maxlength="100" :placeholder="personal && category !== 'TASTE' ? '食材名，如香菜' : '例如少辣'" />
        <view class="actions">
          <button class="selected" :disabled="busy || !text.trim()" @click="submit">{{ editing ? '确认修改' : personal ? '确认记住' : '提交审批' }}</button>
          <button v-if="editing" @click="clear">取消修改</button>
        </view>
      </view>
      <view v-if="personal && !editing" class="sheet">
        <view class="heading">试试这顿怎么吃</view>
        <view class="note">本地检查适用偏好，不会自动保存。</view>
        <view class="actions">
          <button v-for="(label, i) in ['自己','全家','其他人']" :key="label" :disabled="busy" :class="{selected: target === i}" @click="target = i; advice = null">{{ label }}</button>
        </view>
        <input v-model="input" :disabled="busy" placeholder="例如我平时不吃香菜" @input="advice = null" />
        <button :disabled="busy || !input.trim()" @click="check">检查偏好</button>
        <view v-if="advice" class="note">本次适用 · {{ advice.applied.join('、') || '暂无' }}</view>
        <view v-if="candidate" class="line">
          {{ labels[candidate.category] }} · {{ candidate.text }}
          <button v-if="candidate.status === 'NEW'" :disabled="busy" @click="submitCandidate">确认记住</button>
          <view v-else class="note">{{ candidate.status === 'DUPLICATE' ? '已经记住了' : '与已有偏好冲突，请先核对下方记录' }}</view>
        </view>
      </view>
      <view class="sheet">
        <view class="heading">{{ personal ? '记住的偏好' : '家庭记录' }}</view>
        <view v-if="!busy && !rows.length" class="note">还没有记录</view>
        <view v-for="row in rows" :key="row.id" class="line">
          {{ personal ? labels[row.category] : row.state === 'PENDING' ? '待审批' : '已共享' }} · {{ row.body }}
          <view class="actions">
            <button v-if="personal && row.mine" :disabled="busy" @click="edit(row)">修改</button>
            <template v-if="!personal && status?.owner && row.state === 'PENDING'">
              <button :disabled="busy" @click="decide(row,true)">通过</button>
              <button :disabled="busy" @click="decide(row,false)">拒绝</button>
            </template>
            <button v-if="row.mine || (!personal && status?.owner)" class="remove" :disabled="busy" @click="remove(row)">{{ personal ? '忘记' : row.mine ? '撤回' : '删除' }}</button>
          </view>
        </view>
        <button v-if="more" :disabled="busy" @click="nextPage">查看更多</button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useNotebook, requestId, type Entry, type Advice } from '@/api/notebook'
const labels: Record<string,string> = { TASTE: '口味', LIKE: '喜欢', AVOID: '不吃' }
const text = ref('')
const input = ref('')
const category = ref('TASTE')
const editing = ref<Entry>()
const target = ref(0)
const advice = ref<Advice | null>(null)
const candidate = computed(() => advice.value?.candidate)
function clear() {
  text.value = input.value = ''
  category.value = 'TASTE'
  editing.value = undefined
  advice.value = null
  target.value = 0
}
const { status, ready, kind, rows, more, busy, message, reload, nextPage, act } = useNotebook('PERSONAL', clear)
const personal = computed(() => kind.value === 'PERSONAL')
function check() {
  advice.value = null
  act('advise', { input: input.value, audience: ['SELF','HOUSEHOLD','OTHERS'][target.value] }, undefined, result => { advice.value = result })
}
function remember(category: string, text: string) {
  act('remember', { category, text, request: requestId(), confirmed: true }, '记住个人偏好「' + labels[category] + ' · ' + text + '」？')
}
function submitCandidate() {
  const c = candidate.value
  if (c?.status === 'NEW') remember(c.category, c.text)
}
function submit() {
  const value = text.value.trim()
  const row = editing.value
  if (row) act('revise', { id: row.id, version: row.version, text: value, confirmed: true }, '将' + labels[row.category] + '改为「' + value + '」？')
  else if (personal.value) remember(category.value, value)
  else act('propose', { request: requestId(), text: value, confirmed: true }, '提交「' + value + '」？审批后全家可见，忘记个人偏好不会撤回这份副本。')
}
function edit(row: Entry) {
  editing.value = row
  text.value = row.body
  category.value = row.category
  uni.pageScrollTo({ scrollTop: 0 })
}
function decide({ id, version, body }: Entry, approve: boolean) {
  act('decide', { id, version, approve }, (approve ? '向全家共享' : '拒绝并清除') + '「' + body + '」？')
}
function remove({ id, version, body }: Entry) {
  act('delete', { id, version, kind: kind.value }, '清除「' + body + '」？此操作无法撤销。')
}
</script>
<style scoped src="./notebook.css"></style>
