<script setup lang="ts">
import {computed,ref,useId} from 'vue'
import type {Granularity} from './time-range'
import {chartBucketIndex,adjacentChartBucketDate} from './chart-index'
import {describeCoverage} from './statistics-data'

type ChartBucket={from:string;to:string;value:number|null;covered:number;days:number;samples?:number}
const props=defineProps<{
  title:string;tone:string;loading?:boolean;loadError?:boolean;unit:string;description:string;
  summary:ChartBucket|null;compareSummary:ChartBucket|null;summaryLabel:string;
  from:string;to:string;grain:Granularity;points:ChartBucket[];comparison:ChartBucket[];
  selected:string;hover:string;format:(value:number)=>string
}>()
const emit=defineEmits<{hover:[date:string];select:[date:string]}>()

const gradId=`trend-area-${useId()}`
const localHover=ref(false)

const maxValue=computed(()=>Math.max(1,...[...props.points,...props.comparison].map(p=>p.value??0)))
const hasPrimaryData=computed(()=>props.points.some(p=>p.value!=null))
const hasAnyData=computed(()=>hasPrimaryData.value||props.comparison.some(p=>p.value!=null))
const grainName=computed(()=>({day:'日',week:'周',month:'月'} as const)[props.grain])
const effective=computed(()=>props.hover||props.selected)
const activeIndex=computed(()=>props.points.findIndex(point=>effective.value>=point.from&&effective.value<=point.to))
const active=computed(()=>props.points[activeIndex.value]||null)
const compareIndex=computed(()=>activeIndex.value<0||!props.comparison.length?-1:Math.min(props.comparison.length-1,Math.round(activeIndex.value/Math.max(1,props.points.length-1)*Math.max(0,props.comparison.length-1))))
const compared=computed(()=>props.comparison[compareIndex.value]||null)
const sameYear=computed(()=>props.from.slice(0,4)===props.to.slice(0,4))

const midAxisLabel=computed(()=>{
  if(props.points.length<3)return ''
  const mid=props.points[Math.floor(props.points.length/2)]
  if(!mid)return ''
  return sameYear.value?mid.from.slice(5):mid.from
})

const delta=computed(()=>{
  const cur=props.summary?.value
  const prev=props.compareSummary?.value
  if(cur==null||prev==null)return null
  const diff=cur-prev
  if(Math.abs(diff)<1e-9)return {dir:'flat' as const,label:'持平'}
  const dir=diff>0?('up' as const):('down' as const)
  if(prev>0){
    const pct=Math.abs(diff/prev)*100
    return {dir,label:`${dir==='up'?'↑':'↓'} ${pct>=100?Math.round(pct):pct.toFixed(1)}%`}
  }
  return {dir,label:dir==='up'?'↑ 新增':'↓ 减少'}
})

function x(index:number,length:number){return length<=1?500:50+index/(length-1)*900}
function y(value:number){return 175-Math.max(0,value)/maxValue.value*138}

function segments(items:ChartBucket[]){
  const output:string[]=[],part:string[]=[]
  items.forEach((item,index)=>{
    if(item.value==null){
      if(part.length>=2)output.push(part.join(' '))
      part.length=0
    }else{
      part.push(`${x(index,items.length)},${y(item.value)}`)
    }
  })
  if(part.length>=2)output.push(part.join(' '))
  return output
}

function areaPolygons(items:ChartBucket[]){
  const output:string[]=[]
  let part:{x:number;y:number}[]=[]
  const flush=()=>{
    if(part.length>=2){
      const first=part[0]!,last=part[part.length-1]!
      output.push(`${first.x},175 ${part.map(p=>`${p.x},${p.y}`).join(' ')} ${last.x},175`)
    }
    part=[]
  }
  items.forEach((item,index)=>{
    if(item.value==null)flush()
    else part.push({x:x(index,items.length),y:y(item.value)})
  })
  flush()
  return output
}

