// Scroll position belongs to the reading surface, not to the editor or source page.
export type ReadingSurface='life'|'day-detail'
type ReadingPosition={hash:string;y:number;anchor?:string;top?:number}
const key=(surface:ReadingSurface)=>'djlife-reading-return:'+surface
function read(surface:ReadingSurface):ReadingPosition|null{
  try{
    const value=JSON.parse(sessionStorage.getItem(key(surface))||'null') as ReadingPosition|null
    return value&&typeof value.hash==='string'&&typeof value.y==='number'?value:null
  }catch{return null}
}
export function hasReadingPosition(surface:ReadingSurface,hash?:string){
  const saved=read(surface)
  return !!saved&&(!hash||saved.hash===hash)
}
export function rememberReadingPosition(surface:ReadingSurface,hash=location.hash){
  const current=document.activeElement instanceof HTMLElement
    ?document.activeElement.closest<HTMLElement>('[data-reading-anchor]'):null
  const visible=[...document.querySelectorAll<HTMLElement>('#app-main-content [data-reading-anchor]')]
    .find(element=>{const rect=element.getBoundingClientRect();return rect.bottom>100&&rect.top<window.innerHeight*.8})
  const anchor=current||visible
  const value:ReadingPosition={hash,y:window.scrollY}
  if(anchor?.dataset.readingAnchor){
    value.anchor=anchor.dataset.readingAnchor
    value.top=anchor.getBoundingClientRect().top
  }
  try{sessionStorage.setItem(key(surface),JSON.stringify(value))}catch{/* Reading still works without session state. */}
}
export function restoreReadingPosition(surface:ReadingSurface,hash=location.hash){
  const saved=read(surface)
  if(!saved||saved.hash!==hash)return false
  try{sessionStorage.removeItem(key(surface))}catch{}
  const anchor=saved.anchor?[...document.querySelectorAll<HTMLElement>('#app-main-content [data-reading-anchor]')]
    .find(element=>element.dataset.readingAnchor===saved.anchor):null
  const top=anchor&&typeof saved.top==='number'
    ?window.scrollY+anchor.getBoundingClientRect().top-saved.top
    :saved.y
  window.scrollTo(0,Math.max(0,top))
  return true
}
