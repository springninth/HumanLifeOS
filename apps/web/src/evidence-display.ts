import { marked, type Token } from 'marked'
import type { JSONContent } from '@tiptap/core'

const compact = (value: string) => value.replace(/\s+/g, ' ').trim()
function inlineText(tokens: Token[]): string {
  return tokens.map(token => {
    if (token.type === 'br') return '\n'
    if ('tokens' in token && Array.isArray(token.tokens)) return inlineText(token.tokens)
    if ('text' in token && typeof token.text === 'string') return token.type === 'html' ? token.text.replace(/<[^>]*>/g, '') : token.text
    return ''
  }).join('')
}
function blockText(token: Token): string {
  if ('items' in token && Array.isArray(token.items)) return token.items.map(item => item.tokens.map(blockText).join('\n')).join('\n')
  if ('tokens' in token && Array.isArray(token.tokens)) {
    if (token.type === 'blockquote') return token.tokens.map(blockText).join('\n')
    return inlineText(token.tokens)
  }
  if (token.type === 'table') return [token.header, ...token.rows].map(row => row.map((cell: {tokens:Token[]}) => inlineText(cell.tokens)).join(' / ')).join('\n')
  return 'text' in token && typeof token.text === 'string' ? token.text : ''
}
function nodeText(node: JSONContent): string {
  if (node.type === 'text') return node.text || ''
  if (node.type === 'hardBreak') return '\n'
  if (node.type === 'lifeReference') return String(node.attrs?.label || '')
  if (node.type === 'image') return node.attrs?.alt ? `［图片：${node.attrs.alt}］` : ''
  if (node.type === 'attachment') return `［附件：${node.attrs?.name || '附件'}］`
  const separator = ['doc','bulletList','orderedList','blockquote','table','tableRow'].includes(node.type || '') ? '\n' : ''
  return (node.content || []).map(nodeText).join(separator)
}

/** A reading projection only; the persisted Markdown and source bytes are never rewritten. */
export function evidenceDisplay(doc?: JSONContent | null, markdown = '', fallback = '生活记录'): { title: string; preview: string; plain: string } {
  let title = '', blocks: string[] = []
  if (doc?.type === 'doc') {
    const nodes = doc.content || []
    const heading = nodes.find(node => node.type === 'heading' && Number(node.attrs?.level) === 1)
    title = heading ? compact(nodeText(heading)) : ''
    blocks = nodes.filter(node => node !== heading).map(node => compact(nodeText(node))).filter(Boolean)
  } else {
    const tokens = marked.lexer(markdown)
    const heading = tokens.find(token => token.type === 'heading' && token.depth === 1)
    title = heading ? compact(blockText(heading)) : ''
    blocks = tokens.filter(token => token !== heading).map(token => compact(blockText(token))).filter(Boolean)
  }
  const body = blocks.join('\n\n')
  const headingTitle = title
  let preview = compact(body)
  if (!title && preview) {
    const first = blocks[0] || preview
    title = (first.match(/^.*?[。！？!?](?:\s|$)?/)?.[0] || first).slice(0, 48).trim()
    if (preview.startsWith(title)) preview = preview.slice(title.length).replace(/^[。！？!?，,；;：:\s]+/, '').trim()
  }
  return { title: title || fallback, preview: preview.slice(0, 180), plain: [headingTitle, body].filter(Boolean).join('\n\n') }
}
export function withoutRepeatedHeading(doc: JSONContent | null | undefined, markdown: string, title: string): { doc: JSONContent | null; markdown: string } {
  if (doc?.type === 'doc') {
    const index=(doc.content||[]).findIndex(node=>node.type==='heading'&&Number(node.attrs?.level)===1&&compact(nodeText(node))===compact(title))
    return {doc:index<0?doc:{...doc,content:doc.content!.filter((_node,i)=>i!==index)},markdown}
  }
  const heading=marked.lexer(markdown).find(token=>token.type==='heading'&&token.depth===1&&compact(blockText(token))===compact(title))
  if(!heading)return{doc:null,markdown}
  const at=markdown.indexOf(heading.raw)
  return {doc:null,markdown:at<0?markdown:at===0?markdown.slice(heading.raw.length).replace(/^[\r\n]+/,''):markdown.slice(0,at)+markdown.slice(at+heading.raw.length)}
}

/** Display-only suppression of known import scaffolding; the original remains available at its source. */
export function cleanTechnicalPreview(value: string): string {
  return value.split(/\r?\n/)
    .filter(line => !/^\s{0,3}#{0,6}\s*(?:保研日期记录\s*[:：]|保研事项\s*[·・]|来源汇总|日期取自汇总表|申请材料日期只表示|计划与回顾按原文|来源\s*[:：]\s*保研事项|SHA-?256|[a-f0-9]{48,})/i.test(line))
    .map(line => line.replace(/（\s*汇总第\d+行[^）]*）/g, '').replace(/（\s*mail\/[^）]*SHA-?256[^）]*）/gi, '').replace(/[；;]?\s*SHA-?256\s*[:：]?\s*[a-f0-9]{8,64}/gi, ''))
    .join('\n').trim()
}