// Show crisp circular HTML dots for sparse series or isolated single points (whose neighbors are missing)
const visibleDots=computed(()=>{
  const items=props.points
  const len=items.length
  const showAll=len<=28
  const out:{key:number;left:number;top:number;isolated:boolean;isActive:boolean}[]=[]
  items.forEach((item,i)=>{
    if(item.value==null)return
    const prevNull=i===0||items[i-1]?.value==null
    const nextNull=i===len-1||items[i+1]?.value==null
    const isolated=prevNull&&nextNull
    if(showAll||isolated){
      out.push({key:i,left:x(i,len)/10,top:y(item.value)/2,isolated,isActive:i===activeIndex.value})
    }
  })
  return out
})

// Subtle gap bands at baseline for missing buckets when data is partially covered
const missingGaps=computed(()=>{
  const items=props.points
  const len=items.length
  if(!hasPrimaryData.value||len<2)return []
  const step=900/Math.max(1,len-1)
  const gaps:{x:number;w:number}[]=[]
  let start=-1
  for(let i=0;i<=len;i++){
    const missing=i<len&&items[i]?.value==null
    if(missing&&start<0)start=i
    else if(!missing&&start>=0){
      const x1=Math.max(50,x(start,len)-step*0.35)
      const x2=Math.min(950,x(i-1,len)+step*0.35)
      gaps.push({x:x1,w:Math.max(6,x2-x1)})
      start=-1
    }
  }
  return gaps
})

const activeLeftPct=computed(()=>activeIndex.value<0?50:x(activeIndex.value,props.points.length)/10)
const activeTopPct=computed(()=>active.value?.value==null?null:y(active.value.value)/2)
const compareDotPos=computed(()=>{
  if(compareIndex.value<0||compared.value?.value==null)return null
  return {left:x(compareIndex.value,props.comparison.length)/10,top:y(compared.value.value)/2}
})
const tooltipAlign=computed(()=>activeLeftPct.value<26?'left':activeLeftPct.value>74?'right':'center')
const showFloatingTooltip=computed(()=>(localHover.value||!!props.hover)&&!!active.value&&!props.loading&&!props.loadError)

function bucketLabel(bucket:ChartBucket){
  return bucket.from===bucket.to?bucket.from:`${bucket.from} 至 ${bucket.to}`
}

function pointDate(e:MouseEvent|PointerEvent){
  const rect=(e.currentTarget as HTMLElement).getBoundingClientRect()
  const index=chartBucketIndex(e.clientX,rect.left,rect.width,props.points.length)
  return props.points[index]?.from||props.from
}

function onPointerHover(e:PointerEvent){
  if(e.pointerType==='mouse'||e.pointerType==='pen'){
    localHover.value=true
    emit('hover',pointDate(e))
  }
}

function onPointerLeave(){
  localHover.value=false
  emit('hover','')
}

function keyboard(e:KeyboardEvent){
  if(e.key==='ArrowLeft'||e.key==='ArrowRight'){
    e.preventDefault()
    const next=adjacentChartBucketDate(props.points,props.selected||props.from,e.key==='ArrowLeft'?-1:1)
    if(next)emit('select',next)
  }else if(e.key==='Enter'||e.key===' '){
    e.preventDefault()
    const date=active.value?.from||props.selected||props.from
    if(date)emit('select',date)
  }
}
</script>

