import {cleanTechnicalPreview,evidenceDisplay} from './evidence-display.ts'

export type StatisticsEvidence={date?:string;source_type:string;id:string;title?:string;text?:string;body?:string;label?:string;amount?:number|null;kind?:string|null;category?:string|null}

export function isStatisticsFinance(item:StatisticsEvidence){return item.source_type==='finance_manual_record'||item.source_type==='finance_observation'}

export function statisticsEvidenceDisplay(item:StatisticsEvidence){
  const text=cleanTechnicalPreview(item.text||item.body||'')
  const providedTitle=cleanTechnicalPreview(item.title||'')
  const projection=evidenceDisplay(null,text,item.label||'生活资料')
  const genericCapture=item.source_type==='capture'&&(!providedTitle||providedTitle==='随手记'||providedTitle==='用户记录')
  const title=genericCapture?projection.title:providedTitle||projection.title
  const preview=genericCapture||title===projection.title?projection.preview:projection.plain.slice(0,180)
  return {title,preview}
}

/** Finance observations expose labelled source text, while manual entries expose structured fields. */
export function statisticsFinanceFacts(item:StatisticsEvidence){
  if(item.source_type==='finance_manual_record')return [
    typeof item.amount==='number'?`金额 ¥${item.amount.toLocaleString('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:2})}`:'金额未提供',
    item.kind?`类型 ${({expense:'支出',income:'收入',transfer:'转账',refund:'退款'} as Record<string,string>)[item.kind]||item.kind}`:null,
    item.category?`类别 ${item.category}`:null,
  ].filter((value):value is string=>!!value)
  return (item.text||'').split('；').map(part=>part.trim()).filter(part=>/^(?:方向|金额|状态|类型)\s/.test(part))
}
