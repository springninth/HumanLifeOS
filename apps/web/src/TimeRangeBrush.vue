<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {addDays,clampDate,daysBetween,span} from './time-range'

const props=defineProps<{
  domainFrom:string
  domainTo:string
  from:string
  to:string
  points:{date:string;value:number|null}[]
  loading?:boolean
}>()
const emit=defineEmits<{change:[range:{from:string;to:string}]}>()

const track=ref<HTMLElement|null>(null)
const draft=ref({from:props.from,to:props.to})
watch(()=>[props.from,props.to],()=>{
  if(!drag.value)draft.value={from:props.from,to:props.to}
})

const count=computed(()=>Math.max(1,span(props.domainFrom,props.domainTo)))
const selectedDays=computed(()=>span(draft.value.from,draft.value.to))
const left=computed(()=>daysBetween(props.domainFrom,draft.value.from)/count.value*100)
const right=computed(()=>(daysBetween(props.domainFrom,draft.value.to)+1)/count.value*100)
const midDate=computed(()=>addDays(props.domainFrom,Math.floor(count.value/2)))
const barWidth=computed(()=>Math.min(1.35,Math.max(0.24,68/count.value)))

const bars=computed(()=>{
  const max=Math.max(1,...props.points.map(x=>x.value||0))
  const w=barWidth.value
  return props.points.map(p=>{
    const cx=(daysBetween(props.domainFrom,p.date)+0.5)/count.value*100
    const height=p.value==null||p.value===0?0:Math.max(3.5,p.value/max*42)
    const active=p.date>=draft.value.from&&p.date<=draft.value.to
    return {date:p.date,x:cx-w/2,w,y:52-height,h:height,missing:p.value==null,active}
  })
})

type Drag={id:number;kind:'start'|'end'|'move'|'new';originX:number;start:string;end:string;index:number}
const drag=ref<Drag|null>(null)

function indexAt(x:number){
  const box=track.value!.getBoundingClientRect()
  if(box.width<=0)return 0
  return Math.max(0,Math.min(count.value-1,Math.floor((x-box.left)/box.width*count.value)))
}

function down(event:PointerEvent,kind:Drag['kind']){
  if(!track.value||event.button!==0)return
  event.preventDefault()
  const index=indexAt(event.clientX)
  drag.value={id:event.pointerId,kind,originX:event.clientX,start:draft.value.from,end:draft.value.to,index}
  track.value.setPointerCapture(event.pointerId)
  if(kind==='new'){
    const d=addDays(props.domainFrom,index)
    draft.value={from:d,to:d}
  }
}

function move(event:PointerEvent){
  const d=drag.value
  if(!d||d.id!==event.pointerId||!track.value)return
  const index=indexAt(event.clientX)
  const at=addDays(props.domainFrom,index)
  if(d.kind==='start')draft.value={from:clampDate(at,props.domainFrom,d.end),to:d.end}
  else if(d.kind==='end')draft.value={from:d.start,to:clampDate(at,d.start,props.domainTo)}
  else if(d.kind==='new'){
    const anchor=addDays(props.domainFrom,d.index)
    draft.value={from:anchor<at?anchor:at,to:anchor<at?at:anchor}
  }else{
    const length=span(d.start,d.end)
    const delta=index-d.index
    let start=addDays(d.start,delta)
    start=clampDate(start,props.domainFrom,addDays(props.domainTo,1-length))
    draft.value={from:start,to:addDays(start,length-1)}
  }
}

function finish(event:PointerEvent){
  if(!drag.value||drag.value.id!==event.pointerId)return
  drag.value=null
  emit('change',{...draft.value})
}

function cancel(){
  drag.value=null
  draft.value={from:props.from,to:props.to}
}

