import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'

const memory=readFileSync(new URL('./MemoryPage.vue',import.meta.url),'utf8')
const assistant=readFileSync(new URL('./GlobalPersonalAssistant.vue',import.meta.url),'utf8')
const icons=readFileSync(new URL('./Icon.vue',import.meta.url),'utf8')

test('memory folders display stored facts in a document reader',()=>{
  assert.match(memory,/const memoryFacets=\[/)
  assert.match(memory,/availableFacets=computed/)
  assert.doesNotMatch(memory,/全部认识\.md|过去的认识\.md/)
  assert.match(memory,/memory-folder-tree/)
  assert.match(memory,/folderCount\(facet\.id\)/)
  assert.match(memory,/const filteredMemories=computed/)
  assert.match(memory,/displayedMemories=computed/)
  assert.match(memory,/MEMORY_PAGE_SIZE=12/)
  assert.match(memory,/@click="loadMore\(\)"/)
  assert.match(memory,/\/api\/v1\/memories\/documents\//)
  assert.doesNotMatch(memory,/模型证据包/)
})

test('sources stay available on demand and existing edit rules remain',()=>{
  assert.match(memory,/v-if="visitedPortable"/)
  assert.match(memory,/class="memory-entry-details"/)
  assert.match(memory,/v-if="openDetails\.includes\(item\.id\)"/)
  assert.match(memory,/MemoryEvidenceList/)
  assert.match(memory,/MemoryReplacementLinks/)
  assert.match(memory,/expected_source_revision:source\.revision/)
  assert.match(memory,/needsReconfirm/)
  assert.match(memory,/manualExpanded\.value&&!props\.seedId/)
})

test('AI drawer retains conversation state during transitions and supports keyboard focus',()=>{
  assert.match(assistant,/<Transition name="assistant-reveal">/)
  assert.match(assistant,/v-show="open"/)
  assert.match(assistant,/assistantPanel\.value\?\.focus/)
  assert.match(assistant,/PersonalHistoryQuestions/)
  assert.match(assistant,/contextProvider/)
  assert.match(assistant,/AutomaticMemoryPolicy/)
  assert.match(assistant,/prefers-reduced-motion/)
  assert.match(icons,/settings:/)
})

test('profile sources are matched by id and limited to internal links',()=>{
  assert.match(memory,/profileSources\(profile\.life_evidence_ids\)/)
  assert.match(memory,/profileSources\(domain\.life_evidence_ids\)/)
  assert.match(memory,/safeEvidenceHref\(source\.href\)/)
  assert.match(memory,/wanted\.has\(item\.id\)/)
  assert.doesNotMatch(memory,/<summary>查看自动积累进度<\/summary>/)
})
