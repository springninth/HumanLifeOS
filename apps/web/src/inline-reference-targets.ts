import type { ReferenceOperation, ReferenceTarget } from './inline-references'

/** Known objects can be previewed even while their companion is still a draft. */
export function operationTargets(operation: ReferenceOperation): ReferenceTarget[] {
  const targets: ReferenceTarget[] = []
  if (operation.finance?.mode === 'existing') targets.push({ type: operation.finance.target_type, id: operation.finance.target_id })
  if (operation.collection?.mode === 'existing') targets.push({ type: 'collection', id: operation.collection.target_id })
  return targets
}

/** A document target list describes the complete saved group, never a partial draft. */
export function draftReferenceTargets(operation: ReferenceOperation): ReferenceTarget[] {
  if (operation.finance?.mode === 'create' || operation.collection?.mode === 'create') return []
  return operationTargets(operation)
}
