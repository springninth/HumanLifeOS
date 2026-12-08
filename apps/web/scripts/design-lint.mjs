// Design guard for Vue component styles and shared CSS. tokens.css is the only
// place where concrete design values are defined.
// Usage: node scripts/design-lint.mjs [--strict]
// Default and --strict modes fail on violations. No baseline is checked in.
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const src = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'src')
const violations = []
const rules = [
  ['raw-color', /(?:#[0-9a-f]{3,8}\b|\b(?:rgb|hsl)a?\s*\()/i, 'replace literal colors with a design token'],
  ['raw-font-size', /(?<![\w-])(?:\d+(?:\.\d+)?|\.\d+)\s*(?:px|pt|rem|em)\b/i, 'use a --text-* token for every font size'],
  ['tiny-font', /^(?:[0-9](?:\.\d+)?|1[01](?:\.\d+)?)\s*(?:px|pt)$/i, 'use a font-size token (minimum 12px)'],
  ['off-scale-radius', /^(?!.*var\().*(?:\d+(?:\.\d+)?px|\d+(?:\.\d+)?rem)(?:\s|$)/i, 'use a --radius-* token'],
  ['raw-shadow', /^(?!none$|var\(--(?:shadow-[\w-]+|ring)\))(?=.*\d)(?=.*(?:px|rem|em|var\())/i, 'use a --shadow-* token or --ring'],
  ['serif-font', /(?:Georgia|Songti|宋体|(?<!sans-)\bserif\b)/i, 'use var(--font-sans) or var(--font-mono)'],
]

function walkVue(dir, files = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) walkVue(full, files)
    else if (entry.name.endsWith('.vue')) files.push(full)
  }
  return files
}

function stripComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, comment => comment.replace(/[^\n]/g, ' '))
}

function styleSources(file, source) {
  if (file.endsWith('.css')) return [{ text: source, startLine: 1 }]
  const blocks = []
  for (const match of source.matchAll(/<style\b[^>]*>([\s\S]*?)<\/style\s*>/gi)) {
    const openingTagEnd = match[0].indexOf('>') + 1
    const beforeContent = source.slice(0, match.index + openingTagEnd)
    blocks.push({ text: match[1], startLine: beforeContent.split('\n').length })
  }
  return blocks
}

function checkDeclaration(file, line, property, value) {
  const normalized = value.trim().replace(/\s*!important\s*$/i, '').trim()
  if (!normalized) return
  for (const [name, rule, hint] of rules) {
    if (name === 'raw-color' && !property.startsWith('--') && !/^(?:color|background|background-color|border(?:-[\w]+)?(?:-color)?|outline(?:-[\w]+)?|box-shadow|text-shadow|text-decoration-color|fill|stroke|stop-color|caret-color|accent-color|(?:-webkit-)?mask-image)$/i.test(property)) continue
    if (name === 'raw-font-size' && property.toLowerCase() !== 'font-size') continue
    if (name === 'tiny-font' && property.toLowerCase() !== 'font-size') continue
    if (name === 'off-scale-radius' && property.toLowerCase() !== 'border-radius') continue
    if (name === 'raw-shadow' && !/^(?:box-shadow|text-shadow)$/i.test(property)) continue
    if (name === 'serif-font' && property.toLowerCase() !== 'font-family') continue
    if (rule.test(normalized)) violations.push({ file: path.relative(src, file).replaceAll('\\', '/'), line, property, name, hint })
  }
}

// These two chart palettes feed SVG/CSS presentation directly; keep their
// colors token-backed just like their adjacent component styles.
for (const name of ['AnalyticsPage.vue', 'FinanceDashboard.vue']) {
  const file = path.join(src, name)
  if (!fs.existsSync(file)) continue
  const source = fs.readFileSync(file, 'utf8')
  const script = source.match(/<script\b[^>]*>([\s\S]*?)<\/script\s*>/i)?.[1] ?? ''
  for (const match of script.matchAll(/#[0-9a-f]{3,8}\b/gi)) {
    const line = script.slice(0, match.index).split('\n').length
    violations.push({ file: name, line, property: 'chart palette', name: 'raw-color', hint: 'replace literal colors with a --viz-* token' })
  }
}

const files = walkVue(src)
for (const entry of fs.readdirSync(path.join(src, 'styles'), { withFileTypes: true })) {
  if (entry.isFile() && entry.name.endsWith('.css') && entry.name !== 'tokens.css') files.push(path.join(src, 'styles', entry.name))
}

for (const file of files) {
  const source = fs.readFileSync(file, 'utf8')
  for (const block of styleSources(file, source)) {
    const clean = stripComments(block.text)
    for (const match of clean.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
      const bodyStart = match.index + match[0].indexOf('{') + 1
      const declarations = match[2]
      let offset = 0
      for (const declaration of declarations.split(';')) {
        const colon = declaration.indexOf(':')
        if (colon >= 0) {
          const property = declaration.slice(0, colon).trim()
          if (/^[\w-]+$/.test(property)) {
            const line = block.startLine + clean.slice(0, bodyStart + offset).split('\n').length - 1
            checkDeclaration(file, line, property, declaration.slice(colon + 1))
          }
        }
        offset += declaration.length + 1
      }
    }
  }
}

for (const item of violations) console.log(`${item.file}:${item.line}  ${item.name} (${item.property}): ${item.hint}`)
console.log(violations.length ? `\n${violations.length} design violation(s).` : 'design-lint: clean.')
if (violations.length) process.exitCode = 1
