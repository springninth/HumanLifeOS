import assert from 'node:assert/strict'
import test from 'node:test'
import {candidateCanConfirm,candidateDefaultSelected,candidateDisplayTitle,hasNewProposal,understandingTargetSummary,confirmationReceiptsComplete,amountLabel,financeKindLabel} from './record-understanding-rules.ts'
const proposal={event:{event_date:'2026-10-13',category:'生活',title:'购买游戏',body:'购买游戏。',status:'occurred'},finance:{event_date:'2026-10-13',title:'购买游戏',kind:'expense',amount:'20.00'},collection:null}
const candidate={id:'test-candidate',revision:1,status:'pending',classification:'occurred',quote:'花20元购买游戏。',confirmable:true,reason:null,existing_targets:[],proposal}
test('plans, negations and uncertain narratives never preselect or confirm as facts',()=>{
  for(const classification of ['planned','negated','uncertain']){const item={...candidate,classification};assert.equal(candidateDefaultSelected(item),false);assert.equal(candidateCanConfirm(item),false)}
})
test('unknown date must be filled for every proposed fact and stays unselected initially',()=>{
  const item={...candidate,confirmable:false,reason:'事项实际日期未知，请核对日期后确认。',proposal:{...proposal,event:{...proposal.event,event_date:null},finance:{...proposal.finance,event_date:null}}}
  assert.equal(candidateDefaultSelected(item),false)
  assert.equal(candidateCanConfirm(item,{...item.proposal,event:{...item.proposal.event,event_date:'2026-10-12'}}),false)
  assert.equal(candidateCanConfirm(item,proposal),true)
})
test('unknown amount can be completed, but stale or unavailable evidence cannot be bypassed',()=>{
  const missing={...candidate,confirmable:false,reason:'实际金额未知，请补全后确认。',proposal:{...proposal,finance:{...proposal.finance,amount:null}}}
  assert.equal(candidateDefaultSelected(missing),false)
  assert.equal(candidateCanConfirm(missing,proposal),true)
  assert.equal(candidateCanConfirm({...missing,reason:'原文版本已变化，旧建议不可确认。'},proposal),false)
  assert.equal(candidateCanConfirm({...missing,existing_targets:[{type:'collection',id:'gone',available:false}]},proposal),false)
})
test('registered candidates cannot be confirmed again; existing-only refs do not create facts',()=>{
  assert.equal(candidateCanConfirm({...candidate,status:'accepted'}),false)
  assert.equal(candidateCanConfirm({...candidate,proposal:{event:null,finance:null,collection:null}}),false)
})
test('existing-only groups use existing titles and provide no empty editor or registration checkbox',()=>{
  const item={...candidate,proposal:{event:null,finance:null,collection:null},existing_targets:[{type:'collection',id:'existing-item',available:true,item:{title:'已购游戏'}},{type:'event',id:'existing-event',available:true,item:{title:'购买游戏活动'}}]}
  assert.equal(hasNewProposal(item.proposal),false)
  assert.equal(candidateDisplayTitle(item),'购买游戏活动')
  assert.equal(candidateDisplayTitle({...item,existing_targets:[]}),item.quote)
})
test('receipt must prove accepted candidate and all expected target kinds with valid identities',()=>{
  const id='975e161a-d538-4ab6-915f-570ed053bdc7',financeId='a0190ff2-6554-4992-a566-b7ea7343b188'
  const targets=[{type:'event',id,available:true},{type:'finance_manual_record',id:financeId,available:true}]
  const result={candidates:[{...candidate,status:'accepted'}],receipts:[{candidate_id:candidate.id,targets}]}
  const selections=[{candidate_id:candidate.id,revision:1}]
  assert.equal(confirmationReceiptsComplete(result,selections),true)
  assert.equal(confirmationReceiptsComplete({...result,candidates:[candidate]},selections),false)
  assert.equal(confirmationReceiptsComplete({...result,receipts:[{candidate_id:candidate.id,targets:targets.slice(0,1)}]},selections),false)
  assert.equal(confirmationReceiptsComplete({...result,receipts:[{candidate_id:candidate.id,targets:[targets[0],{...targets[1],id:'not-an-id'}]}]},selections),false)
})
test('unknown amount stays unknown and every financial kind is distinguished',()=>{
  assert.equal(amountLabel(null),'金额待补充');assert.equal(amountLabel(''),'金额待补充')
  assert.deepEqual(['expense','income','refund','transfer'].map(financeKindLabel),['支出','收入','退款','转账'])
})
test('edited invalid amount or missing title blocks batch inclusion',()=>{
  for(const amount of ['0','-1','abc','20.001',''])assert.equal(candidateCanConfirm(candidate,{...proposal,finance:{...proposal.finance,amount}}),false)
  assert.equal(candidateCanConfirm(candidate,{...proposal,event:{...proposal.event,title:' '}}),false)
})
test('existing targets show current identities without disguising unavailable objects as new facts',()=>{
  assert.equal(understandingTargetSummary({type:'finance_manual_record',id:'fact',available:true,item:{title:'已有购买',amount:'20.00'}}),'已有购买 · ¥20.00')
  assert.equal(understandingTargetSummary({type:'collection',id:'fact',available:false,item:{title:'旧物品'}}),'原记录已删除或暂不可用')
})
