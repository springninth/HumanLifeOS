export type AssociationOrigin={acceptance_origin?:'automatic'|'human'|null;binding_origin?:'model'|'manual'|null}
/** Acceptance and later manual correction are different audit facts. Missing origin retains the legacy human-confirmed meaning. */
export function associationOriginLabel(value:AssociationOrigin){
  if(value.binding_origin==='manual')return '人工更正'
  return value.acceptance_origin==='automatic'?'AI自动关联':'本人确认'
}

export type AssociationAutomation={reliability?:'high'|'medium'|'low';basis?:'explicit_context'|'inferred';decision?:'pending'|'automatic'|'review'|'human';reason_code?:string|null}
export type DayWorkAssociations={items:({candidate_id:string;quote:string;quote_start:number;quote_end:number;target:{type:'project'|'task';id:string;version:string;title:string;status:string;version_current:boolean}}&AssociationOrigin)[];total:number;has_more:boolean}
