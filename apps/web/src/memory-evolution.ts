export type MemoryObservationRange={from:string;to:string;independent_sources:number;dated_days:number;basis:'source_dates'}
export type MemoryObserved={observed_on?:string|null;observed_basis?:'source_date'|'unknown'|null;observation_range?:MemoryObservationRange|null}
export function memoryObservedLabel(value:MemoryObserved){return value.observed_basis==='source_date'&&value.observed_on?'记录日期依据：'+value.observed_on:'记录日期依据未明确'}
export function memoryObservationRangeLabel(value:MemoryObserved){
  const range=value.observation_range
  if(range?.basis!=='source_dates')return null
  const from=range.from.match(/^(\d{4})-(\d{2})-(\d{2})$/),to=range.to.match(/^(\d{4})-(\d{2})-(\d{2})$/)
  const dates=from&&to?`${from[1]}/${Number(from[2])}/${Number(from[3])}—${from[1]===to[1]?'':to[1]+'/'}${Number(to[2])}/${Number(to[3])}`:`${range.from}—${range.to}`
  return `综合依据 ${dates} · ${range.independent_sources} 份记录`
}
export function memoryEvidenceDateLabel(value:MemoryObserved){return memoryObservationRangeLabel(value)||memoryObservedLabel(value)}
export const memoryEvolutionEffect=(effect?:string|null)=>effect==='successor'?'自动形成较新认识':effect==='predecessor'?'自动补存以前的认识':null
export const memoryEvolutionResult=(effect?:string|null)=>effect==='successor'?'已自动形成较新的当前认识，旧句与当时依据保留。':effect==='predecessor'?'已补存较早记录中的认识；较新的当前认识保持不变。':null
export const memoryUpdateOrigin=(origin?:'automatic'|'human'|null)=>origin==='automatic'?'AI自动更新':'本人确认更新'
