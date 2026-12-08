import {addDays,groupStart,span,type Granularity} from './time-range.ts'
export type ChartBucket={from:string;to:string;value:number|null;covered:number;days:number;samples?:number}
export type AggregateMode='sum'|'mean'|'weighted'
/** Only observed values contribute; weighted averages require a positive sample count. */
export function aggregateDaily(from:string,to:string,series:{date:string;value:number|null;weight?:number|null}[],grain:Granularity,mode:AggregateMode='sum'):ChartBucket[]{
  const byDate=new Map(series.map(item=>[item.date,item]));const result:ChartBucket[]=[],totals:number[]=[],weights:number[]=[];let previousKey=''
  for(let i=0;i<span(from,to);i++){
    const date=addDays(from,i),key=groupStart(date,grain),item=byDate.get(date),value=item?.value??null
    if(key!==previousKey){result.push({from:date,to:date,value:null,covered:0,days:0,...(mode==='weighted'?{samples:0}:{})});totals.push(0);weights.push(0);previousKey=key}
    const index=result.length-1,group=result[index]!,weight=mode==='weighted'?(item?.weight??0):1;group.to=date;group.days++
    if(value!==null&&Number.isFinite(value)&&Number.isFinite(weight)&&weight>0){totals[index]!+=value*weight;weights[index]!+=weight;group.covered++;if(mode==='weighted')group.samples=weights[index]}
  }
  return result.map((group,index)=>({...group,value:weights[index]!>0?(mode==='sum'?totals[index]!:totals[index]!/weights[index]!):null}))
}
/** Period totals/means are calculated from the original daily series, independent of chart grouping. */
export function summarizeDaily(from:string,to:string,series:{date:string;value:number|null;weight?:number|null}[],mode:AggregateMode='sum'):ChartBucket{
  const daily=aggregateDaily(from,to,series,'day',mode);let total=0,weight=0,covered=0
  for(const day of daily){if(day.value==null)continue;const n=mode==='weighted'?(day.samples??0):1;if(n<=0)continue;total+=day.value*n;weight+=n;covered++}
  return {from,to,value:weight>0?(mode==='sum'?total:total/weight):null,covered,days:span(from,to),...(mode==='weighted'?{samples:weight}:{})}
}

/** A numeric zero is observed; only a null/missing value is uncovered.
 * This is a data-presence statement, not proof of complete device sync.
 */
export function describeCoverage(bucket:Pick<ChartBucket,'covered'|'days'>):string{
  const days=Math.max(0,Math.trunc(bucket.days))
  const covered=Math.max(0,Math.min(days,Math.trunc(bucket.covered)))
  if(!days)return '没有可核对的日期'
  if(!covered)return `${days} 天中没有该指标的数值`
  if(days===1)return '当日有数值'
  if(covered===days)return `全部 ${days} 天有数值`
  return `${covered} / ${days} 天有数值 · 其余不补零`
}
