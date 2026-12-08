import {createApp} from 'vue'
import MemoryPage from '../../../src/MemoryPage.vue'
import '../../../src/styles/tokens.css'
import '../../../src/styles/base.css'
import '../../../src/styles/primitives.css'
import '../../../src/styles/shell.css'

// Isolated UI entry: API responses are provided by Playwright, never a personal server.
createApp(MemoryPage,{automaticEnabled:new URLSearchParams(location.search).get('automatic')==='true'}).mount('#app')
