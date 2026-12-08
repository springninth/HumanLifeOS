import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync,existsSync} from 'node:fs'

const html=readFileSync(new URL('../index.html',import.meta.url),'utf8')
const manifest=JSON.parse(readFileSync(new URL('../public/manifest.webmanifest',import.meta.url),'utf8'))
const main=readFileSync(new URL('./main.ts',import.meta.url),'utf8')

test('HTML splash is available before Vue, requires no fetched image or script',()=>{
 const css=html.indexOf('<style>')
 const splash=html.indexOf('id="djlife-startup"')
 const app=html.indexOf('id="app"')
 const module=html.indexOf('src="/src/main.ts"')
 assert.ok(css>=0&&css<splash)
 assert.ok(splash>css&&splash<app&&app<module)
 assert.match(html,/\.djlife-startup-mark/)
 assert.match(html,/prefers-reduced-motion:reduce/)
 assert.match(html,/apple-mobile-web-app-capable/)
 assert.match(html,/rel="manifest"/)
 assert.doesNotMatch(html,/\<script(?![^>]*type="module")/i)
})

test('PWA starts on root and uses only existing static icon',()=>{
 assert.equal(manifest.start_url,'/')
 assert.equal(manifest.scope,'/')
 assert.equal(manifest.display,'standalone')
 assert.equal(manifest.background_color,'#fbfaf8')
 assert.ok(manifest.icons.some(icon=>icon.src==='/favicon.svg'))
 assert.ok(existsSync(new URL('../public/favicon.svg',import.meta.url)))
})

test('first render removes splash after mounting Vue, no separate startup network request',()=>{
 assert.ok(main.indexOf("createApp(App).mount('#app')")>=0)
 assert.ok(main.indexOf("document.documentElement.classList.add('djlife-ready')")>main.indexOf("createApp(App).mount('#app')"))
 assert.ok(main.includes("requestAnimationFrame"))
})

test('slow or failed startup offers a script-independent retry',()=>{
 assert.match(html,/\.djlife-startup-retry\{visibility:hidden;animation:djlife-startup-retry 0s linear 9s forwards\}/)
 assert.match(html,/<form class="djlife-startup-retry" action="" method="get"><button type="submit">重新尝试<\/button><\/form>/)
})
