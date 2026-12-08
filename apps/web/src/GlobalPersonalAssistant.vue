<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import Icon from './Icon.vue'
import PersonalHistoryQuestions from './PersonalHistoryQuestions.vue'
import AISettingsPanel from './AISettingsPanel.vue'
import AutomaticMemoryPolicy from './AutomaticMemoryPolicy.vue'
import type { AssistantPageContext } from './global-assistant-context'
import type { AIQueuedTask } from './ai-control-state'
import type { EvidenceItem } from './knowledge-access'
import type { HistoryMemoryLocator } from './history-memory'

type AssistantMode = 'ask' | 'settings'
const props = defineProps<{
  open: boolean
  mode: AssistantMode
  context: AssistantPageContext | null
  contextEnabled: boolean
  contextProvider: () => AssistantPageContext | null
  target: { conversationId: string; turnId: string; sequence: number } | null
}>()
const emit = defineEmits<{
  close: []
  mode: [value: AssistantMode]
  contextToggle: [enabled: boolean]
  refreshContext: []
  openEvidence: [item: EvidenceItem]
  task: [task: AIQueuedTask]
  history: [target: HistoryMemoryLocator]
  policyState: [enabled: boolean]
  policyChanged: []
}>()
const settingsVisited = ref(props.open && props.mode === 'settings')
const assistantPanel = ref<HTMLElement|null>(null)
const questionsView = ref<InstanceType<typeof PersonalHistoryQuestions>|null>(null)
const fullScreen=ref((()=>{try{return sessionStorage.getItem('djlife:assistant-view')==='full'}catch{return false}})())
function toggleFullScreen(){
  fullScreen.value=!fullScreen.value
  try{sessionStorage.setItem('djlife:assistant-view',fullScreen.value?'full':'float')}catch{}
}
onMounted(() => {
  if (!props.open) return
  const focused = document.activeElement
  void nextTick(() => {
    if (!props.open || document.activeElement !== focused) return
    if (focused instanceof HTMLElement && (focused.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(focused.tagName))) return
    assistantPanel.value?.focus({ preventScroll: true })
  })
})
watch(() => props.open, open => {
  if (open) void nextTick(() => assistantPanel.value?.focus({ preventScroll: true }))
})
watch(() => [props.open, props.mode] as const, ([open, mode]) => { if (open && mode === 'settings') settingsVisited.value = true })
function onEscape(event: KeyboardEvent) {
  if (event.key !== 'Escape' || event.defaultPrevented || !props.open) return
  if (event.target instanceof Element && event.target.closest('dialog,[role="dialog"],[aria-modal="true"]')) return
  event.preventDefault()
  event.stopPropagation()
  if(fullScreen.value){toggleFullScreen();return}
  emit('close')
}
</script>

