/** Inclusive UTC calendar arithmetic for shared time-range controls. */
export function isDate(value:string){if(!/^\d{4}-\d{2}-\d{2}$/.test(value))return false;const d=new Date(value+'T00:00:00Z');return !Number.isNaN(d.getTime())&&d.toISOString().slice(0,10)===value}
export function addDays(date:string,offset:number){const d=new Date(date+'T12:00:00Z');d.setUTCDate(d.getUTCDate()+offset);return d.toISOString().slice(0,10)}
export function daysBetween(from:string,to:string){return Math.round((Date.parse(to+'T00:00:00Z')-Date.parse(from+'T00:00:00Z'))/86400000)}
export function span(from:string,to:string){return isDate(from)&&isDate(to)&&from<=to?daysBetween(from,to)+1:0}
export function previousPeriod(from:string,to:string){const length=span(from,to);return {from:addDays(from,-length),to:addDays(from,-1)}}
export function bounds(from:string,to:string,maxDays=731){return span(from,to)>0&&span(from,to)<=maxDays}
export function clampDate(value:string,min:string,max:string){return value<min?min:value>max?max:value}
export function domainFor(from:string,to:string,maxDays=731){const used=span(from,to);const margin=Math.min(30,Math.floor((maxDays-used)/2));return {from:addDays(from,-margin),to:addDays(to,margin)}}
export type Granularity='day'|'week'|'month'
export function groupStart(date:string,grain:Granularity){if(grain==='day')return date;if(grain==='month')return date.slice(0,7)+'-01';const d=new Date(date+'T12:00:00Z');return addDays(date,-((d.getUTCDay()+6)%7))}
