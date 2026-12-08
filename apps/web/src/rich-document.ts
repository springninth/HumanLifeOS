import { Node, type JSONContent } from '@tiptap/core'
import Image from '@tiptap/extension-image'
import DOMPurify from 'dompurify'
import { marked } from 'marked'
import type { ReferenceTarget } from './inline-references'
import { imageStyle, normalizeImageAlign, normalizeImageWidth } from './image-format.ts'

export type RichDoc = JSONContent
export type MediaKind = 'image' | 'file'
export type LocalMedia = {
  localId: string
  file: Blob
  name: string
  mimeType: string
  kind: MediaKind
  uploadKey: string
  assetId?: string
}

export const MAX_IMAGE_BYTES = 12 * 1024 * 1024
export const MAX_FILE_BYTES = 20 * 1024 * 1024
export const IMAGE_MIME_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/gif'])
export const imageUrl = (id: string) => `/api/v1/editor-assets/${encodeURIComponent(id)}/content`
export const emptyDoc = (): RichDoc => ({ type: 'doc', content: [{ type: 'paragraph' }] })

const validId = (id: unknown): id is string => typeof id === 'string' && /^[0-9a-f]{8}-[0-9a-f-]{27,}$/i.test(id)
const parsedStyle = (element: HTMLElement) => element.getAttribute('style') || ''
const styleWidth = (element: HTMLElement) => /(?:^|;)\s*width\s*:\s*(\d+(?:\.\d+)?)%/i.exec(parsedStyle(element))?.[1]
const styleAlign = (element: HTMLElement) => {
  const style = parsedStyle(element)
  if (/margin-left\s*:\s*auto/i.test(style) && /margin-right\s*:\s*0(?:px)?/i.test(style)) return 'right'
  if (/margin-left\s*:\s*0(?:px)?/i.test(style) && /margin-right\s*:\s*auto/i.test(style)) return 'left'
  if (/margin-left\s*:\s*auto/i.test(style) && /margin-right\s*:\s*auto/i.test(style)) return 'center'
  return 'center'
}
const referenceTypes = new Set(['finance_manual_record', 'finance_ledger_event', 'collection', 'project', 'task', 'steam', 'manictime_app'])
export const isValidSteamTargetId = (id: unknown): id is string => {
  if (typeof id !== 'string' || !/^[1-9][0-9]*:[1-9][0-9]*$/.test(id)) return false
  const [snapshot, appid] = id.split(':')
  try { return BigInt(snapshot) <= 9223372036854775807n && BigInt(appid) <= 2147483647n } catch { return false }
}
export function referenceTargets(value: unknown): ReferenceTarget[] {
  if (!Array.isArray(value)) return []
  return value.filter(target => target && referenceTypes.has(target.type) && (target.type === 'steam' ? isValidSteamTargetId(target.id) : target.type === 'manictime_app' ? /^\d{4}-\d{2}-\d{2}:[1-9]\d*$/.test(target.id) : validId(target.id))).map(target => ({ type: target.type, id: target.id }))
}
export function documentReferences(doc: RichDoc): { ref_id: string; targets: ReferenceTarget[]; label: string }[] {
  const refs = new Map<string, { ref_id: string; targets: ReferenceTarget[]; label: string }>()
  const visit = (node: JSONContent) => {
    if (node.type === 'lifeReference' && validId(node.attrs?.refId)) refs.set(node.attrs!.refId, { ref_id: node.attrs!.refId, targets: referenceTargets(node.attrs?.targets), label: String(node.attrs?.label || '关联记录') })
    node.content?.forEach(visit)
  }
  visit(doc)
  return [...refs.values()]
}

