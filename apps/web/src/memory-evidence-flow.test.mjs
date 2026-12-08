import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'

const memory=readFileSync(new URL('./MemoryPage.vue',import.meta.url),'utf8')
const assistant=readFileSync(new URL('./PersonalHistoryQuestions.vue',import.meta.url),'utf8')
const understanding=readFileSync(new URL('./RecordUnderstandingPanel.vue',import.meta.url),'utf8')
const drawer=readFileSync(new URL('./GlobalPersonalAssistant.vue',import.meta.url),'utf8')

test('memory review remains reachable without occupying the main reader',()=>{
  assert.match(memory,/emit\('reviewSuggestions'\)/)
  assert.match(memory,/memory-folder-more/)
  assert.match(memory,/reviewOnly\.value=false/)
  assert.match(memory,/currentNeedsReview\(item\)/)
  assert.match(memory,/memoryView\.value==='history'/)
  assert.match(memory,/只看待核对/)
  assert.match(memory,/function openMemoryDocument\(/)
})

test('memory status labels preserve uncertain origins rather than attributing manual confirmation',()=>{
  assert.match(memory,/item\.origin==='understanding_confirmed'/)
  assert.match(memory,/item\.basis==='inferred'/)
  assert.match(memory,/表达依据未标记/)
  assert.match(memory,/MemoryEvidenceList/)
  assert.match(memory,/MemoryReplacementLinks/)
  assert.match(memory,/expected_source_revision:source\.revision/)
})

test('assistant answer keeps fixed references, readable provenance and non-blocking state',()=>{
  assert.match(assistant,/personalStageLabel\(turn\)/)
  assert.match(assistant,/role="status" aria-live="polite"/)
  assert.match(assistant,/turn\.value\?\.evidence_current/)
  assert.match(assistant,/evidenceState\(citation\.evidence_id\)/)
  assert.match(assistant,/citationEvidence\(citation\.evidence_id\)/)
  assert.match(assistant,/阅读保存时的原文/)
  assert.match(assistant,/本轮资料列表没有匹配这条引用/)
  assert.match(assistant,/prefers-reduced-motion/)
})

test('confirmation receipt deep-links to the exact existing memory without creating a new one',()=>{
  assert.match(understanding,/function memoryFocusHref\(item:MemoryUnderstandingCandidate\)/)
  assert.match(understanding,/receipt\?\.status!=='accepted'/)
  assert.match(understanding,/receipt\.target\?\.available/)
  assert.match(understanding,/validObjectId\(receipt\.target\.id\)/)
  assert.match(understanding,/#memory\?focus=/)
  assert.match(understanding,/在「我的认识」打开这句话并核对依据/)
  assert.match(memory,/validObjectId\(id\)\?id:''/)
  assert.match(memory,/revealRequestedMemory\(\)/)
  assert.match(memory,/function onMemoryHashChange\(\)/)
  assert.match(memory,/addEventListener\('hashchange',onMemoryHashChange\)/)
  assert.match(memory,/removeEventListener\('hashchange',onMemoryHashChange\)/)
  assert.match(memory,/focusedResolvedId/)
  assert.match(memory,/focusNeedsCurrentView/)
  assert.match(memory,/pinnedMemory\.value=target/)
  assert.match(memory,/request<\{item:Memory\}>\('\/memories\/\'/)
  assert.match(memory,/reviewOnly\.value=false/)
  assert.match(memory,/memorySearch\.value=''/)
  assert.match(memory,/document\.getElementById\('memory-'/)
  assert.match(memory,/prefers-reduced-motion/)
})

test('review-only filtering covers both main source and supplementary evidence',()=>{
  assert.match(memory,/review_only/)
  assert.match(memory,/item\.evidence_summary\?\.needs_review/)
  assert.match(memory,/item\.evidence_summary\?\.unavailable/)
  assert.match(memory,/memoryReviewLabel\(item\)/)
  assert.match(memory,/查看过去的认识/)
})

test('answer evidence reader is visible and keyboard focus returns to its citation',()=>{
  assert.match(assistant,/evidenceAnchor\.value\?\.scrollIntoView/)
  assert.match(assistant,/evidenceAnchor\.value\?\.focus/)
  assert.match(assistant,/trigger\?\.isConnected/)
  assert.match(assistant,/trigger\.scrollIntoView/)
  assert.match(assistant,/@close="closeEvidence"/)
  assert.match(assistant,/@click="citationOpen\(citation,\$event\)"/)
})

test('mobile AI drawer exposes direct access to the question composer',()=>{
  assert.match(assistant,/defineExpose\(\{focusComposer\}\)/)
  assert.match(assistant,/questionInput\.value/)
  assert.match(assistant,/input\.scrollIntoView/)
  assert.match(drawer,/questionsView\?\.focusComposer\(\)/)
  assert.match(drawer,/ref="questionsView"/)
  assert.match(drawer,/assistant-compose-jump/)
})
