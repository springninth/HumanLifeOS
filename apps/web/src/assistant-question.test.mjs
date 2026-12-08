import assert from 'node:assert/strict'
import test from 'node:test'
import { composeAssistantQuestion, displayAssistantQuestion } from './assistant-question.ts'

const context = { label: '健康 · 2026-10-30', questionPrefix: '当前查看：健康 · 2026-10-30。请以此作为提问背景，按问题需要检索相关历史；页面范围不是全部证据范围，仍遵守已有资料授权。\n\n' }

test('the submitted question freezes its page background while the visible text stays readable', () => {
  const stored = composeAssistantQuestion(' 我最近睡得怎样？ ', context)
  assert.deepEqual(displayAssistantQuestion(stored), { question: '我最近睡得怎样？', contextLabel: context.label })
  assert.equal(composeAssistantQuestion('只看全部历史', null), '只看全部历史')
})

test('the total server question remains within 2000 characters', () => {
  assert.throws(() => composeAssistantQuestion('x'.repeat(2000), context), /2000/)
  assert.equal(composeAssistantQuestion('x'.repeat(2000 - context.questionPrefix.length), context).length, 2000)
})
