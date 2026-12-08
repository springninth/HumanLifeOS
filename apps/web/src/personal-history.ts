import {request} from './api'
import {personalHistoryAccess} from './personal-history-state'
export const personalHistory=personalHistoryAccess(request)