export function normalizeDocument(value: unknown): RichDoc {
  if (!value || typeof value !== 'object' || (value as RichDoc).type !== 'doc') return emptyDoc()
  const walk = (node: JSONContent): JSONContent => {
    const attrs = { ...(node.attrs || {}) }
    if (node.type === 'lifeReference') {
      attrs.refId = validId(attrs.refId) ? attrs.refId : null
      attrs.label = String(attrs.label || '关联记录').slice(0, 160)
      attrs.targets = referenceTargets(attrs.targets)
    }
    if (node.type === 'image' || node.type === 'attachment') {
      const assetId = validId(attrs.assetId) ? attrs.assetId : null
      const localId = typeof attrs.localId === 'string' ? attrs.localId : null
      attrs.assetId = assetId
      attrs.localId = localId
      if (node.type === 'image') {
        attrs.width = normalizeImageWidth(attrs.width)
        attrs.align = normalizeImageAlign(attrs.align)
        attrs.src = assetId ? imageUrl(assetId) : typeof attrs.src === 'string' && attrs.src.startsWith('blob:') ? attrs.src : ''
        attrs.alt = typeof attrs.alt === 'string' ? attrs.alt.slice(0, 255) : ''
      } else {
        attrs.name = typeof attrs.name === 'string' ? attrs.name.slice(0, 255) : '附件'
      }
    }
    return { ...node, attrs, ...(node.content ? { content: node.content.map(walk) } : {}) }
  }
  return walk(value as RichDoc)
}

export function documentAssetIds(doc: RichDoc): string[] {
  const ids = new Set<string>()
  const visit = (node: JSONContent) => {
    if ((node.type === 'image' || node.type === 'attachment') && validId(node.attrs?.assetId)) ids.add(node.attrs!.assetId)
    node.content?.forEach(visit)
  }
  visit(doc)
  return [...ids]
}

export function documentLocalIds(doc: RichDoc): string[] {
  const ids = new Set<string>()
  const visit = (node: JSONContent) => {
    if ((node.type === 'image' || node.type === 'attachment') && typeof node.attrs?.localId === 'string') ids.add(node.attrs.localId)
    node.content?.forEach(visit)
  }
  visit(doc)
  return [...ids]
}

export function replaceMedia(doc: RichDoc, localId: string, assetId: string): RichDoc {
  const visit = (node: JSONContent): JSONContent => {
    const changed = node.attrs?.localId === localId && (node.type === 'image' || node.type === 'attachment')
    const attrs = changed ? { ...node.attrs, localId: null, assetId, ...(node.type === 'image' ? { src: imageUrl(assetId) } : {}) } : node.attrs
    return { ...node, ...(attrs ? { attrs } : {}), ...(node.content ? { content: node.content.map(visit) } : {}) }
  }
  return visit(doc)
}

export function withLocalUrls(doc: RichDoc, urls: Map<string, string>): RichDoc {
  const visit = (node: JSONContent): JSONContent => ({
    ...node,
    ...(node.type === 'image' && typeof node.attrs?.localId === 'string' && urls.has(node.attrs.localId)
      ? { attrs: { ...node.attrs, src: urls.get(node.attrs.localId) } } : {}),
    ...(node.content ? { content: node.content.map(visit) } : {}),
  })
  return visit(doc)
}

export function stripLocalUrls(doc: RichDoc): RichDoc {
  const visit = (node: JSONContent): JSONContent => ({
    ...node,
    ...(node.type === 'image' && typeof node.attrs?.localId === 'string'
      ? { attrs: { ...node.attrs, src: '' } } : {}),
    ...(node.content ? { content: node.content.map(visit) } : {}),
  })
  return visit(doc)
}

