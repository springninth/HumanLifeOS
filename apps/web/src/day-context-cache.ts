// Short, bounded shared read cache; keys include cursor and the complete request URL.
const values=new Map<string,{expires:number;value:unknown}>(),pending=new Map<string,Promise<unknown>>()
let epoch=0
export function invalidateDayContexts(){epoch++;values.clear();pending.clear()}
export function peekDayContext<T>(cursor:number,url:string):T|undefined{const item=values.get(`${cursor}|${url}`);return item&&item.expires>Date.now()?item.value as T:undefined}
export async function readDayContext<T>(cursor:number,url:string,load:()=>Promise<T>):Promise<T>{
 const key=`${cursor}|${url}`,old=values.get(key);if(old&&old.expires>Date.now())return old.value as T
 const inflight=pending.get(key);if(inflight)return inflight as Promise<T>
 const version=epoch;const task=load().then(value=>{if(version===epoch){values.delete(key);values.set(key,{expires:Date.now()+60000,value});while(values.size>12)values.delete(values.keys().next().value!)}return value}).finally(()=>{if(pending.get(key)===task)pending.delete(key)})
 pending.set(key,task);return task
}
