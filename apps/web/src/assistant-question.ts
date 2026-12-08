import type { AssistantPageContext } from './global-assistant-context'

const contextStart = '当前查看：'
const contextEnd = '。请以此作为提问背景，按问题需要检索相关历史；页面范围不是全部证据范围，仍遵守已有资料授权。\n\n'

export function composeAssistantQuestion(question: string, context: AssistantPageContext | null): string {
  const text = question.trim()
  const combined = (context?.questionPrefix || '') + text
  if (!text || combined.length > 2000) throw new Error('问题与页面背景合计最多 2000 字，请缩短问题或关闭页面背景。')
  return combined
}

export function displayAssistantQuestion(value: string): { question: string; contextLabel: string | null } {
  if (!value.startsWith(contextStart)) return { question: value, contextLabel: null }
  const end = value.indexOf(contextEnd, contextStart.length)
  if (end < 0) return { question: value, contextLabel: null }
  return { question: value.slice(end + contextEnd.length), contextLabel: value.slice(contextStart.length, end) }
}
