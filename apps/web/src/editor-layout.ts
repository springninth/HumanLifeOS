export const DEFAULT_EDITOR_SPLIT = 60
export const MIN_EDITOR_SPLIT = 35
export const MAX_EDITOR_SPLIT = 80
export const EDITOR_SPLIT_STORAGE_KEY = 'djlife-editor-split-v1'

export function normalizeEditorSplit(value: number, availableWidth = Number.POSITIVE_INFINITY) {
  const minimum = Math.max(MIN_EDITOR_SPLIT, Number.isFinite(availableWidth) ? 320 / Math.max(1, availableWidth) * 100 : MIN_EDITOR_SPLIT)
  const maximum = Math.min(MAX_EDITOR_SPLIT, Number.isFinite(availableWidth) ? (availableWidth - 340) / Math.max(1, availableWidth) * 100 : MAX_EDITOR_SPLIT)
  return Math.round(Math.min(Math.max(value, minimum), Math.max(minimum, maximum)))
}

export function editorSplitFromPointer(clientX: number, left: number, width: number, separatorWidth = 16) {
  const available = Math.max(1, width - separatorWidth)
  const ratio = ((clientX - left - separatorWidth / 2) / available) * 100
  return normalizeEditorSplit(ratio, available)
}

export function editorSplitFromKey(current: number, key: string, shift = false, availableWidth = Number.POSITIVE_INFINITY) {
  const step = shift ? 5 : 2
  if (key === 'ArrowLeft') return normalizeEditorSplit(current - step, availableWidth)
  if (key === 'ArrowRight') return normalizeEditorSplit(current + step, availableWidth)
  if (key === 'Home') return normalizeEditorSplit(MIN_EDITOR_SPLIT, availableWidth)
  if (key === 'End') return normalizeEditorSplit(MAX_EDITOR_SPLIT, availableWidth)
  return normalizeEditorSplit(current, availableWidth)
}

export function mapEditorSelection(selection: { from: number; to: number } | null, mapPosition: (position: number, association: number) => number) {
  if (!selection) return null
  if (selection.from === selection.to) {
    const position = mapPosition(selection.to, 1)
    return { from: position, to: position }
  }
  return { from: mapPosition(selection.from, -1), to: mapPosition(selection.to, 1) }
}

export function editorLayoutFor(width: number, left: number, headerBottom = 0) {
  return {
    narrowInspector: width < 920,
    inspectorLeft: Math.max(0, Math.round(left)),
    inspectorTop: Math.max(0, Math.ceil(headerBottom)),
  }
}