<template>
  <Transition name="assistant-reveal">
    <aside v-show="open" id="global-personal-assistant" ref="assistantPanel"
      class="global-personal-assistant" :class="{'assistant-fullscreen':fullScreen}" role="region" tabindex="-1" aria-label="个人 AI 助手"
      @focusin="emit('refreshContext')" @pointerenter="emit('refreshContext')" @keydown.esc="onEscape">
      <header class="assistant-heading">
        <div class="assistant-identity">
          <span class="assistant-icon"><Icon name="leaf" :size="18"/></span>
          <div class="assistant-title-group">
            <strong>{{mode==='ask'?'问我的生活':'AI 设置'}}</strong>
            <span class="assistant-subtitle">{{fullScreen?'全屏对话模式':'随页对话助手'}}</span>
          </div>
        </div>
        <div class="assistant-heading-actions">
          <button type="button" class="assistant-view-toggle" :aria-pressed="fullScreen" :aria-label="fullScreen?'退出全屏对话':'展开为全屏对话'" @click="toggleFullScreen"><Icon :name="fullScreen?'minimize':'expand'" :size="15"/><span>{{fullScreen?'缩小':'全屏'}}</span></button>
          <button v-if="mode==='ask'" type="button" class="assistant-compose-jump" @click="questionsView?.focusComposer()">写问题</button>
          <button type="button" class="assistant-close" aria-label="关闭个人 AI 助手" @click="emit('close')">
            <Icon name="close" :size="17"/>
          </button>
        </div>
      </header>
      <div class="assistant-bar">
        <nav class="assistant-switch" role="group" aria-label="个人 AI 工作方式">
          <button type="button" :aria-pressed="mode==='ask'" @click="emit('mode','ask')"><Icon name="book" :size="15"/><span>提问</span></button>
          <button type="button" :aria-pressed="mode==='settings'" @click="emit('mode','settings')"><Icon name="settings" :size="15"/><span>设置</span></button>
        </nav>
        <div v-if="mode==='ask'&&context" class="assistant-context" :class="{muted:!contextEnabled}">
          <span class="assistant-context-dot" aria-hidden="true"></span>
          <span class="assistant-context-label">{{contextEnabled?context.label:'页面背景已关闭'}}</span>
          <button type="button" @click="emit('contextToggle',!contextEnabled)">
            {{contextEnabled?'不参考此页':'参考此页'}}
          </button>
        </div>
      </div>
      <div v-show="mode==='ask'" class="assistant-body">
        <PersonalHistoryQuestions ref="questionsView" :active="open&&mode==='ask'" :target="target" :context-provider="contextProvider"
          compact :threaded="fullScreen" @open="emit('openEvidence',$event)"/>
      </div>
      <div v-if="settingsVisited" v-show="mode==='settings'" class="assistant-body">
        <AISettingsPanel :active="open&&mode==='settings'" @task="emit('task',$event)">
          <AutomaticMemoryPolicy @changed="emit('policyChanged')" @state="emit('policyState',$event)"
            @history="emit('history',$event)"/>
        </AISettingsPanel>
      </div>
    </aside>
  </Transition>
</template>