<template>
  <section class="trend-chart" :class="{hovering:showFloatingTooltip}" :style="{'--chart-tone':tone}">
    <header class="trend-heading">
      <div class="title-group">
        <span class="tone-dot" aria-hidden="true"></span>
        <h3>{{title}}</h3>
      </div>
      <div class="heading-right">
        <slot name="extra"/>
        <span class="metric-unit">{{unit}}</span>
      </div>
    </header>

    <div class="kpi-block">
      <div class="kpi-main">
        <strong class="kpi-value">{{loading?'读取中…':loadError?'读取失败':summary?.value==null?'暂无数值':format(summary.value)}}</strong>
        <span v-if="summary&&!loading&&!loadError" class="kpi-label">{{summaryLabel}}</span>
        <span v-if="delta&&!loading&&!loadError" class="delta-badge" :class="delta.dir">{{delta.label}}</span>
      </div>

      <div v-if="!loading&&!loadError" class="kpi-meta">
        <span v-if="summary" class="coverage-pill" :class="{complete:summary.covered===summary.days&&summary.days>0,empty:summary.covered===0}">
          <i class="cov-dot" aria-hidden="true"></i>{{describeCoverage(summary)}}
        </span>
        <span v-if="compareSummary" class="compare-meta">
          对比 {{compareSummary.value==null?'暂无数值':format(compareSummary.value)}}
          <small>({{compareSummary.covered}}/{{compareSummary.days}}天)</small>
        </span>
      </div>
    </div>

    <div
      class="plot"
      tabindex="0"
      role="group"
      :aria-label="`${title}趋势图。左右方向键按${grainName}移动，回车打开所选日期来源；点击或轻触图表可选日期`"
      @pointermove="onPointerHover"
      @pointerleave="onPointerLeave"
      @click="emit('select',pointDate($event))"
      @keydown="keyboard"
    >
      <div v-if="!loading&&!loadError&&hasAnyData" class="scale" aria-hidden="true">
        <span>{{format(maxValue)}}</span>
        <span>{{format(maxValue/2)}}</span>
        <span>{{format(0)}}</span>
      </div>

      <div class="plot-stage">
        <svg viewBox="0 0 1000 200" preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient :id="gradId" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" class="area-stop-top"/>
              <stop offset="100%" class="area-stop-bottom"/>
            </linearGradient>
          </defs>

          <line class="grid" x1="50" y1="37" x2="950" y2="37"/>
          <line class="grid" x1="50" y1="106" x2="950" y2="106"/>
          <line class="grid baseline" x1="50" y1="175" x2="950" y2="175"/>

          <!-- Visual gap indicators for missing dates (never rendered as zero) -->
          <rect
            v-for="(gap,gi) in missingGaps"
            :key="'gap'+gi"
            :x="gap.x"
            y="169"
            :width="gap.w"
            height="6"
            class="missing-gap"
          />

          <!-- Soft gradient area under contiguous primary segments -->
          <polygon
            v-for="(poly,pi) in areaPolygons(points)"
            :key="'a'+pi"
            :points="poly"
            :fill="`url(#${gradId})`"
          />

          <polyline v-for="(part,i) in segments(comparison)" :key="'c'+i" :points="part" class="comparison"/>
          <polyline v-for="(part,i) in segments(points)" :key="'p'+i" :points="part" class="primary-line"/>

          <line
            v-if="activeIndex>=0&&!loading&&!loadError"
            class="cursor"
            :class="{hovering:showFloatingTooltip}"
            :x1="x(activeIndex,points.length)"
            :x2="x(activeIndex,points.length)"
            y1="18"
            y2="175"
          />
        </svg>

        <!-- Crisp circular HTML point overlay (never distorted by aspect ratio) -->
        <div v-if="!loading&&!loadError" class="point-overlay" aria-hidden="true">
          <span
            v-for="dot in visibleDots"
            :key="dot.key"
            class="point-dot"
            :class="{isolated:dot.isolated,hidden:dot.isActive}"
            :style="{left:dot.left+'%',top:dot.top+'%'}"
          ></span>
          <span
            v-if="compareDotPos"
            class="active-compare-dot"
            :style="{left:compareDotPos.left+'%',top:compareDotPos.top+'%'}"
          ></span>
          <span
            v-if="activeIndex>=0&&activeTopPct!=null"
            class="active-primary-dot"
            :style="{left:activeLeftPct+'%',top:activeTopPct+'%'}"
          ></span>
        </div>

        <!-- Floating interactive crosshair tooltip -->
        <div
          v-if="showFloatingTooltip&&active"
          class="floating-tooltip"
          :class="tooltipAlign"
          :style="{left:activeLeftPct+'%'}"
          aria-hidden="true"
        >
          <div class="tt-date">
            <span>{{bucketLabel(active)}}</span>
            <small v-if="grain!=='day'">{{active.covered}}/{{active.days}}天</small>
          </div>
          <div class="tt-row primary">
            <i class="tt-dot" aria-hidden="true"></i>
            <strong :class="{missing:active.value==null}">{{active.value==null?'暂无记录 · 不补零':format(active.value)}}</strong>
          </div>
          <div v-if="compared" class="tt-row compare">
            <i class="tt-dot compare" aria-hidden="true"></i>
            <span>{{compared.from===compared.to?compared.from.slice(5):`${compared.from.slice(5)}–${compared.to.slice(5)}`}}</span>
            <strong>{{compared.value==null?'暂无':format(compared.value)}}</strong>
          </div>
          <div class="tt-cta">{{grain==='day'?'点击查看当天资料':'点击查看起始日资料'}}</div>
        </div>
      </div>

      <div v-if="loading||loadError||!hasPrimaryData" class="no-data">
        <span>{{loading?'正在读取选期数据…':loadError?'本期数据读取失败':'这段时间暂无已接入的数值'}}</span>
      </div>
    </div>

    <div class="axis">
      <span>{{sameYear?from.slice(5):from}}</span>
      <span v-if="midAxisLabel" class="axis-mid">{{midAxisLabel}}</span>
      <span>{{sameYear?to.slice(5):to}}</span>
    </div>

    <footer class="card-footer">
      <p v-if="active&&!loading&&!loadError" class="selected-readout">
        <span class="readout-tag">{{hover?'指向':'选中'}}</span>
        <span class="readout-date">{{bucketLabel(active)}}</span>
        <strong class="readout-val" :class="{missing:active.value==null}">{{active.value==null?'无记录':format(active.value)}}</strong>
        <span v-if="compared" class="readout-compare">对比 {{compared.value==null?'无记录':format(compared.value)}}</span>
      </p>
      <p v-else class="metric-desc">{{description}}</p>
      <span class="desc-tip" :title="description">{{grain==='day'?'点图表查来源':`按${grainName}聚合`}}</span>
    </footer>
  </section>