function keyboard(event:KeyboardEvent,side:'start'|'end'){
  if(!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return
  event.preventDefault()
  const step=event.shiftKey?7:1
  const value=side==='start'?draft.value.from:draft.value.to
  const next=event.key==='Home'?props.domainFrom:event.key==='End'?props.domainTo:addDays(value,event.key==='ArrowLeft'?-step:step)
  const range=side==='start'
    ?{from:clampDate(next,props.domainFrom,draft.value.to),to:draft.value.to}
    :{from:draft.value.from,to:clampDate(next,draft.value.from,props.domainTo)}
  draft.value=range
  emit('change',range)
}

function shortDate(iso:string){
  return props.domainFrom.slice(0,4)===props.domainTo.slice(0,4)?iso.slice(5):iso
}
</script>

<template>
  <section class="brush" :class="{dragging:!!drag}" aria-label="时间范围选择">
    <div class="brush-head">
      <div class="brush-title">
        <span class="brush-dot" aria-hidden="true"></span>
        <span class="brush-label">资料分布时间轴</span>
        <span class="brush-hint">{{loading?'正在同步分布，沿用上次视图':'拖动滑窗或左右手柄可微调区间'}}</span>
      </div>
      <div class="brush-readout">
        <span class="brush-dates">{{draft.from}}<span class="brush-arrow" aria-hidden="true">→</span>{{draft.to}}</span>
        <span class="brush-span">{{selectedDays}} 天</span>
      </div>
    </div>

    <div
      ref="track"
      class="brush-track"
      @pointerdown.self="down($event,'new')"
      @pointermove="move"
      @pointerup="finish"
      @pointercancel="cancel"
    >
      <svg class="overview" viewBox="0 0 100 56" preserveAspectRatio="none" aria-hidden="true">
        <line class="baseline" x1="0" x2="100" y1="52" y2="52"/>
        <line class="midline" x1="0" x2="100" y1="28" y2="28"/>
        <rect
          v-for="bar in bars"
          :key="bar.date"
          v-show="!bar.missing&&bar.h>0"
          :x="bar.x"
          :y="bar.y"
          :width="bar.w"
          :height="bar.h"
          rx="0.2"
          class="density-bar"
          :class="{active:bar.active}"
        />
      </svg>

      <div class="shade shade-left" :style="{width:left+'%'}" aria-hidden="true"></div>
      <div class="shade shade-right" :style="{left:right+'%',width:(100-right)+'%'}" aria-hidden="true"></div>

      <div
        class="selection"
        :style="{left:left+'%',width:Math.max(0.5,right-left)+'%'}"
        @pointerdown="down($event,'move')"
      >
        <span v-if="drag" class="selection-tag">{{shortDate(draft.from)}} — {{shortDate(draft.to)}}</span>
      </div>

      <button
        type="button"
        class="handle start"
        :style="{left:left+'%'}"
        role="slider"
        aria-label="选期开始日期"
        :aria-valuemin="0"
        :aria-valuemax="count-1"
        :aria-valuenow="daysBetween(domainFrom,draft.from)"
        :aria-valuetext="draft.from"
        @pointerdown.stop="down($event,'start')"
        @keydown="keyboard($event,'start')"
      ><span class="grip" aria-hidden="true"></span></button>

      <button
        type="button"
        class="handle end"
        :style="{left:right+'%'}"
        role="slider"
        aria-label="选期结束日期"
        :aria-valuemin="0"
        :aria-valuemax="count-1"
        :aria-valuenow="daysBetween(domainFrom,draft.to)"
        :aria-valuetext="draft.to"
        @pointerdown.stop="down($event,'end')"
        @keydown="keyboard($event,'end')"
      ><span class="grip" aria-hidden="true"></span></button>
    </div>

    <div class="brush-axis">
      <span>{{domainFrom}}</span>
      <span class="brush-mid">{{midDate}}</span>
      <span>{{domainTo}}</span>
    </div>
  </section>
</template>

<style scoped>
.brush{
  display:grid;
  gap:var(--space-3);
  padding:var(--space-4) var(--space-5);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
  transition:border-color var(--motion-control) var(--motion-ease),box-shadow var(--motion-control) var(--motion-ease);
}
.brush.dragging{
  border-color:var(--accent-line);
  box-shadow:var(--shadow-sm);
}
.brush-head{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-3);
  flex-wrap:wrap;
}
.brush-title{
  display:flex;
  align-items:center;
  gap:var(--space-2);
  flex-wrap:wrap;
  min-width:0;
}
.brush-dot{
  width:7px;
  height:7px;
  border-radius:var(--radius-pill);
  background:var(--accent);
  flex:none;
}
.brush-label{
  font-size:var(--text-sm);
  font-weight:650;
  color:var(--ink);
  letter-spacing:-.01em;
}
.brush-hint{
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.brush-readout{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  font-variant-numeric:tabular-nums;
}
.brush-dates{
  display:inline-flex;
  align-items:center;
  gap:6px;
  font-size:var(--text-sm);
  font-weight:600;
  color:var(--ink);
}
.brush-arrow{
  color:var(--ink-4);
  font-weight:400;
}
.brush-span{
  display:inline-flex;
  align-items:center;
  padding:2px var(--space-2);
  border-radius:var(--radius-pill);
  border:1px solid var(--line-soft);
  background:var(--surface-3);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-weight:600;
  transition:background-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease),border-color var(--motion-fast) var(--motion-ease);
}
.brush.dragging .brush-span{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
}

