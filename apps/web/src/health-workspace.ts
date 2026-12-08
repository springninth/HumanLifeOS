import type {HealthDay} from './health'
import {shanghaiSeconds} from './heart-time.ts'
export type HealthDetailView='sleep'|'heart'|'activity'|'spo2'|'stress'|'workouts'
export type HealthObservation=Pick<HealthDay,'sleep'|'heart_rate'|'activity'|'spo2'|'stress'|'workouts'>
export function hasHealthObservation(day:HealthObservation){return (['sleep','heart','activity','spo2','stress','workouts'] as HealthDetailView[]).some(view=>hasHealthSection(day,view))}
export function hasHealthSection(day:HealthObservation,view:HealthDetailView){
  if(view==='sleep')return day.sleep.source_count>0||day.sleep.sessions.length>0||day.sleep.total_asleep_minutes!=null
  if(view==='heart')return day.heart_rate.sample_count>0
  if(view==='activity')return day.activity!=null
  if(view==='spo2')return (day.spo2?.sample_count??0)>0||(day.spo2?.samples.length??0)>0
  if(view==='stress')return (day.stress?.sample_count??0)>0||(day.stress?.samples.length??0)>0
  return (day.workouts?.session_count??0)>0||(day.workouts?.sessions.length??0)>0
}
export function healthDetailViewFromHash(hash:string):HealthDetailView{
  const value=new URLSearchParams(hash.split('?')[1]||'').get('detail')
  return value==='heart'||value==='activity'||value==='spo2'||value==='stress'||value==='workouts'?value:'sleep'
}

export type HealthTimedValue={id:string;at:string;value:number}
/** Keep real extrema per time bin when a device returns more points than the plot can draw. */
export function healthSampleView(samples:HealthTimedValue[],maxPoints=240){
  const valid=samples.map(sample=>({sample,second:shanghaiSeconds(sample.at)})).filter((point):point is {sample:HealthTimedValue;second:number}=>point.second!=null&&Number.isFinite(point.sample.value))
  if(valid.length<=maxPoints)return valid.sort((a,b)=>a.second-b.second)
  const bins=Math.max(1,Math.floor(maxPoints/2)),groups=new Map<number,{min:typeof valid[number];max:typeof valid[number]}>()
  for(const point of valid){const key=Math.min(bins-1,Math.floor(point.second/86400*bins)),group=groups.get(key);if(!group)groups.set(key,{min:point,max:point});else{if(point.sample.value<group.min.sample.value)group.min=point;if(point.sample.value>group.max.sample.value)group.max=point}}
  return [...groups.values()].flatMap(group=>group.min===group.max?[group.min]:[group.min,group.max]).sort((a,b)=>a.second-b.second)
}

export function healthCalendarDays(month:string):(string|null)[]{
  if(!/^\d{4}-(0[1-9]|1[0-2])$/.test(month))return []
  const [year,number]=month.split('-').map(Number)
  const first=new Date(0);first.setUTCFullYear(year,number-1,1)
  const last=new Date(0);last.setUTCFullYear(year,number,0)
  return [...Array<null>(first.getUTCDay()).fill(null),...Array.from({length:last.getUTCDate()},(_,index)=>`${month}-${String(index+1).padStart(2,'0')}`)]
}

export function healthMoveMonth(month:string,delta:number){
  if(!healthCalendarDays(month).length)return month
  const [year,number]=month.split('-').map(Number)
  const next=new Date(0);next.setUTCFullYear(year,number-1+delta,1)
  const nextYear=next.getUTCFullYear()
  return nextYear<1||nextYear>9999?month:`${String(nextYear).padStart(4,'0')}-${String(next.getUTCMonth()+1).padStart(2,'0')}`
}

export function healthLinkedPages(date:string,from:string,to:string){
  return {day:`#/day/${date}?view=detail`,statistics:`#analytics?${new URLSearchParams({from,to,day:date})}`}
}