</template>

<style scoped>
.trend-chart{
  display:flex;
  flex-direction:column;
  min-width:0;
  padding:var(--space-5);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
  transition:border-color var(--motion-control) var(--motion-ease),box-shadow var(--motion-panel) var(--motion-ease);
}
.trend-chart:hover{
  border-color:var(--line-strong);
  box-shadow:var(--shadow-card-lift);
}
.trend-chart:focus-within{
  border-color:var(--accent-line);
  box-shadow:var(--shadow-sm);
}

.trend-heading{
  display:flex;
  justify-content:space-between;
  align-items:center;
  gap:var(--space-3);
  flex-wrap:wrap;
}
.title-group{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  min-width:0;
}
.tone-dot{
  width:9px;
  height:9px;
  flex:none;
  border-radius:var(--radius-pill);
  background:var(--chart-tone);
  outline:3px solid color-mix(in srgb,var(--chart-tone) 18%,transparent);
}
.trend-heading h3{
  margin:0;
  font-size:var(--text-lg);
  font-weight:700;
  letter-spacing:-.02em;
  color:var(--ink);
}
.heading-right{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  flex-wrap:wrap;
  margin-left:auto;
}
.metric-unit{
  flex:none;
  padding:2px var(--space-2);
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-weight:500;
}

.kpi-block{
  display:grid;
  gap:var(--space-2);
  margin:var(--space-4) 0 var(--space-3);
}
.kpi-main{
  display:flex;
  align-items:baseline;
  flex-wrap:wrap;
  gap:var(--space-2);
}
.kpi-value{
  color:var(--ink);
  font-size:var(--text-2xl);
  font-weight:700;
  font-variant-numeric:tabular-nums;
  letter-spacing:-.035em;
  line-height:1.15;
}
.kpi-label{
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-weight:500;
}
.delta-badge{
  display:inline-flex;
  align-items:center;
  padding:2px 8px;
  border-radius:var(--radius-pill);
  border:1px solid var(--line);
  background:var(--surface-2);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-weight:650;
  font-variant-numeric:tabular-nums;
  line-height:1.4;
}
.delta-badge.up{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
}
.delta-badge.down{
  border-color:var(--signal-line);
  background:var(--signal-soft);
  color:var(--signal-ink);
}