.brush-track{
  position:relative;
  height:68px;
  margin:0 var(--space-2);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
  touch-action:none;
  cursor:crosshair;
  user-select:none;
}
.overview{
  position:absolute;
  inset:0;
  width:100%;
  height:100%;
  border-radius:var(--radius-md);
  pointer-events:none;
}
.baseline{
  stroke:var(--line);
  stroke-width:0.6;
  vector-effect:non-scaling-stroke;
}
.midline{
  stroke:var(--line-soft);
  stroke-width:0.6;
  stroke-dasharray:2 3;
  vector-effect:non-scaling-stroke;
}
.density-bar{
  fill:color-mix(in srgb,var(--ink-4) 36%,transparent);
  transition:fill var(--motion-fast) var(--motion-ease);
}
.density-bar.active{
  fill:color-mix(in srgb,var(--accent) 56%,transparent);
}

.shade{
  position:absolute;
  top:0;
  bottom:0;
  background:color-mix(in srgb,var(--bg) 48%,transparent);
  pointer-events:none;
}
.shade-left{
  left:0;
  border-top-left-radius:var(--radius-md);
  border-bottom-left-radius:var(--radius-md);
}
.shade-right{
  border-top-right-radius:var(--radius-md);
  border-bottom-right-radius:var(--radius-md);
}

.selection{
  position:absolute;
  top:-1px;
  bottom:-1px;
  background:color-mix(in srgb,var(--accent) 11%,transparent);
  border-top:1.5px solid color-mix(in srgb,var(--accent) 34%,transparent);
  border-bottom:1.5px solid color-mix(in srgb,var(--accent) 34%,transparent);
  border-left:2px solid var(--accent);
  border-right:2px solid var(--accent);
  cursor:grab;
  touch-action:none;
  transition:background-color var(--motion-fast) var(--motion-ease);
}
.selection:hover{
  background:color-mix(in srgb,var(--accent) 16%,transparent);
}
.brush.dragging .selection{
  cursor:grabbing;
  background:color-mix(in srgb,var(--accent) 18%,transparent);
}
.selection-tag{
  position:absolute;
  top:4px;
  left:50%;
  transform:translateX(-50%);
  padding:2px 8px;
  border-radius:var(--radius-pill);
  background:var(--brand-ink);
  color:var(--on-brand);
  font-size:var(--text-xs);
  font-weight:600;
  font-variant-numeric:tabular-nums;
  white-space:nowrap;
  box-shadow:var(--shadow-sm);
  pointer-events:none;
}

.handle{
  position:absolute;
  top:50%;
  z-index:2;
  display:grid;
  place-items:center;
  width:16px;
  height:36px;
  padding:0;
  transform:translate(-50%,-50%);
  border:1.5px solid var(--accent);
  border-radius:var(--radius-pill);
  background:var(--surface);
  box-shadow:var(--shadow-sm);
  cursor:ew-resize;
  touch-action:none;
  transition:transform var(--motion-fast) var(--motion-ease),border-color var(--motion-fast) var(--motion-ease),box-shadow var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease);
}
.handle:hover{
  transform:translate(-50%,-50%) scale(1.08);
  border-color:var(--accent-hover);
  box-shadow:var(--shadow-md);
}
.handle:active{
  transform:translate(-50%,-50%) scale(1.04);
  background:var(--accent-soft);
}
.handle:focus-visible{
  outline:none;
  box-shadow:var(--ring);
}
.grip{
  display:block;
  width:4px;
  height:14px;
  border-left:1.5px solid color-mix(in srgb,var(--accent) 68%,transparent);
  border-right:1.5px solid color-mix(in srgb,var(--accent) 68%,transparent);
}

.brush-axis{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-3);
  padding:0 var(--space-2);
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-variant-numeric:tabular-nums;
}
.brush-mid{
  color:var(--ink-4);
}

@media (max-width:680px){
  .brush{padding:var(--space-3) var(--space-4)}
  .brush-hint{display:none}
  .brush-track{height:60px;margin:0 var(--space-1)}
  .brush-mid{display:none}
}
@media (prefers-reduced-motion:reduce){
  .brush,.brush-span,.density-bar,.selection,.handle{transition:none}
}
</style>
