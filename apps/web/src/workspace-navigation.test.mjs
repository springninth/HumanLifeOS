import assert from 'node:assert/strict'
import test from 'node:test'
import { isWorkspaceRootRoute, persistWorkspaceRoute, restoredWorkspaceRoute, workspaceForHash, workspaceRouteStorageKey } from './workspace-navigation.ts'

function memoryStorage(initial = {}) {
  const values = new Map(Object.entries(initial))
  return { getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, value), values }
}

test('workspace identification groups date routes and preserves editor/object origins', () => {
  assert.equal(workspaceForHash('#/day/2026-10-28?view=detail&detailtab=files'), 'life')
  assert.equal(workspaceForHash('#analytics'), 'analytics')
  assert.equal(workspaceForHash('#health?date=2026-10-21'), 'health')
  assert.equal(workspaceForHash('#finance?tab=organize&date=2026-10-01'), 'finance')
  assert.equal(workspaceForHash('#/write?kind=capture&date=2026-10-28&from=%23%2Fday%2F2026-10-28%3Fview%3Ddetail%26detailtab%3Dfiles'), 'life')
  assert.equal(workspaceForHash('#/objects/project/9d9e1072-2cc6-41e8-a052-b57a94be7543?from=%23analytics'), 'projects')
})

test('workspace routes save and restore only when the stored local route belongs to that workspace', () => {
  const storage = memoryStorage()
  const route = '#finance?tab=transactions&date=2026-10-07'
  assert.equal(persistWorkspaceRoute(storage, route), true)
  assert.equal(storage.values.get(workspaceRouteStorageKey('finance')), route)
  assert.equal(restoredWorkspaceRoute(storage, 'finance', '#finance'), route)
  assert.equal(restoredWorkspaceRoute(storage, 'health', '#health'), '#health')
  storage.values.set(workspaceRouteStorageKey('finance'), '#memory')
  assert.equal(restoredWorkspaceRoute(storage, 'finance', '#finance'), '#finance')
})

test('editing and object deep links highlight their parent without replacing the remembered root route', () => {
  const storage = memoryStorage()
  const lifeRoot = '#/day/2026-10-28?view=detail&detailtab=files'
  const editor = '#/write?kind=capture&date=2026-10-28&from='+encodeURIComponent(lifeRoot)
  const projectRoot = '#projects'
  const projectObject = '#/objects/project/9d9e1072-2cc6-41e8-a052-b57a94be7543?from=%23projects'
  const collectionRoot = '#collections'
  const collectionEdit = '#collections?edit=9d9e1072-2cc6-41e8-a052-b57a94be7543&from=%23collections'
  assert.equal(workspaceForHash(editor), 'life')
  assert.equal(workspaceForHash(projectObject), 'projects')
  assert.equal(workspaceForHash(collectionEdit), 'collections')
  assert.equal(isWorkspaceRootRoute(editor, 'life'), false)
  assert.equal(isWorkspaceRootRoute(projectObject, 'projects'), false)
  assert.equal(isWorkspaceRootRoute(collectionEdit, 'collections'), false)
  assert.equal(persistWorkspaceRoute(storage, lifeRoot), true)
  assert.equal(persistWorkspaceRoute(storage, editor), false)
  assert.equal(persistWorkspaceRoute(storage, projectRoot), true)
  assert.equal(persistWorkspaceRoute(storage, projectObject), false)
  assert.equal(persistWorkspaceRoute(storage, collectionRoot), true)
  assert.equal(persistWorkspaceRoute(storage, collectionEdit), false)
  assert.equal(restoredWorkspaceRoute(storage, 'life', '#life'), lifeRoot)
  assert.equal(restoredWorkspaceRoute(storage, 'projects', '#projects'), projectRoot)
  assert.equal(restoredWorkspaceRoute(storage, 'collections', '#collections'), collectionRoot)
})

test('storage failures do not block a safe workspace fallback', () => {
  assert.equal(persistWorkspaceRoute({ setItem() { throw new Error('denied') } }, '#analytics'), false)
  assert.equal(restoredWorkspaceRoute({ getItem() { throw new Error('denied') } }, 'analytics', '#analytics'), '#analytics')
})

test('invalid and cross-workspace hashes are not accepted as saved workspace routes', () => {
  assert.equal(persistWorkspaceRoute(memoryStorage(), '#not-a-route'), false)
  const storage = memoryStorage({ [workspaceRouteStorageKey('life')]: '#finance?tab=transactions' })
  assert.equal(restoredWorkspaceRoute(storage, 'life', '#/day/2026-10-28?view=overview'), '#/day/2026-10-28?view=overview')
})
