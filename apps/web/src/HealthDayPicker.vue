<script setup lang="ts">
import {computed,nextTick,ref,watch} from 'vue'
import {healthCalendarDays,healthMoveMonth} from './health-workspace'
import {addDays} from './time-range'

const props=defineProps<{date:string;observedDates?:string[];label?:string;showLegend?:boolean}>()
const emit=defineEmits<{select:[date:string]}>()
const month=ref(props.date.slice(0,7)),monthChoice=ref(false),year=ref(props.date.slice(0,4)),direction=ref<'next'|'prev'>('next')
const calendarRoot=ref<HTMLElement|null>(null)
const dates=computed(()=>healthCalendarDays(month.value))
const observed=computed(()=>new Set(props.observedDates||[]))
const today=new Date().toLocaleDateString('sv-SE')
const focusDate=ref(props.date)
const tabTarget=computed(()=>{const list=dates.value.filter((value):value is string=>!!value);if(list.includes(focusDate.value))return focusDate.value;if(list.includes(props.date))return props.date;if(list.includes(today))return today;return list[0]||''})
watch(()=>props.date,value=>{month.value=value.slice(0,7);year.value=value.slice(0,4);focusDate.value=value})
function chooseMonth(value:number){const n=Number(year.value);if(!Number.isInteger(n)||n<1||n>9999)return;setMonth(`${String(n).padStart(4,'0')}-${String(value).padStart(2,'0')}`);monthChoice.value=false}
function setMonth(next:string){if(next===month.value)return;direction.value=next>month.value?'next':'prev';month.value=next;year.value=next.slice(0,4)}
function move(delta:number){setMonth(healthMoveMonth(month.value,delta))}
function goToday(){setMonth(today.slice(0,7));focusDate.value=today;void nextTick(()=>focusButton(today))}
function focusButton(value:string){calendarRoot.value?.querySelector<HTMLElement>(`[data-date="${value}"]`)?.focus()}
function focusSelected(){(calendarRoot.value?.querySelector<HTMLElement>('[aria-current="date"]')||calendarRoot.value?.querySelector<HTMLElement>('.calendar-days button'))?.focus()}
function weekday(value:string){return new Date(value+'T00:00:00Z').getUTCDay()}
function onDayKey(event:KeyboardEvent,value:string){
  let target:string|null=null
  switch(event.key){
    case 'ArrowLeft':target=addDays(value,-1);break
    case 'ArrowRight':target=addDays(value,1);break
    case 'ArrowUp':target=addDays(value,-7);break
    case 'ArrowDown':target=addDays(value,7);break
    case 'Home':target=addDays(value,-weekday(value));break
    case 'End':target=addDays(value,6-weekday(value));break
    case 'PageUp':setMonth(healthMoveMonth(month.value,event.shiftKey?-12:-1));target=month.value+'-'+value.slice(-2);break
    case 'PageDown':setMonth(healthMoveMonth(month.value,event.shiftKey?12:1));target=month.value+'-'+value.slice(-2);break
    default:return
  }
  event.preventDefault()
  if(!target)return
  const list=healthCalendarDays(target.slice(0,7))
  if(!list.includes(target)){const last=[...list].reverse().find(item=>!!item);if(last)target=last}
  if(target.slice(0,7)!==month.value)setMonth(target.slice(0,7))
  focusDate.value=target
  void nextTick(()=>focusButton(target!))
}
defineExpose({focusSelected})
</script>
<template>
  <div ref="calendarRoot" class="health-calendar" role="group" :aria-label="label||'选择健康日期'">
    <div class="calendar-heading"><button type="button" class="nav" aria-label="上个月" @click="move(-1)">‹</button><button type="button" class="title" :aria-expanded="monthChoice" @click="monthChoice=!monthChoice">{{month.slice(0,4)}} 年 {{Number(month.slice(5))}} 月 <span class="caret" :class="{open:monthChoice}" aria-hidden="true">▾</span></button><button type="button" class="nav" aria-label="下个月" @click="move(1)">›</button></div>
    <Transition name="drop"><div v-if="monthChoice" class="month-choice"><label>年份<input v-model="year" type="number" min="1" max="9999" inputmode="numeric"/></label><div><button v-for="number in 12" :key="number" type="button" :class="{current:month===`${String(year).padStart(4,'0')}-${String(number).padStart(2,'0')}`}" @click="chooseMonth(number)">{{number}} 月</button></div></div></Transition>
    <div class="weekdays" aria-hidden="true"><span v-for="name in ['日','一','二','三','四','五','六']" :key="name" class="weekday">{{name}}</span></div>
    <Transition :name="direction==='next'?'slide-next':'slide-prev'" mode="out-in">
      <div :key="month" class="calendar-days"><template v-for="(value,index) in dates" :key="value||'blank-'+index"><span v-if="!value" aria-hidden="true"></span><button v-else type="button" :data-date="value" :tabindex="value===tabTarget?0:-1" :aria-label="`${value}${observed.has(value)?'，所选范围内有健康记录':''}`" :aria-current="value===date?'date':undefined" :class="{observed:observed.has(value),today:value===today}" @click="focusDate=value;emit('select',value)" @keydown="onDayKey($event,value)">{{Number(value.slice(-2))}}</button></template></div>
    </Transition>
    <div class="calendar-foot"><p v-if="showLegend!==false"><i class="legend-dot" aria-hidden="true"></i>点表示所选范围内有记录。</p><button type="button" class="today-jump" @click="goToday">回到今天</button></div>
  </div>
