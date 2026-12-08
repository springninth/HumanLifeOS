export type StatisticMetric = 'sleep'|'heart'|'steps'|'spo2'|'stress'|'workouts'|'computer'|'expense'|'records'
export type InspectorMode = 'floating'|'docked'
export type StatisticsWorkspacePreference = {metrics:StatisticMetric[]|null;inspectorOpen:boolean;inspectorMode:InspectorMode;inspectorWidth:number}

export const STATISTICS_PREFERENCE_KEY='djlife-statistics-workspace-v1'
export const METRIC_ORDER:StatisticMetric[]=['sleep','heart','steps','spo2','stress','workouts','computer','expense','records']
export const DEFAULT_INSPECTOR_WIDTH=440

export function clampInspectorWidth(value:number,viewportWidth:number){
  const max=Math.max(280,Math.min(760,viewportWidth-96))
  return Math.round(Math.min(max,Math.max(280,Number.isFinite(value)?value:DEFAULT_INSPECTOR_WIDTH)))
}

export function inspectorWidthFromKey(width:number,key:string,viewportWidth:number,shift=false){
  const step=shift?40:16
  if(key==='ArrowLeft')return clampInspectorWidth(width+step,viewportWidth)
  if(key==='ArrowRight')return clampInspectorWidth(width-step,viewportWidth)
  if(key==='Home')return clampInspectorWidth(280,viewportWidth)
  if(key==='End')return clampInspectorWidth(760,viewportWidth)
  return clampInspectorWidth(width,viewportWidth)
}

export function readStatisticsPreference(raw:string|null):StatisticsWorkspacePreference{
  const fallback:StatisticsWorkspacePreference={metrics:null,inspectorOpen:false,inspectorMode:'floating',inspectorWidth:DEFAULT_INSPECTOR_WIDTH}
  if(!raw)return fallback
  try{
    const value=JSON.parse(raw) as Record<string,unknown>
    const savedMetrics=Array.isArray(value.metrics)?value.metrics:null
    const metrics=savedMetrics?METRIC_ORDER.filter(id=>savedMetrics.includes(id)):null
    return {metrics,inspectorOpen:value.inspectorOpen===true,inspectorMode:value.inspectorMode==='docked'?'docked':'floating',inspectorWidth:clampInspectorWidth(Number(value.inspectorWidth),2560)}
  }catch{return fallback}
}
