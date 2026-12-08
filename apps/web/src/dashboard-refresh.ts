/** Coalesce changes arriving during a dashboard load into one follow-up load. */
export function createDashboardRefresh(load:()=>Promise<void>) {
  let running=false, pending=false, disposed=false, started=false, lastCursor:number|undefined
  async function run() {
    running=true
    try { await load() }
    finally {
      running=false
      if(pending&&!disposed) { pending=false; void run() }
    }
  }
  return {
    update(ready:boolean,cursor:number) {
      if(disposed||!ready)return
      if(started&&cursor===lastCursor)return
      started=true;lastCursor=cursor
      if(running)pending=true; else void run()
    },
    dispose() { disposed=true; pending=false }
  }
}
