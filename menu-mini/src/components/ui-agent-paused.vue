<template>
  <view v-if="cover" class="paused" data-testid="agent-paused">
    <ui-state v-if="cover === 'loading'" mode="loading" />
    <ui-state v-else mode="empty" text="此服务暂不可用" action-text="返回菜谱" @action="goBack" />
  </view>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import { featureCover } from '@/utils/featureSwitch'
withDefaults(defineProps<{ back?: boolean }>(), { back: true })
const cover = computed(() => featureCover('agentChat'))
function goBack() {
  if (getCurrentPages().length > 1) uni.navigateBack()
  else uni.switchTab({ url: '/pages/dish/List' })
}
</script>
<style scoped>
.paused { min-height: 100vh; display: flex; flex-direction: column; justify-content: center; background: var(--bg); }
</style>
