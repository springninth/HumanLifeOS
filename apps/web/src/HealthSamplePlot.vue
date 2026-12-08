<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {healthSampleView,type HealthTimedValue} from './health-workspace'
import {localTime,metric} from './health'
const props=defineProps<{label:string;unit:string;samples:HealthTimedValue[];tone:string;domain?:readonly [number,number]}>()
const points=computed(()=>[...healthSampleView(props.samples)].sort((a,b)=>a.second-b.second))
const bounds=computed(()=>{const values=points.value.map(point=>point.sample.value);if(!values.length)return {min:0,max:1};const min=Math.min(...values),max=Math.max(...values);if(min!==max)return {min,max};const domain=props.domain;return domain?{min:Math.max(domain[0],min-1),max:Math.min(domain[1],max+1)}:{min:min-1,max:max+1}})
const TOP=30,BOTTOM=180
const y=(value:number)=>BOTTOM-(value-bounds.value.min)/(bounds.value.max-bounds.value.min)*(BOTTOM-TOP)
const xPct=(second:number)=>second/86400*100
const yPct=(value:number)=>y(value)/200*100
const linePath=computed(()=>points.value.map((point,index)=>`${index?'L':'M'}${(point.second/86400*1000).toFixed(2)} ${y(point.sample.value).toFixed(2)}`).join(' '))
const areaPath=computed(()=>{const list=points.value;if(list.length<2)return '';const first=list[0]!,last=list[list.length-1]!;return `${linePath.value} L${(last.second/86400*1000).toFixed(2)} ${BOTTOM} L${(first.second/86400*1000).toFixed(2)} ${BOTTOM} Z`})
const active=ref<number|null>(null)
const area=ref<HTMLElement|null>(null)
const activePoint=computed(()=>active.value==null?null:points.value[active.value]||null)
const minPoint=computed(()=>points.value.reduce<typeof points.value[number]|null>((best,point)=>!best||point.sample.value<best.sample.value?point:best,null))
const maxPoint=computed(()=>points.value.reduce<typeof points.value[number]|null>((best,point)=>!best||point.sample.value>best.sample.value?point:best,null))
const signature=computed(()=>`${props.label}|${points.value.length}|${points.value[0]?.sample.id||''}|${points.value[points.value.length-1]?.sample.id||''}`)
watch(signature,()=>{active.value=null})
function clock(value:string){const d=new Date(value);return Number.isNaN(d.getTime())?'时间不可用':d.toLocaleTimeString('zh-CN',{timeZone:'Asia/Shanghai',hour:'2-digit',minute:'2-digit',hour12:false})}
function nearest(clientX:number){const box=area.value?.getBoundingClientRect();if(!box||!box.width||!points.value.length)return null;const target=Math.min(1,Math.max(0,(clientX-box.left)/box.width))*86400;let best=0,gap=Infinity;points.value.forEach((point,index)=>{const d=Math.abs(point.second-target);if(d<gap){gap=d;best=index}});return best}
function onMove(event:PointerEvent){const index=nearest(event.clientX);if(index!=null)active.value=index}
function onLeave(event:PointerEvent){if(event.pointerType==='mouse')active.value=null}
function onKey(event:KeyboardEvent){const n=points.value.length;if(!n)return;const cur=active.value
  const set=(value:number)=>{event.preventDefault();active.value=Math.min(n-1,Math.max(0,value))}
  if(event.key==='ArrowRight')set(cur==null?0:cur+(event.shiftKey?10:1))
  else if(event.key==='ArrowLeft')set(cur==null?n-1:cur-(event.shiftKey?10:1))
  else if(event.key==='Home')set(0)
  else if(event.key==='End')set(n-1)
  else if(event.key==='Escape'&&cur!=null){event.preventDefault();event.stopPropagation();active.value=null}}
const readoutClass=computed(()=>{const p=activePoint.value;if(!p)return '';const x=xPct(p.second);return x<22?'edge-start':x>78?'edge-end':''})
</script>
<template>
  <div v-if="points.length" :key="signature" class="sample-plot" :class="{dense:points.length>60}" :style="{'--plot-tone':tone}" role="group" :aria-label="`${label}当天时间曲线，显示 ${points.length} 个真实样本；可用左右方向键逐个查看`">
    <div ref="area" class="plot-area" tabindex="0" @pointermove="onMove" @pointerdown="onMove" @pointerleave="onLeave" @focus="active==null&&(active=maxPoint?points.indexOf(maxPoint):0)" @blur="active=null" @keydown="onKey">
      <svg viewBox="0 0 1000 200" preserveAspectRatio="none" aria-hidden="true">
        <line class="grid" x1="0" y1="30" x2="1000" y2="30"/><line class="grid mid" x1="0" y1="105" x2="1000" y2="105"/><line class="grid" x1="0" y1="180" x2="1000" y2="180"/>
        <path v-if="areaPath" class="area" :d="areaPath"/>
        <path v-if="points.length>1" class="line" :d="linePath"/>
      </svg>
      <i v-for="point in points" :key="point.sample.id" class="dot" :class="{on:activePoint===point,ref:point===minPoint||point===maxPoint}" :style="{left:xPct(point.second)+'%',top:yPct(point.sample.value)+'%'}"/>
      <span class="tick max" :class="{on:activePoint&&activePoint===maxPoint}" aria-hidden="true">最高 {{metric(bounds.max,unit)}}</span><span class="tick min" :class="{on:activePoint&&activePoint===minPoint}" aria-hidden="true">最低 {{metric(bounds.min,unit)}}</span>
      <template v-if="activePoint">
        <span class="cross" :style="{left:xPct(activePoint.second)+'%'}" aria-hidden="true"></span>
        <span class="readout" :class="readoutClass" :style="{left:xPct(activePoint.second)+'%'}" aria-hidden="true"><b>{{metric(activePoint.sample.value,unit)}}</b><em>{{clock(activePoint.sample.at)}}</em></span>
      </template>
    </div>
    <span class="sr-only" role="status" aria-live="polite">{{activePoint?`${clock(activePoint.sample.at)}，${metric(activePoint.sample.value,unit)}`:''}}</span>
    <div class="axis" aria-hidden="true"><span>00:00</span><span>06:00</span><span>12:00</span><span>18:00</span><span>24:00</span></div>
    <p class="plot-hint" aria-hidden="true">{{activePoint?`${localTime(activePoint.sample.at)} · ${metric(activePoint.sample.value,unit)}`:'悬停或聚焦后用方向键查看单个样本；虚线为当天已同步样本的最高 / 最低值。'}}</p>
  </div>
  <p v-else-if="samples.length" class="missing-time">样本时间不可用，无法绘制时间分布；可展开查看原样本。</p>
