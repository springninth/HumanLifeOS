import test from 'node:test'
import assert from 'node:assert/strict'
import {isStatisticsFinance,statisticsEvidenceDisplay,statisticsFinanceFacts} from './statistics-evidence.ts'

test('generic capture title yields to actual body heading or first sentence',()=>{
 const heading={source_type:'capture',id:'1',title:'随手记',text:'# 早餐后腹泻\n\n早起后吃了早餐。'}
 assert.equal(statisticsEvidenceDisplay(heading).title,'早餐后腹泻')
 assert.match(statisticsEvidenceDisplay(heading).preview,/早起后/)
 const plain={source_type:'capture',id:'2',title:'随手记',text:'今天去图书馆读书。随后写了笔记。'}
 assert.equal(statisticsEvidenceDisplay(plain).title,'今天去图书馆读书。')
 assert.match(statisticsEvidenceDisplay(plain).preview,/随后写了笔记/)
})

test('bill facts use actual structured fields or labelled observation text',()=>{
 const manual={source_type:'finance_manual_record',id:'3',title:'早餐',amount:12.5,kind:'expense',category:'餐饮'}
 assert.ok(isStatisticsFinance(manual))
 assert.deepEqual(statisticsFinanceFacts(manual),['金额 ¥12.50','类型 支出','类别 餐饮'])
 const observation={source_type:'finance_observation',id:'4',title:'微信 · 商家',text:'交易时间 10:28；方向 支出；金额 12.50元；状态 成功；类型 餐饮；商品 早餐'}
 assert.deepEqual(statisticsFinanceFacts(observation),['方向 支出','金额 12.50元','状态 成功','类型 餐饮'])
 assert.equal(isStatisticsFinance({source_type:'capture',id:'5'}),false)
})