</template>
<style scoped>
.health-calendar{display:grid;gap:var(--space-2);width:min(360px,100%);padding:var(--space-3);border:1px solid var(--line);border-radius:var(--radius-lg);background:var(--surface);box-shadow:var(--shadow-lg)}
.calendar-heading{display:flex;align-items:center;justify-content:space-between;gap:var(--space-2)}
button{border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink-2);font:inherit;font-size:var(--text-md);cursor:pointer;transition:background var(--motion-fast) var(--motion-ease),border-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease),transform var(--motion-fast) var(--motion-ease-spring)}
button:hover{border-color:var(--line-strong);background:var(--surface-2);color:var(--ink)}
button:active{transform:scale(.96)}
.calendar-heading .nav{width:36px;min-height:36px;padding:0;border-radius:var(--radius-pill);font-size:var(--text-xl);line-height:1}
.calendar-heading .title{flex:1;min-height:36px;padding:var(--space-1) var(--space-2);border-color:transparent;background:transparent;font-weight:600;color:var(--ink)}
.calendar-heading .title:hover{background:var(--surface-3)}
.caret{display:inline-block;color:var(--ink-3);transition:transform var(--motion-control) var(--motion-ease)}
.caret.open{transform:rotate(180deg)}
.month-choice{display:grid;gap:var(--space-2);padding:var(--space-2);border:1px solid var(--line-soft);border-radius:var(--radius-md);background:var(--surface-2)}
.month-choice label{display:flex;align-items:center;gap:var(--space-2);font-size:var(--text-sm)}
.month-choice input{width:100px;min-height:34px;font:inherit}
.month-choice>div{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:var(--space-1)}
.month-choice button{min-height:32px}
.month-choice button.current{border-color:var(--accent-line);background:var(--accent-soft);color:var(--accent-ink)}
.weekdays,.calendar-days{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:var(--space-1);text-align:center}
.weekday{font-size:var(--text-xs);color:var(--ink-3);padding:var(--space-1) 0}
.calendar-days button{position:relative;min-width:0;min-height:36px;padding:0;border-color:transparent;background:transparent;border-radius:var(--radius-pill);font-variant-numeric:tabular-nums}
.calendar-days button:hover{background:var(--surface-3);transform:scale(1.08)}
.calendar-days button:active{transform:scale(.94)}
.calendar-days button.today{border-color:var(--accent);color:var(--accent-ink);font-weight:600}
.calendar-days button.observed::after{content:'';position:absolute;left:calc(50% - 2px);bottom:3px;width:4px;height:4px;border-radius:var(--radius-pill);background:var(--accent);opacity:.7}
.calendar-days button[aria-current=date]{border-color:var(--accent);background:var(--accent);color:var(--on-accent);font-weight:600;box-shadow:var(--shadow-sm)}
.calendar-days button[aria-current=date]:hover{background:var(--accent-hover);transform:scale(1.04)}
.calendar-days button[aria-current=date].observed::after{background:var(--on-accent);opacity:.9}
.calendar-foot{display:flex;align-items:center;justify-content:space-between;gap:var(--space-2);padding-top:var(--space-2);border-top:1px solid var(--line-soft)}
.health-calendar p{display:flex;align-items:center;gap:var(--space-2);margin:0;color:var(--ink-3);font-size:var(--text-xs)}
.legend-dot{width:6px;height:6px;border-radius:var(--radius-pill);background:var(--accent);opacity:.7;flex:none}
.today-jump{min-height:30px;padding:0 var(--space-3);border-radius:var(--radius-pill);font-size:var(--text-sm);color:var(--accent-ink);border-color:var(--accent-line);background:var(--accent-soft)}
.today-jump:hover{background:var(--accent-soft-2);border-color:var(--accent-line);color:var(--accent-ink)}
button:focus-visible,input:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.drop-enter-active,.drop-leave-active{transition:opacity var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease)}
.drop-enter-from,.drop-leave-to{opacity:0;transform:translateY(calc(-1 * var(--space-2)))}
.slide-next-enter-active,.slide-next-leave-active,.slide-prev-enter-active,.slide-prev-leave-active{transition:opacity var(--motion-fast) var(--motion-ease),transform var(--motion-fast) var(--motion-ease)}
.slide-next-enter-from,.slide-prev-leave-to{opacity:0;transform:translateX(var(--space-3))}
.slide-next-leave-to,.slide-prev-enter-from{opacity:0;transform:translateX(calc(-1 * var(--space-3)))}
@media(prefers-reduced-motion:reduce){button,.caret{transition:none}.drop-enter-active,.drop-leave-active,.slide-next-enter-active,.slide-next-leave-active,.slide-prev-enter-active,.slide-prev-leave-active{transition:none}.calendar-days button:hover,.calendar-days button:active{transform:none}}
</style>