</template>
<style scoped>
.sample-plot{position:relative;display:grid;gap:var(--space-1);margin-top:var(--space-3);min-width:0}
.plot-area{position:relative;height:300px;border-radius:var(--radius-sm);background:var(--surface);border:1px solid var(--line-soft);outline:none;touch-action:pan-y;cursor:crosshair;transition:border-color var(--motion-fast) var(--motion-ease),box-shadow var(--motion-fast) var(--motion-ease)}
.plot-area:hover{border-color:var(--line)}
.plot-area:focus-visible{border-color:var(--accent);box-shadow:var(--ring)}
.plot-area svg{position:absolute;inset:0;width:100%;height:100%;overflow:visible;animation:plot-reveal var(--dur-hero) var(--ease-out-expo) both}
.grid{stroke:var(--line);stroke-dasharray:4 6;vector-effect:non-scaling-stroke}
.grid.mid{stroke:var(--line-soft)}
.area{fill:var(--plot-tone);fill-opacity:.1;stroke:none}
.line{fill:none;stroke:var(--plot-tone);stroke-width:2;stroke-opacity:.55;stroke-linejoin:round;stroke-linecap:round;vector-effect:non-scaling-stroke}
.dot{position:absolute;width:7px;height:7px;margin:-3.5px 0 0 -3.5px;border-radius:var(--radius-pill);background:var(--plot-tone);outline:2px solid var(--surface);pointer-events:none;transition:transform var(--motion-fast) var(--motion-ease-spring),opacity var(--motion-fast) var(--motion-ease);animation:dot-in var(--motion-panel) var(--motion-ease) backwards;animation-delay:var(--dur)}
.dot.ref{width:9px;height:9px;margin:-4.5px 0 0 -4.5px}
.sample-plot.dense .dot{width:5px;height:5px;margin:-2.5px 0 0 -2.5px;outline-width:1px}
.sample-plot.dense .dot.ref{width:7px;height:7px;margin:-3.5px 0 0 -3.5px}
.dot.on{transform:scale(1.8);z-index:2}
.sample-plot.dense .dot.on{transform:scale(2.2)}
.plot-area:has(.dot.on) .dot:not(.on):not(.ref){opacity:.5}
.cross{position:absolute;top:0;bottom:0;width:0;border-left:1px dashed var(--plot-tone);pointer-events:none;opacity:.7}
.readout{position:absolute;top:var(--space-2);z-index:3;display:inline-flex;align-items:baseline;gap:var(--space-2);padding:var(--space-1) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface);box-shadow:var(--shadow-md);white-space:nowrap;pointer-events:none;transform:translateX(-50%);animation:pill-in var(--motion-fast) var(--motion-ease) both}
.readout.edge-start{transform:translateX(0)}
.readout.edge-end{transform:translateX(-100%)}
.readout b{font-size:var(--text-md);color:var(--ink);font-variant-numeric:tabular-nums}
.readout em{font-style:normal;font-size:var(--text-xs);color:var(--ink-3);font-variant-numeric:tabular-nums}
.tick{position:absolute;right:var(--space-2);z-index:1;padding:0 var(--space-2);border-radius:var(--radius-pill);background:color-mix(in srgb, var(--surface) 86%, transparent);font-size:var(--text-xs);line-height:var(--leading-ui);color:var(--ink-3);font-variant-numeric:tabular-nums;transition:color var(--motion-fast) var(--motion-ease)}
.tick.max{top:15%;transform:translateY(-100%)}
.tick.min{top:90%}
.tick.on{color:var(--ink);font-weight:600}
.axis{display:flex;justify-content:space-between;padding:0 var(--space-1);font-size:var(--text-xs);color:var(--ink-3);font-variant-numeric:tabular-nums}
.plot-hint{margin:0;min-height:calc(var(--text-xs) * 1.6);font-size:var(--text-xs);color:var(--ink-3)}
.sr-only{position:absolute;width:1px;height:1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
.missing-time{font-size:var(--text-sm);color:var(--ink-3)}
@keyframes plot-reveal{from{clip-path:inset(0 100% 0 0)}to{clip-path:inset(-10% -2% -10% -2%)}}
@keyframes dot-in{from{opacity:0;transform:scale(.4)}to{opacity:1;transform:scale(1)}}
@keyframes pill-in{from{opacity:0}to{opacity:1}}
@media(max-width:680px){.plot-area{height:220px}.plot-hint{display:none}}
@media(prefers-reduced-motion:reduce){.plot-area svg,.dot,.readout{animation:none}.plot-area,.dot,.tick{transition:none}}
</style>
