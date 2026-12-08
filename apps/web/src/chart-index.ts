/** Nearest rendered bucket on an SVG plot whose data occupy 5%–95% of its width. */
export function chartBucketIndex(pointerX:number,left:number,width:number,count:number){
  if(count<=1||width<=0)return 0
  const ratio=Math.max(0,Math.min(1,((pointerX-left)/width-.05)/.90))
  return Math.max(0,Math.min(count-1,Math.round(ratio*(count-1))))
}

/** Navigate the visible aggregation bucket, not one calendar day.
 * Arrows should move one week/month when the chart is grouped.
 */
export function adjacentChartBucketDate(
  buckets:ReadonlyArray<{from:string;to:string}>,
  selected:string,
  direction:-1|1
):string|null{
  if(!buckets.length)return null
  const current=buckets.findIndex(bucket=>selected>=bucket.from&&selected<=bucket.to)
  const next=current<0?(direction===1?0:buckets.length-1):Math.max(0,Math.min(buckets.length-1,current+direction))
  return buckets[next]?.from??null
}
