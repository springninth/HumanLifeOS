import assert from 'node:assert/strict'
import test from 'node:test'
import { evidenceDisplay, withoutRepeatedHeading, cleanTechnicalPreview } from './evidence-display.ts'

test('Markdown escape and heading remain readable without repeating heading in preview',()=>{
  const display=evidenceDisplay(null,'# DJlife\\_OS\n\n今天改进**人生资料检索**，保留 `D:\\Life0S_DJ`。')
  assert.equal(display.title,'DJlife_OS')
  assert.equal(display.preview,'今天改进人生资料检索，保留 D:\\Life0S_DJ。')
  assert.ok(!display.preview.includes('DJlife'))
})
test('rich document first h1 is the title and media/reference labels stay in body preview',()=>{
  const doc={type:'doc',content:[{type:'heading',attrs:{level:1},content:[{type:'text',text:'DJlife_OS'}]},{type:'paragraph',content:[{type:'text',text:'买了一个游戏。'},{type:'lifeReference',attrs:{label:'支出 ¥20.00'}}]}]}
  assert.deepEqual(evidenceDisplay(doc),{title:'DJlife_OS',preview:'买了一个游戏。支出 ¥20.00',plain:'DJlife_OS\n\n买了一个游戏。支出 ¥20.00'})
})
test('no-heading excerpt uses a brief title and following prose; a one-line note does not duplicate',()=>{
  assert.equal(evidenceDisplay(null,'学习英语。然后去图书馆。').preview,'然后去图书馆。')
  assert.equal(evidenceDisplay(null,'今天去图书馆').preview,'')
})
test('source Markdown is unchanged by display projection',()=>{
  const original='# 真实\\_标题\n\n- 第一件事\n- 第二件事'
  const display=evidenceDisplay(null,original)
  assert.equal(display.title,'真实_标题');assert.equal(display.preview,'第一件事 第二件事')
  assert.equal(original,'# 真实\\_标题\n\n- 第一件事\n- 第二件事')
})
test('reader removes only repeated display heading without mutating original richdoc or Markdown',()=>{
  const original='# DJlife\\_OS\n\n正文。\n\n## 小标题\n\n保留。'
  assert.equal(withoutRepeatedHeading(null,original,'DJlife_OS').markdown,'正文。\n\n## 小标题\n\n保留。')
  const doc={type:'doc',content:[{type:'heading',attrs:{level:1},content:[{type:'text',text:'标题'}]},{type:'paragraph',content:[{type:'text',text:'正文'}]}]}
  assert.equal(withoutRepeatedHeading(doc,'','标题').doc.content.length,1)
  assert.equal(doc.content.length,2)
})

test('display-only import cleanup keeps the life content while hiding known technical scaffolding',()=>{
  const source='# 保研日期记录：2026-01-01\n日期取自汇总表中的事项日期或邮件头原始日期。\n## 事项\n- 准备材料；SHA-256: '+ 'a'.repeat(64)+'\n（汇总第23行）'
  const clean=cleanTechnicalPreview(source)
  assert.ok(clean.includes('准备材料'));assert.ok(!clean.includes('保研日期记录'));assert.ok(!clean.includes('SHA-256'));assert.ok(source.includes('SHA-256'))
})