export function canonicalDocument(doc: RichDoc): RichDoc {
  const visit = (node: JSONContent): JSONContent => {
    if (node.type === 'lifeReference') {
      if (!validId(node.attrs?.refId)) throw new Error('正文关联缺少身份，请移除后重新插入。')
      return { type: 'lifeReference', attrs: { refId: node.attrs!.refId, label: String(node.attrs?.label || '关联记录').slice(0, 160), targets: referenceTargets(node.attrs?.targets) } }
    }
    if (node.type === 'image') {
      const assetId = node.attrs?.assetId
      if (!validId(assetId)) throw new Error('正文中有图片尚未上传。')
      return { ...node, attrs: { assetId, src: imageUrl(assetId), width: normalizeImageWidth(node.attrs?.width), align: normalizeImageAlign(node.attrs?.align), alt: String(node.attrs?.alt || '') }, ...(node.content ? { content: node.content.map(visit) } : {}) }
    }
    if (node.type === 'attachment') {
      const assetId = node.attrs?.assetId
      if (!validId(assetId)) throw new Error('正文中有附件尚未上传。')
      return { ...node, attrs: { assetId, name: String(node.attrs?.name || '附件') }, ...(node.content ? { content: node.content.map(visit) } : {}) }
    }
    const allowed: Record<string, string[]> = {
      heading: ['level'], orderedList: ['start'], codeBlock: ['language'],
      tableCell: ['colspan', 'rowspan', 'colwidth'], tableHeader: ['colspan', 'rowspan', 'colwidth'],
    }
    const keys = allowed[node.type || ''] || []
    const attrs = Object.fromEntries(keys.filter(key => node.attrs?.[key] !== undefined).map(key => [key, node.attrs![key]]))
    if (node.type === 'orderedList') attrs.start = Number(attrs.start || 1)
    const marks = node.marks?.map(mark => {
      if (mark.type !== 'link') return { type: mark.type }
      const linkAttrs = Object.fromEntries(['href', 'target', 'rel', 'class'].filter(key => mark.attrs?.[key] !== undefined).map(key => [key, mark.attrs![key]]))
      return { type: 'link', attrs: linkAttrs }
    })
    return {
      type: node.type,
      ...(Object.keys(attrs).length ? { attrs } : {}),
      ...(node.text !== undefined ? { text: node.text } : {}),
      ...(marks?.length ? { marks } : {}),
      ...(node.content ? { content: node.content.map(visit) } : {}),
    }
  }
  return visit(doc)
}

export const LifeImage = Image.extend({
  addAttributes() {
    return {
      ...this.parent?.(),
      assetId: { default: null, parseHTML: element => element.getAttribute('data-asset-id'), renderHTML: attributes => attributes.assetId ? { 'data-asset-id': attributes.assetId } : {} },
      localId: { default: null, parseHTML: element => element.getAttribute('data-local-id'), renderHTML: attributes => attributes.localId ? { 'data-local-id': attributes.localId } : {} },
      width: { default: 100, parseHTML: element => normalizeImageWidth(element.getAttribute('data-width') ?? styleWidth(element)), renderHTML: attributes => ({ 'data-width': normalizeImageWidth(attributes.width) }) },
      align: { default: 'center', parseHTML: element => normalizeImageAlign(element.getAttribute('data-align') ?? styleAlign(element)), renderHTML: attributes => ({ 'data-align': normalizeImageAlign(attributes.align) }) },
    }
  },
  renderHTML({ HTMLAttributes }) {
    const width = normalizeImageWidth(HTMLAttributes['data-width'] ?? HTMLAttributes.width)
    const align = normalizeImageAlign(HTMLAttributes['data-align'] ?? HTMLAttributes.align)
    return ['img', { ...HTMLAttributes, 'data-width': width, 'data-align': align, style: imageStyle(width, align) }]
  },
}).configure({ inline: false, allowBase64: false })

export const LifeReference = Node.create({
  name: 'lifeReference', group: 'inline', inline: true, atom: true, selectable: true, marks: '',
  addAttributes() {
    return {
      refId: { default: null, parseHTML: element => element.getAttribute('data-ref-id') },
      label: { default: '关联记录', parseHTML: element => element.textContent || '关联记录' },
      targets: { default: [], parseHTML: element => { try { return referenceTargets(JSON.parse(element.getAttribute('data-targets') || '[]')) } catch { return [] } } },
    }
  },
  parseHTML() { return [{ tag: 'span[data-life-reference]' }] },
  renderHTML({ node }) {
    return ['span', { 'data-life-reference': '', 'data-ref-id': node.attrs.refId || '', 'data-targets': JSON.stringify(referenceTargets(node.attrs.targets)), class: 'life-reference', role: 'button', tabindex: '0', 'aria-label': `查看关联：${String(node.attrs.label || '关联记录')}`, contenteditable: 'false' }, String(node.attrs.label || '关联记录')]
  },
})