.kpi-meta{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-variant-numeric:tabular-nums;
}
.coverage-pill{
  display:inline-flex;
  align-items:center;
  gap:5px;
  padding:2px 9px;
  border-radius:var(--radius-pill);
  border:1px solid var(--line-soft);
  background:var(--surface-2);
  color:var(--ink-2);
  font-size:var(--text-xs);
  line-height:1.5;
}
.coverage-pill.complete{
  border-color:var(--signal-line);
  background:var(--signal-soft);
  color:var(--signal-ink);
}
.coverage-pill.empty{
  color:var(--ink-3);
}
.cov-dot{
  width:5px;
  height:5px;
  border-radius:var(--radius-pill);
  background:var(--warning-solid);
  flex:none;
}
.coverage-pill.complete .cov-dot{background:var(--signal-ink)}
.coverage-pill.empty .cov-dot{background:var(--ink-4)}
.compare-meta{
  color:var(--ink-3);
}
.compare-meta small{
  color:var(--ink-4);
  font-size:var(--text-xs);
}

.plot{
  position:relative;
  height:208px;
  border-radius:var(--radius-md);
  background:var(--surface-2);
  border:1px solid var(--line-soft);
  touch-action:pan-y;
  cursor:crosshair;
  user-select:none;
}
.plot:focus-visible{
  outline:none;
  box-shadow:var(--ring);
}
.plot-stage{
  position:relative;
  width:100%;
  height:100%;
}
.plot svg{
  display:block;
  width:100%;
  height:100%;
  overflow:visible;
}
.scale{
  position:absolute;
  left:var(--space-2);
  top:var(--space-2);
  bottom:var(--space-3);
  z-index:1;
  display:flex;
  flex-direction:column;
  justify-content:space-between;
  pointer-events:none;
}
.scale span{
  display:inline-block;
  width:fit-content;
  padding:0 5px;
  border-radius:var(--radius-xs);
  background:color-mix(in srgb,var(--surface-2) 84%,transparent);
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-variant-numeric:tabular-nums;
  line-height:1.35;
}

.area-stop-top{
  stop-color:var(--chart-tone);
  stop-opacity:.22;
}
.area-stop-bottom{
  stop-color:var(--chart-tone);
  stop-opacity:.01;
}
.grid{
  stroke:var(--line);
  stroke-width:1;
  stroke-dasharray:2 4;
  vector-effect:non-scaling-stroke;
}
.grid.baseline{
  stroke-dasharray:none;
  stroke:var(--line);
}
.missing-gap{
  fill:color-mix(in srgb,var(--ink-4) 16%,transparent);
}
.primary-line,.comparison{
  fill:none;
  stroke-linecap:round;
  stroke-linejoin:round;
  vector-effect:non-scaling-stroke;
}
.primary-line{
  stroke:var(--chart-tone);
  stroke-width:2.5;
}
.comparison{
  stroke:var(--ink-4);
  stroke-dasharray:5 4;
  stroke-width:1.75;
}
.cursor{
  stroke:var(--ink-4);
  stroke-width:1.25;
  stroke-dasharray:3 3;
  vector-effect:non-scaling-stroke;
}
.cursor.hovering{
  stroke:var(--accent);
  stroke-dasharray:none;
}

.point-overlay{
  position:absolute;
  inset:0;
  pointer-events:none;
}
.point-dot{
  position:absolute;
  width:5px;
  height:5px;
  transform:translate(-50%,-50%);
  border-radius:var(--radius-pill);
  background:var(--chart-tone);
  border:1.5px solid var(--surface);
}
.point-dot.isolated{
  width:7px;
  height:7px;
}
.point-dot.hidden{
  opacity:0;
}
.active-compare-dot{
  position:absolute;
  width:7px;
  height:7px;
  transform:translate(-50%,-50%);
  border-radius:var(--radius-pill);
  background:var(--ink-4);
  border:1.5px solid var(--surface);
}
.active-primary-dot{
  position:absolute;
  width:10px;
  height:10px;
  transform:translate(-50%,-50%);
  border-radius:var(--radius-pill);
  background:var(--chart-tone);
  border:2px solid var(--surface);
  outline:4px solid color-mix(in srgb,var(--chart-tone) 24%,transparent);
  box-shadow:var(--shadow-xs);
}

