import {addDays,span,isDate} from './time-range.ts'
export type DateRange={from:string;to:string}
export function healthRangeValid(from:string,to:string){return isDate(from)&&isDate(to)&&span(from,to)>0&&span(from,to)<=366}
export function healthChunks(from:string,to:string):DateRange[]{if(!healthRangeValid(from,to))return [];const chunks:DateRange[]=[];for(let start=from;start<=to;){const end=addDays(start,30)<to?addDays(start,30):to;chunks.push({from:start,to:end});start=addDays(end,1)}return chunks}
export function readHealthView(hash:string,today:string){const [path,query]=hash.split('?');if(path!=='#health')return null;const q=new URLSearchParams(query||''),day=q.get('date')||today,from=q.get('from')||'',to=q.get('to')||'';if(!isDate(day))return null;return healthRangeValid(from,to)&&day>=from&&day<=to?{date:day,from,to}:{date:day,from:addDays(day,-6),to:day}}
export function healthViewHash(date:string,from:string,to:string){const q=new URLSearchParams({date,from,to});return '#health?'+q}
