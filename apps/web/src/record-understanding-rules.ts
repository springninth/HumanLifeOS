import type { PlannedTaskInput, UnderstandingCandidate, UnderstandingProposal, UnderstandingTarget, UnderstandingState, UnderstandingSelection, UnderstandingFrozen, MemoryUnderstandingCandidate,UnderstandingChunkEvidence,AssociationUnderstandingCandidate } from './record-understanding'
export function understandingEvidenceReady(state:UnderstandingState|null,evidence:UnderstandingChunkEvidence){
  return !evidence.chunk_id||state?.chunks?.some(chunk=>chunk.id===evidence.chunk_id&&chunk.status==='succeeded')===true
}
export function proposalDatesReady(proposal: UnderstandingProposal): boolean {
  const valid = (value: unknown) => typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value)
  return (!proposal.event || valid(proposal.event.event_date)) && (!proposal.finance || valid(proposal.finance.event_date)) && (!proposal.collection || valid(proposal.collection.occurred_on))
}
export function candidateCanConfirm(candidate: UnderstandingCandidate, proposal = candidate.proposal) {
  const amount = proposal.finance?.amount
  const validAmount = !proposal.finance || (/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(String(amount)) && Number(amount) > 0)
  const named = (!proposal.event || !!(proposal.event.title.trim() && proposal.event.category.trim() && proposal.event.body.trim())) && (!proposal.finance || !!proposal.finance.title.trim()) && (!proposal.collection || !!(proposal.collection.title.trim() && proposal.collection.kind.trim()))
  const correctable = /(?:日期|金额).*未知|(?:日期|金额).*补全/.test(candidate.reason || '')
  const unavailable = candidate.existing_targets.some(target => !target.available)
  return candidate.status === 'pending' && candidate.classification === 'occurred' && !unavailable && !!(proposal.event || proposal.finance || proposal.collection) && proposalDatesReady(proposal) && validAmount && named && (candidate.confirmable || correctable)
}
export function candidateDefaultSelected(candidate: UnderstandingCandidate) { return candidate.confirmable && candidateCanConfirm(candidate) }
/** Limits apply to this confirmation batch, never to the retained job results. */
export function understandingBatchAllows(kind:'record'|'memory'|'association',records:number,memories:number,associations=0){
  return records+memories+associations<20&&(kind==='record'?records<12:kind==='memory'?memories<4:associations<4)
}
export function understandingBatchValid(records:number,memories:number,associations=0){
  return [records,memories,associations].every(value=>Number.isInteger(value)&&value>=0)&&records<=12&&memories<=4&&associations<=4&&records+memories+associations>0&&records+memories+associations<=20
}
export function associationCandidateCanConfirm(candidate:AssociationUnderstandingCandidate){
  const type=candidate.target.type,slot=type.startsWith('finance_')?'finance':type==='collection'?'collection':null
  return candidate.status==='pending'&&candidate.confirmable&&!candidate.stale&&candidate.target.available&&candidate.target.version_current!==false&&['project','task','finance_manual_record','finance_ledger_event','collection'].includes(type)&&candidate.target.status!=='archived'&&(candidate.fact_slot??null)===slot
}
export function hasNewProposal(proposal: UnderstandingProposal) { return !!(proposal.event || proposal.finance || proposal.collection) }
export function candidateDisplayTitle(candidate: UnderstandingCandidate, proposal = candidate.proposal) {
  const existing = candidate.existing_targets.find(target => target.type === 'event' && (target.item?.title || target.item?.name)) || candidate.existing_targets.find(target => target.item?.title || target.item?.name)
  return proposal.event?.title || proposal.finance?.title || proposal.collection?.title || String(existing?.item?.title || existing?.item?.name || candidate.quote.trim().slice(0, 48))
}
export function understandingTargetSummary(target: UnderstandingTarget) {
  if (!target.available) return '原记录已删除或暂不可用'
  const item = target.item || {}, title = String(item.title || item.name || '已关联记录')
  return target.type.startsWith('finance_') && item.amount != null ? `${title} · ¥${Number(item.amount).toFixed(2)}` : title
}
export function financeKindLabel(kind: string) { return ({expense:'支出',income:'收入',refund:'退款',transfer:'转账'} as Record<string,string>)[kind] || '收支' }
export function amountLabel(value: unknown) { return value !== null && value !== undefined && value !== '' && Number.isFinite(Number(value)) ? `¥${Number(value).toFixed(2)}` : '金额待补充' }
export function confirmationReceiptsComplete(state: UnderstandingState, selections: UnderstandingSelection[]): boolean {
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
  const types = new Set(['event','finance_manual_record','finance_ledger_event','collection'])
  return selections.length > 0 && selections.every(selection => {
    const candidate = state.candidates.find(item => item.id === selection.candidate_id)
    const receipt = state.receipts.find(item => item.candidate_id === selection.candidate_id)
    if (!candidate || candidate.status !== 'accepted' || !receipt?.targets.length) return false
    if (receipt.targets.some(target => !types.has(target.type) || !uuid.test(target.id) || typeof target.available !== 'boolean')) return false
    const proposal = selection.proposal || candidate.proposal
    if (proposal.event && !receipt.targets.some(target => target.type === 'event')) return false
    if (proposal.finance && !receipt.targets.some(target => target.type === 'finance_manual_record')) return false
    if (proposal.collection && !receipt.targets.some(target => target.type === 'collection')) return false
    return candidate.existing_targets.every(target => receipt.targets.some(value => value.type === target.type && value.id === target.id)||state.association_candidates?.some(reference=>{
      if(reference.status!=='accepted'||!reference.fact_slot||reference.target.type!==target.type||reference.target.id!==target.id||!Number.isInteger(candidate.quote_start)||!Number.isInteger(candidate.quote_end)||!Number.isInteger(reference.quote_start)||!Number.isInteger(reference.quote_end)||candidate.quote_start!>=reference.quote_end!||reference.quote_start!>=candidate.quote_end!)return false
      const proof=state.association_receipts?.find(item=>item.candidate_id===reference.id&&item.status==='accepted')
      return proof?.target?.type===reference.target.type&&proof.target.id===reference.target.id&&proof.target.version===reference.target.version&&proof.fact_slot===reference.fact_slot&&proof.source.type===state.source.type&&proof.source.id===state.source.id&&proof.source.revision===state.source.revision&&proof.quote_start===reference.quote_start&&proof.quote_end===reference.quote_end
    })===true)
  })
}
export function memoryCandidateCanConfirm(candidate:MemoryUnderstandingCandidate,claim=candidate.claim){
  const activeExisting=candidate.existing_memory?.status==='active'
  const primaryState=candidate.existing_memory?.primary_source_review_state||candidate.existing_memory?.source_review_state
  // Only the explicit new-server capability can authorize fresh evidence when
  // an existing memory's primary source is stale. The candidate itself must pass.
  const freshEvidence=activeExisting&&candidate.confirmable===true&&['add_evidence','reuse_evidence'].includes(candidate.confirmation_effect||'')
  const activeSourceReady=!activeExisting||freshEvidence||(candidate.existing_memory?.available!==false&&(!primaryState||primaryState==='current'))
  return candidate.status==='pending'&&(candidate.basis==='explicit'||candidate.basis==='inferred'&&!!candidate.automation&&candidate.confirmable===true)&&candidate.confirmable!==false&&!candidate.stale&&activeSourceReady&&claim.trim().length>0&&claim.trim().length<=2000
}
export function memoryCandidateCanReplace(candidate:MemoryUnderstandingCandidate,claim=candidate.claim){
  const old=candidate.change_proposal?.replaces
  return !!old&&candidate.replace_confirmable===true&&candidate.status==='pending'&&(candidate.basis==='explicit'||candidate.basis==='inferred'&&!!candidate.automation&&candidate.confirmable===true)&&!candidate.stale&&claim.trim().length>0&&claim.trim().length<=2000&&claim.trim()!==old.claim.trim()&&Number.isInteger(Number(old.version))&&Number(old.version)>0
}
export const memoryKindLabel=(kind:string)=>({fact:'阶段自述 / 事实',experience:'经历与反思',preference:'偏好 / 帮助方式'} as Record<string,string>)[kind]||'本人认识'
export function confirmationBundleComplete(state:UnderstandingState,body:UnderstandingFrozen['body']):boolean{
  const memories=body.memory_selections||[]
  const associations=body.association_selections||[]
  const tasks=body.task_selections||[]
  if(!body.selections.length&&!tasks.length&&!memories.length&&!associations.length)return false
  if(!tasks.every(selection=>{
    const candidate=state.candidates.find(item=>item.id===selection.candidate_id),receipt=state.task_receipts?.find(item=>item.candidate_id===selection.candidate_id)
    if(!candidate||candidate.status!=='accepted'||!receipt||receipt.action!=='create_todo'||receipt.revision!==candidate.revision||receipt.source_reference.type!==state.source.type||receipt.source_reference.id!==state.source.id||receipt.source_reference.version!==String(body.source_revision)||!Number.isInteger(receipt.quote_start)||!Number.isInteger(receipt.quote_end)||receipt.quote_start>=receipt.quote_end||receipt.quote_start!==candidate.quote_start||receipt.quote_end!==candidate.quote_end)return false
    const target=receipt.target,item=target.item
    return target.type==='task'&&/^[0-9a-f-]{36}$/i.test(target.id)&&Number.isInteger(target.revision)&&target.revision>0&&target.version===String(target.revision)&&typeof target.available==='boolean'&&typeof target.version_current==='boolean'&&(!item||(item.title===selection.task.title&&item.notes===selection.task.notes&&item.planned_date===selection.task.planned_date&&item.project_id===selection.task.project_id&&item.status==='todo'))
  }))return false
  if(body.selections.length&&!confirmationReceiptsComplete(state,body.selections))return false
  const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
  const memoriesComplete=memories.every(selection=>{
    const candidate=state.memory_candidates?.find(item=>item.id===selection.candidate_id)
    const receipt=state.memory_receipts?.find(item=>item.candidate_id===selection.candidate_id)
    if(selection.action==='reject')return candidate?.status==='rejected'&&(!receipt||(receipt.status==='rejected'&&receipt.target===null&&receipt.created===false))
    if(!(candidate?.status==='accepted'&&receipt?.status==='accepted'&&receipt?.target?.type==='memory'&&uuid.test(receipt.target.id)&&Number.isInteger(receipt.target.revision)&&receipt.target.revision>0&&typeof receipt.target.available==='boolean'&&typeof receipt.created==='boolean'))return false
    const effect=receipt.confirmation_effect
    if(selection.action==='replace'){
      const replacement=receipt.replacement,old=candidate.change_proposal?.replaces,source=receipt.source_reference
      return effect==='replace_memory'&&!!old&&!!replacement&&replacement.candidate_id===candidate.id&&replacement.old_memory.id===old.id&&replacement.old_memory.revision_before===Number(old.version)&&replacement.old_memory.revision_before===selection.expected_replaced_memory_revision&&replacement.old_memory.revision_after===replacement.old_memory.revision_before+1&&replacement.old_memory.status==='retired'&&Number.isInteger(replacement.old_memory.current_revision)&&typeof replacement.old_memory.version_current==='boolean'&&replacement.new_memory.id===receipt.target.id&&replacement.new_memory.id!==old.id&&replacement.new_memory.revision===receipt.target.revision&&replacement.new_memory.status==='active'&&Number.isInteger(replacement.new_memory.current_revision)&&typeof replacement.new_memory.version_current==='boolean'&&typeof replacement.new_memory.available==='boolean'&&source?.type===state.source.type&&source.id===state.source.id&&source.version===String(body.source_revision)&&typeof receipt.evidence_id==='string'&&!!receipt.evidence_id&&typeof receipt.evidence_added==='boolean'
    }
    if(!effect)return !candidate.confirmation_effect
    if(effect==='legacy_reused')return receipt.created===false&&receipt.evidence_added===null
    if(!['create_memory','add_evidence','reuse_evidence'].includes(effect))return false
    const source=receipt.source_reference
    if(!source||source.type!==state.source.type||source.id!==state.source.id||source.version!==String(body.source_revision)||typeof receipt.evidence_id!=='string'||!receipt.evidence_id||typeof receipt.evidence_added!=='boolean')return false
    if(effect==='add_evidence')return receipt.evidence_added===true&&receipt.created===false
    if(effect==='reuse_evidence')return receipt.evidence_added===false&&receipt.created===false
    return receipt.created===true&&receipt.evidence_added===true
  })
  return memoriesComplete&&associations.every(selection=>{
    const candidate=state.association_candidates?.find(item=>item.id===selection.candidate_id)
    const receipt=state.association_receipts?.find(item=>item.candidate_id===selection.candidate_id)
    const status=selection.action==='accept'?'accepted':'rejected'
    if(candidate?.status!==status||receipt?.status!==status)return false
    if(candidate.binding_origin==='manual'||receipt.binding_origin==='manual')return false
    if((candidate.fact_slot??null)!==(receipt.fact_slot??null))return false
    if(receipt.source.type!==state.source.type||receipt.source.id!==state.source.id||receipt.source.revision!==body.source_revision)return false
    if(!Number.isInteger(receipt.quote_start)||!Number.isInteger(receipt.quote_end)||receipt.quote_start>=receipt.quote_end||receipt.quote_start!==candidate.quote_start||receipt.quote_end!==candidate.quote_end)return false
    if(selection.action==='reject')return receipt.target===null
    return receipt.target?.type===candidate.target.type&&receipt.target.id===candidate.target.id&&uuid.test(receipt.target.id)&&typeof receipt.target.available==='boolean'&&typeof receipt.target.version==='string'&&receipt.target.version===candidate.target.version
  })
}

export function plannedTaskValid(task:PlannedTaskInput){return !!task.title.trim()&&task.title.length<=200&&task.notes.length<=10000&&(task.planned_date===null||/^\d{4}-\d{2}-\d{2}$/.test(task.planned_date))&&(task.project_id===null||/^[0-9a-f-]{36}$/i.test(task.project_id))}