.floating-tooltip{
  position:absolute;
  top:var(--space-2);
  z-index:4;
  min-width:148px;
  max-width:220px;
  padding:var(--space-2) var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:color-mix(in srgb,var(--surface) 96%,transparent);
  box-shadow:var(--shadow-md);
  pointer-events:none;
  display:grid;
  gap:3px;
  font-variant-numeric:tabular-nums;
}
.floating-tooltip.center{transform:translateX(-50%)}
.floating-tooltip.left{transform:translateX(8px)}
.floating-tooltip.right{transform:translateX(calc(-100% - 8px))}
.tt-date{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-2);
  font-size:var(--text-xs);
  font-weight:650;
  color:var(--ink-2);
}
.tt-date small{
  font-size:var(--text-xs);
  font-weight:500;
  color:var(--ink-3);
}
.tt-row{
  display:flex;
  align-items:center;
  gap:6px;
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.tt-row.primary strong{
  font-size:var(--text-sm);
  font-weight:700;
  color:var(--ink);
}
.tt-row.primary strong.missing{
  font-size:var(--text-xs);
  font-weight:500;
  color:var(--ink-3);
}
.tt-row.compare strong{
  margin-left:auto;
  color:var(--ink-2);
  font-weight:600;
}
.tt-dot{
  width:7px;
  height:7px;
  flex:none;
  border-radius:var(--radius-pill);
  background:var(--chart-tone);
}
.tt-dot.compare{
  background:var(--ink-4);
}
.tt-cta{
  margin-top:2px;
  padding-top:3px;
  border-top:1px solid var(--line-soft);
  font-size:var(--text-xs);
  color:var(--accent-ink);
  font-weight:550;
}

.no-data{
  position:absolute;
  inset:0;
  display:grid;
  place-items:center;
  padding:var(--space-4);
  pointer-events:none;
}
.no-data span{
  padding:var(--space-2) var(--space-3);
  border-radius:var(--radius-pill);
  background:color-mix(in srgb,var(--surface) 88%,transparent);
  border:1px solid var(--line-soft);
  color:var(--ink-3);
  font-size:var(--text-xs);
}

.axis{
  display:flex;
  justify-content:space-between;
  align-items:center;
  padding:var(--space-2) var(--space-1) 0;
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-variant-numeric:tabular-nums;
}
.axis-mid{
  color:var(--ink-4);
}

.card-footer{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-2);
  flex-wrap:wrap;
  margin-top:var(--space-3);
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.selected-readout{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:6px;
  margin:0;
  min-width:0;
  font-variant-numeric:tabular-nums;
}
.readout-tag{
  padding:1px 6px;
  border-radius:var(--radius-xs);
  background:var(--surface-3);
  color:var(--ink-2);
  font-weight:600;
}
.readout-date{
  color:var(--ink-2);
}
.readout-val{
  color:var(--ink);
  font-weight:700;
}
.readout-val.missing{
  color:var(--ink-3);
  font-weight:500;
}
.readout-compare{
  color:var(--ink-3);
}
.metric-desc{
  margin:0;
  color:var(--ink-3);
  line-height:1.5;
}
.desc-tip{
  margin-left:auto;
  color:var(--ink-4);
  white-space:nowrap;
  cursor:help;
}

@media (max-width:680px){
  .trend-chart{padding:var(--space-4)}
  .plot{height:188px}
  .axis-mid,.desc-tip{display:none}
}
@media (prefers-reduced-motion:reduce){
  .trend-chart{transition:none}
}
</style>
