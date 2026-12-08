import { parseRoute, safeReturnHash, type Page } from './route.ts'

export const workspaceIds = ['dashboard', 'life', 'world', 'health', 'projects', 'journal', 'finance', 'collections', 'analytics', 'steam', 'review', 'memory', 'sources', 'data', 'captures', 'search'] as const
export type WorkspaceId = typeof workspaceIds[number]
const workspaceSet = new Set<string>(workspaceIds)
const storagePrefix = 'djlife.workspace-route.v1.'

export function workspaceForHash(hash: string, depth = 0): WorkspaceId | null {
  if (depth > 3 || !safeReturnHash(hash)) return null
  const route = parseRoute(hash)
  const page = route.page as Page
  if (page === 'editor') {
    if (route.editorKind === 'journal') return 'journal'
    return route.returnHash ? workspaceForHash(route.returnHash, depth + 1) : 'captures'
  }
  if (page === 'object') {
    if (route.objectKind === 'project' || route.objectKind === 'task') return 'projects'
    if (route.objectKind === 'collection') return 'collections'
    return route.returnHash ? workspaceForHash(route.returnHash, depth + 1) : 'life'
  }
  if (page === 'life' || page === 'day-detail' || page === 'timeline') return 'life'
  if (page === 'today') return 'dashboard'
  if (page === 'sources') return route.sourceTab === 'steam' ? 'steam' : 'sources'
  return workspaceSet.has(page) ? page as WorkspaceId : null
}

export function workspaceRouteStorageKey(workspace: WorkspaceId) { return storagePrefix + workspace }

export function isWorkspaceRootRoute(hash: string, workspace: WorkspaceId): boolean {
  if (!safeReturnHash(hash) || workspaceForHash(hash) !== workspace) return false
  const route = parseRoute(hash)
  return route.page !== 'editor' && route.page !== 'object' && !(route.page === 'collections' && !!route.editId)
}

export function persistWorkspaceRoute(storage: Pick<Storage, 'setItem'>, hash: string): boolean {
  const workspace = workspaceForHash(hash)
  if (!workspace || !isWorkspaceRootRoute(hash, workspace)) return false
  try { storage.setItem(workspaceRouteStorageKey(workspace), hash); return true } catch { return false }
}

export function restoredWorkspaceRoute(storage: Pick<Storage, 'getItem'>, workspace: WorkspaceId, fallback: string): string {
  try {
    const candidate = storage.getItem(workspaceRouteStorageKey(workspace))
    if (candidate && isWorkspaceRootRoute(candidate, workspace)) return candidate
  } catch { /* Storage can be unavailable; use the safe workspace entry. */ }
  return safeReturnHash(fallback) && workspaceForHash(fallback) === workspace ? fallback : `#${workspace}`
}