<style scoped>
.global-personal-assistant {
  position: fixed;
  z-index: var(--z-overlay);
  left: 50%;
  right: auto;
  top: auto;
  bottom: max(18px, env(safe-area-inset-bottom));
  transform: translateX(-50%);
  display: flex;
  flex-direction: column;
  min-height: 0;
  width: min(760px, calc(100vw - var(--dock-w) - 80px));
  height: min(74dvh, 760px);
  max-height: calc(100dvh - 36px);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  background: var(--brand-paper);
  box-shadow: var(--shadow-pop);
  color: var(--ink);
  overflow: hidden;
  outline: none;
  transition:
    width var(--motion-panel) var(--motion-ease),
    height var(--motion-panel) var(--motion-ease),
    max-height var(--motion-panel) var(--motion-ease),
    bottom var(--motion-panel) var(--motion-ease),
    border-radius var(--motion-panel) var(--motion-ease),
    box-shadow var(--motion-panel) var(--motion-ease),
    border-color var(--motion-control) var(--motion-ease),
    background-color var(--motion-control) var(--motion-ease);
}
.global-personal-assistant.assistant-fullscreen {
  left: 50%;
  right: auto;
  top: auto;
  bottom: 0;
  transform: translateX(-50%);
  width: 100vw;
  height: 100dvh;
  max-height: 100dvh;
  border-color: transparent;
  border-radius: 0;
  box-shadow: none;
  background: var(--surface);
}
.assistant-heading {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  min-height: 56px;
  padding: var(--space-2) var(--space-4);
  border-bottom: 1px solid var(--line-soft);
  background: color-mix(in srgb, var(--brand-paper) 94%, var(--surface));
}
.assistant-identity {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
  flex: 1 1 auto;
}
.assistant-title-group {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.assistant-identity strong {
  font-size: var(--text-md);
  font-weight: 700;
  letter-spacing: -.015em;
  color: var(--ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.assistant-subtitle {
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.25;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.assistant-icon {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  flex: none;
  border-radius: var(--radius-md);
  background: var(--signal-soft);
  color: var(--signal-ink);
  transition: transform var(--motion-control) var(--motion-ease-spring);
}
.assistant-heading:hover .assistant-icon {
  transform: scale(1.04);
}
.assistant-heading-actions {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: var(--space-2);
  flex: none;
}
.assistant-heading button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 550;
  white-space: nowrap;
  cursor: pointer;
  transition:
    border-color var(--dur-fast) var(--ease),
    background-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease),
    box-shadow var(--dur-fast) var(--ease),
    transform var(--dur-fast) var(--ease);
}
.assistant-heading button:hover {
  border-color: var(--signal-line);
  color: var(--signal-ink);
  background: var(--signal-soft);
}
.assistant-heading button:active {
  transform: scale(.97);
}
.assistant-heading .assistant-compose-jump {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-weight: 600;
}
.assistant-heading .assistant-compose-jump:hover {
  border-color: var(--accent);
  background: var(--accent);
  color: var(--on-accent);
}
.assistant-heading .assistant-view-toggle[aria-pressed='true'] {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.assistant-heading button:focus-visible,
.assistant-context button:focus-visible,
.assistant-switch button:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}
.assistant-heading .assistant-close {
  width: 34px;
  padding: 0;
}

.assistant-bar {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-3);
  padding: var(--space-2) var(--space-4);
  border-bottom: 1px solid var(--line-soft);
  background: var(--surface);
}
.assistant-switch {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
}
.assistant-switch button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 30px;
  border: 0;
  border-radius: var(--radius-pill);
  padding: 0 var(--space-3);
  background: transparent;
  color: var(--ink-3);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color var(--motion-control) var(--motion-ease),
    color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-control) var(--motion-ease),
    transform var(--dur-fast) var(--ease);
}
.assistant-switch button:hover:not([aria-pressed='true']) {
  color: var(--ink);
}
.assistant-switch button:active {
  transform: scale(.97);
}
.assistant-switch button[aria-pressed='true'] {
  color: var(--signal-ink);
  background: var(--surface);
  font-weight: 650;
  box-shadow: var(--shadow-xs);
}

.assistant-context {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  max-width: 100%;
  min-width: 0;
  padding: 4px 4px 4px var(--space-3);
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-pill);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-size: var(--text-xs);
  transition:
    background-color var(--motion-control) var(--motion-ease),
    border-color var(--motion-control) var(--motion-ease),
    color var(--motion-control) var(--motion-ease);
}
.assistant-context.muted {
  border-color: var(--line-soft);
  background: var(--surface-2);
  color: var(--ink-3);
}
.assistant-context-dot {
  width: 6px;
  height: 6px;
  flex: none;
  border-radius: var(--radius-pill);
  background: var(--signal-ink);
  transition: background-color var(--motion-control) var(--motion-ease), opacity var(--motion-control) var(--motion-ease);
}
.assistant-context.muted .assistant-context-dot {
  background: var(--ink-4);
  opacity: .6;
}
.assistant-context-label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.assistant-context button {
  flex: none;
  min-height: 26px;
  padding: 0 var(--space-2);
  border: 1px solid transparent;
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color var(--dur-fast) var(--ease),
    border-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease),
    transform var(--dur-fast) var(--ease);
}
.assistant-context button:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}
.assistant-context button:active {
  transform: scale(.97);
}

