import type {HistoryContext} from './record-understanding'

type HistoryItem=HistoryContext['items'][number]
export type HistoryEntry=HistoryItem&{scopes:string[]}
export type HistoryGroup={date:string|null;items:HistoryEntry[]}

/** Keep prepared and used snapshots separate; each fixed source version appears once per state. */
export function historyContextView(job:HistoryContext|null|undefined,chunks:{index:number;history_context?:HistoryContext|null}[]=[]){
  const chunkScopes=chunks.filter(chunk=>chunk.history_context).map(chunk=>({label:`第 ${chunk.index+1} 段`,context:chunk.history_context!}))
  const scopes=chunkScopes.length?chunkScopes:job?[{label:'本轮',context:job}]:[]
  const summarize=(state:'used'|'prepared')=>{
    const matching=scopes.filter(scope=>scope.context.state===state),entries=new Map<string,HistoryEntry>()
    for(const scope of matching)for(const item of scope.context.items){
      const key=[item.reference.type,item.reference.id,item.reference.version].join('\u0000'),prior=entries.get(key)
      if(prior){if(!prior.scopes.includes(scope.label))prior.scopes.push(scope.label)}else entries.set(key,{...item,scopes:[scope.label]})
    }
    const sorted=[...entries.values()].sort((a,b)=>a.date&&b.date?a.date.localeCompare(b.date):a.date?-1:b.date?1:a.title.localeCompare(b.title))
    const groups:HistoryGroup[]=[]
    for(const item of sorted){const date=item.date||null,last=groups.at(-1);if(last?.date===date)last.items.push(item);else groups.push({date,items:[item]})}
    return {sources:sorted.length,days:new Set(sorted.map(item=>item.date).filter((date):date is string=>!!date)).size,scopes:matching.length,groups}
  }
  return {scopes,chunked:chunkScopes.length>0,used:summarize('used'),prepared:summarize('prepared')}
}
