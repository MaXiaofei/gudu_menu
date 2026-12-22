<template>
  <!-- 生成式 AI 某类别暂停服务（紧急关停）：盖住对应页面，给友好提示而不是报错；tabBar 仍可切到其他功能。 -->
  <view v-if="cover" class="ap" :data-testid="cover === 'paused' ? `${feature}-paused` : `${feature}-loading`">
    <view v-if="back && cover === 'paused'" class="ap-top" :style="{ paddingTop: inset + 'px' }">
      <view class="ap-back" @click="goBack"><ui-icon name="back" :size="20" /></view>
    </view>
    <ui-state v-if="cover === 'loading'" mode="loading" />
    <ui-state
      v-else-if="isAi"
      mode="empty"
      text="此服务暂不可用"
      action-text="返回"
      @action="goBack"
    />
    <ui-state
      v-else
      mode="empty"
      :text="SUSPENDED_MESSAGE[feature]"
      hint="我们正在处理一些内容，稍后再来看看"
      action-text="再看看"
      :illus="['egg', 'tomato', 'fish']"
      @action="retry"
    />
  </view>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { featureCover, loadFeatureSwitches, SUSPENDED_MESSAGE, type EntryName, type FeatureName } from '@/utils/featureSwitch'
import { statusBarHeight } from '@/utils/token'

const props = withDefaults(
  defineProps<{ feature: FeatureName | EntryName; back?: boolean; failClosed?: boolean }>(),
  { back: true, failClosed: false },
)
/** 未知 -> 加载态；已知关 -> 暂停提示；已知开 -> 不渲染。failClosed 时拉取失败也按暂停处理。 */
const cover = computed(() => featureCover(props.feature, props.failClosed))
const isAi = computed(() => ['agentChat', 'cookAsk', 'vision', 'mealPlan', 'estimate', 'postText'].includes(props.feature))
const inset = statusBarHeight() + 6

/** 重新读取开关：已恢复则提示消失，仍在暂停保持提示。 */
async function retry() {
  await loadFeatureSwitches()
}

function goBack() {
  if (getCurrentPages().length > 1) uni.navigateBack()
  else uni.switchTab({ url: '/pages/dish/List' })
}
</script>

<style scoped>
.ap {
  position: fixed;
  left: 0;
  right: 0;
  top: 0;
  bottom: 0;
  z-index: 900;
  background: var(--bg);
  display: flex;
  flex-direction: column;
  justify-content: center;
}
.ap-top {
  position: absolute;
  left: var(--sp-12);
  top: 0;
}
.ap-back {
  width: 36px;
  height: 36px;
  border-radius: var(--r-pill);
  background: var(--card);
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
