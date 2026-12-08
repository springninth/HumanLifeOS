import {request} from './api'
import {automaticMemoryAccess} from './automatic-memory-policy'
export const autoMemoryPolicy=automaticMemoryAccess(request)