.assistant-body {
  flex: 1;
  min-height: 0;
  overflow-x: hidden;
  overflow-y: auto;
  overscroll-behavior: contain;
  background: var(--surface);
  padding: var(--space-3) var(--space-4);
  transition: padding var(--motion-panel) var(--motion-ease);
}
.global-personal-assistant :deep(.personal-questions.compact) {
  display: flex;
  flex-direction: column;
  min-height: 100%;
  max-width: 740px;
  margin: auto;
}
.global-personal-assistant :deep(.question-heading > div > p) { display: none; }
.global-personal-assistant :deep(.personal-question-form) {
  position: sticky;
  bottom: 0;
  z-index: 1;
  margin-top: auto;
  padding: var(--space-3) 0 var(--space-2);
  border-top: 1px solid var(--line-soft);
  background: var(--surface);
}
.assistant-fullscreen .assistant-body {
  padding: var(--space-5) max(var(--space-4), calc((100vw - 980px) / 2));
}
.assistant-fullscreen :deep(.personal-questions.compact) { max-width: 840px; }

.assistant-reveal-enter-active {
  transition:
    opacity var(--motion-panel) var(--motion-ease),
    translate var(--motion-panel) var(--motion-ease-spring),
    scale var(--motion-panel) var(--motion-ease-spring);
}
.assistant-reveal-leave-active {
  transition:
    opacity var(--motion-control) var(--motion-ease),
    translate var(--motion-control) var(--motion-ease),
    scale var(--motion-control) var(--motion-ease);
}
.assistant-reveal-enter-from {
  opacity: 0;
  translate: 0 20px;
  scale: .97;
}
.assistant-reveal-leave-to {
  opacity: 0;
  translate: 0 12px;
  scale: .985;
}

@media (max-width: 680px) {
  .global-personal-assistant {
    width: calc(100vw - 2 * var(--space-2));
    height: min(70dvh, 680px);
    min-height: 0;
    max-height: calc(100dvh - var(--topbar-h) - var(--tabbar-h) - var(--space-4));
    bottom: calc(var(--tabbar-h) + var(--space-2) + env(safe-area-inset-bottom));
    border-radius: var(--radius-lg);
  }
  .assistant-heading {
    gap: var(--space-2);
    padding: var(--space-2) var(--space-3);
  }
  .assistant-subtitle { display: none; }
  .assistant-heading-actions { gap: 6px; }
  .assistant-heading .assistant-view-toggle span { display: none; }
  .assistant-heading .assistant-view-toggle { width: 34px; padding: 0; }
  .assistant-bar {
    padding: var(--space-2) var(--space-3);
    gap: var(--space-2);
  }
  .assistant-context {
    width: 100%;
    justify-content: space-between;
  }
  .assistant-body { padding: var(--space-2) var(--space-3); }
  .global-personal-assistant.assistant-fullscreen {
    bottom: 0;
    width: 100vw;
    height: 100dvh;
    max-height: 100dvh;
    border-radius: 0;
  }
  .assistant-fullscreen .assistant-body { padding: var(--space-3); }
  .global-personal-assistant :deep(.personal-question-form) {
    padding-bottom: max(var(--space-3), env(safe-area-inset-bottom));
  }
}

@media (max-width: 360px) {
  .assistant-heading {
    gap: var(--space-1);
    padding: var(--space-2);
  }
  .assistant-icon {
    width: 28px;
    height: 28px;
  }
  .assistant-heading-actions { gap: var(--space-1); }
  .assistant-heading .assistant-compose-jump { padding: 0 var(--space-2); }
  .assistant-heading .assistant-view-toggle,
  .assistant-heading .assistant-close { width: 32px; min-height: 32px; }
  .assistant-heading .assistant-compose-jump { min-height: 32px; }
}

@media (prefers-reduced-motion: reduce) {
  .global-personal-assistant,
  .assistant-body,
  .assistant-icon,
  .assistant-heading button,
  .assistant-switch button,
  .assistant-context,
  .assistant-context-dot,
  .assistant-context button,
  .assistant-reveal-enter-active,
  .assistant-reveal-leave-active {
    transition: none;
  }
  .assistant-heading:hover .assistant-icon,
  .assistant-heading button:active,
  .assistant-switch button:active,
  .assistant-context button:active {
    transform: none;
  }
}
</style>
