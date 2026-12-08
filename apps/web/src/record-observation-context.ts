import type {ObservationContext} from './record-understanding'

export type ObservationScope={label:string;context:ObservationContext}
type Count={health:number;computer:number;scopes:number}

/** Count distinct observed dates across completed chunks; prepared input is kept separate. */
export function observationContextView(job:ObservationContext|null|undefined,chunks:{index:number;observation_context?:ObservationContext|null}[]=[]){
  const chunkScopes=chunks.filter(chunk=>chunk.observation_context).map(chunk=>({label:`第 ${chunk.index+1} 段`,context:chunk.observation_context!}))
  const scopes:ObservationScope[]=chunkScopes.length?chunkScopes:job?[{label:'本轮',context:job}]:[]
  const count=(state:'used'|'prepared'):Count=>{
    const matching=scopes.filter(scope=>scope.context.state===state)
    const dates={health_day:new Set<string>(),manictime:new Set<string>()}
    for(const scope of matching)for(const item of scope.context.items)dates[item.reference.type].add(item.date)
    return {health:dates.health_day.size,computer:dates.manictime.size,scopes:matching.length}
  }
  const used=count('used'),prepared=count('prepared')
  const first=scopes[0]?.context
  const commonWindow=first&&scopes.every(scope=>scope.context.from===first.from&&scope.context.to===first.to)?{from:first.from,to:first.to}:null
  return {scopes,used,prepared,commonWindow,chunked:chunkScopes.length>0,partial:scopes.some(scope=>scope.context.coverage.partial)}
}