export const LifeAttachment = Node.create({
  name: 'attachment',
  group: 'block',
  atom: true,
  draggable: true,
  addAttributes() {
    return {
      assetId: { default: null, parseHTML: element => element.getAttribute('data-asset-id') },
      localId: { default: null, parseHTML: element => element.getAttribute('data-local-id') },
      name: { default: '附件', parseHTML: element => element.getAttribute('data-name') || '附件' },
    }
  },
  parseHTML() { return [{ tag: 'div[data-life-attachment]' }] },
  renderHTML({ HTMLAttributes }) {
    const id = validId(HTMLAttributes.assetId) ? HTMLAttributes.assetId : ''
    const name = typeof HTMLAttributes.name === 'string' ? HTMLAttributes.name : '附件'
    return ['div', { 'data-life-attachment': '', 'data-asset-id': id, 'data-local-id': HTMLAttributes.localId || '', 'data-name': name, class: 'life-attachment' },
      id ? ['a', { href: imageUrl(id), download: name }, `下载附件：${name}`] : ['span', {}, `待上传附件：${name}`]]
  },
})

function escapeText(value: string): string { return value.replace(/([\\`*_{}\[\]<>|])/g, '\\$1') }
function inline(node: JSONContent): string {
  if (node.type === 'lifeReference') return `〔${escapeText(String(node.attrs?.label || '关联记录'))}〕`
  if (node.type === 'hardBreak') return '  \n'
  if (node.type === 'image') {
    const id = node.attrs?.assetId
    return validId(id) ? `![${escapeText(String(node.attrs?.alt || '图片'))}](${imageUrl(id)})` : `![${escapeText(String(node.attrs?.alt || '待上传图片'))}]()`
  }
  let text = node.type === 'text' ? escapeText(node.text || '') : (node.content || []).map(inline).join('')
  for (const mark of node.marks || []) {
    if (mark.type === 'bold') text = `**${text}**`
    if (mark.type === 'italic') text = `*${text}*`
    if (mark.type === 'strike') text = `~~${text}~~`
    if (mark.type === 'code') text = `\`${text}\``
    if (mark.type === 'link' && typeof mark.attrs?.href === 'string' && /^https?:\/\//.test(mark.attrs.href)) text = `[${text}](${mark.attrs.href})`
  }
  return text
}
function block(node: JSONContent, depth = 0): string {
  const text = () => (node.content || []).map(inline).join('')
  switch (node.type) {
    case 'paragraph': return text()
    case 'heading': return `${'#'.repeat(Math.min(6, Math.max(1, Number(node.attrs?.level) || 2)))} ${text()}`
    case 'horizontalRule': return '---'
    case 'codeBlock': return `\`\`\`${node.attrs?.language || ''}\n${(node.content || []).map(n => n.text || '').join('')}\n\`\`\``
    case 'blockquote': return (node.content || []).map(child => block(child, depth + 1)).join('\n\n').split('\n').map(line => `> ${line}`).join('\n')
    case 'bulletList': return (node.content || []).map(item => `- ${(item.content || []).map(child => block(child, depth + 1)).join('\n  ')}`).join('\n')
    case 'orderedList': return (node.content || []).map((item, index) => `${Number(node.attrs?.start || 1) + index}. ${(item.content || []).map(child => block(child, depth + 1)).join('\n   ')}`).join('\n')
    case 'image': return inline(node)
    case 'attachment': return validId(node.attrs?.assetId) ? `[附件：${escapeText(String(node.attrs?.name || '附件'))}](${imageUrl(node.attrs!.assetId)})` : `附件：${escapeText(String(node.attrs?.name || '待上传'))}`
    case 'table': {
      const rows = (node.content || []).map(row => (row.content || []).map(cell => (cell.content || []).map(child => block(child, depth + 1)).join(' ').replace(/\n/g, '<br>')))
      const cols = Math.max(1, ...rows.map(row => row.length))
      const render = (row: string[]) => `| ${Array.from({ length: cols }, (_, i) => row[i] || '').join(' | ')} |`
      return rows.length ? [render(rows[0]), render(Array(cols).fill('---')), ...rows.slice(1).map(render)].join('\n') : ''
    }
    default: return (node.content || []).map(child => block(child, depth + 1)).join('\n\n')
  }
}
export function toMarkdown(doc: RichDoc): string { return (doc.content || []).map(node => block(node)).filter(Boolean).join('\n\n').trim() }

export function legacyMarkdownHtml(source: string): string {
  const html = marked.parse(source, { async: false }) as string
  return DOMPurify.sanitize(html, { USE_PROFILES: { html: true }, FORBID_TAGS: ['img', 'style', 'svg', 'math'], FORBID_ATTR: ['style'], ALLOWED_URI_REGEXP: /^(?:https?:|\/|#)/i })
}
