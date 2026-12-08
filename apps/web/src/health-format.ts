export function dateOffset(date:string,offset:number){const d=new Date(date+'T12:00:00');d.setDate(d.getDate()+offset);return d.toLocaleDateString('sv-SE')}
export function duration(minutes:number|null|undefined){if(minutes==null)return '暂无';return `${Math.floor(minutes/60)} 小时 ${Math.round(minutes%60)} 分钟`}
export function metric(value:number|null|undefined,unit:string){return value==null?'暂无':`${Number(value.toFixed(1))} ${unit}`}
export function localTime(value:string){return new Date(value).toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false})}

export function barWidth(value:number|null,max:number){return value==null||max<=0?0:Math.max(0,Math.min(100,value/max*100))}
/** Group stage duration only for presentation; preserve order and leave raw segments unchanged. */
export function aggregateSleepStages(stages:{stage:string;minutes:number}[]){const totals=new Map<string,number>();for(const item of stages)totals.set(item.stage,(totals.get(item.stage)||0)+Math.max(0,item.minutes));return [...totals].map(([stage,minutes])=>({stage,minutes}))}
/** Group raw source codes for display without interpreting the codes or changing source fragments. */
export function aggregateSourceStages(stages:{code:string;minutes:number}[]){const totals=new Map<string,number>();for(const item of stages)totals.set(item.code,(totals.get(item.code)||0)+Math.max(0,item.minutes));return [...totals].map(([code,minutes])=>({code,minutes}))}
