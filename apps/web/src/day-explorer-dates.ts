function validRouteDate(value:string){if(!/^\d{4}-\d{2}-\d{2}$/.test(value))return false;const d=new Date(value+'T00:00:00Z');return !Number.isNaN(d.getTime())&&d.toISOString().slice(0,10)===value}
export const MAX_SELECTION_DAYS=31
export function addDays(date:string,days:number){const d=new Date(date+'T12:00:00Z');d.setUTCDate(d.getUTCDate()+days);return d.toISOString().slice(0,10)}
export function dayCount(from:string,to:string){if(!validRouteDate(from)||!validRouteDate(to))return 0;return Math.round((Date.parse(to+'T00:00:00Z')-Date.parse(from+'T00:00:00Z'))/86400000)+1}
export function boundedRange(anchor:string,target:string){const start=anchor<target?anchor:target,end=anchor<target?target:anchor;if(dayCount(start,end)<=MAX_SELECTION_DAYS)return {from:start,to:end};return anchor<target?{from:anchor,to:addDays(anchor,MAX_SELECTION_DAYS-1)}:{from:addDays(anchor,1-MAX_SELECTION_DAYS),to:anchor}}
export function dates(from:string,to:string){const n=dayCount(from,to);return n>0&&n<=366?Array.from({length:n},(_,i)=>addDays(from,i)):[]}
export function monthRange(date:string){const from=date.slice(0,7)+'-01';const d=new Date(from+'T12:00:00Z');d.setUTCMonth(d.getUTCMonth()+1);d.setUTCDate(0);return {from,to:d.toISOString().slice(0,10)}}
export function moveMonth(date:string,offset:number){const d=new Date(date+'T12:00:00Z');const day=d.getUTCDate();d.setUTCDate(1);d.setUTCMonth(d.getUTCMonth()+offset);const m=d.getUTCMonth();d.setUTCDate(day);if(d.getUTCMonth()!==m)d.setUTCDate(0);return d.toISOString().slice(0,10)}

export function monthGrid(date:string){const range=monthRange(date);const weekday=(new Date(range.from+'T12:00:00Z').getUTCDay()+6)%7;return [...Array<string|null>(weekday).fill(null),...dates(range.from,range.to)]}
