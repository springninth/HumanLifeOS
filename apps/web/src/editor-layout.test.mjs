import assert from 'node:assert/strict'
import test from 'node:test'
import { editorLayoutFor, editorSplitFromKey, editorSplitFromPointer, mapEditorSelection, normalizeEditorSplit } from './editor-layout.ts'

test('the inspector stays beside the editor when the workspace is at least 920px wide', () => {
  assert.deepEqual(editorLayoutFor(1032, 248, 154), { narrowInspector: false, inspectorLeft: 248, inspectorTop: 154 })
  assert.equal(editorLayoutFor(920, 92).narrowInspector, false)
})

test('a narrow workspace switches to the inspector panel without crossing the workspace edge', () => {
  assert.deepEqual(editorLayoutFor(919, 248, 153.6), { narrowInspector: true, inspectorLeft: 248, inspectorTop: 154 })
  assert.deepEqual(editorLayoutFor(390, 0, 116), { narrowInspector: true, inspectorLeft: 0, inspectorTop: 116 })
  assert.deepEqual(editorLayoutFor(800, -12, -10), { narrowInspector: true, inspectorLeft: 0, inspectorTop: 0 })
})

test('editor split defaults to a readable 60/40 balance and keeps both panes usable', () => {
  assert.equal(normalizeEditorSplit(60, 2400), 60)
  assert.equal(normalizeEditorSplit(5, 2400), 35)
  assert.equal(normalizeEditorSplit(95, 900), 62)
})

test('pointer and keyboard can resize the editor split with bounded ratios', () => {
  assert.equal(editorSplitFromPointer(1438, 0, 2400), 60)
  assert.equal(editorSplitFromKey(60, 'ArrowLeft'), 58)
  assert.equal(editorSplitFromKey(60, 'ArrowRight', true), 65)
  assert.equal(editorSplitFromKey(60, 'Home'), 35)
  assert.equal(editorSplitFromKey(60, 'End', false, 900), 62)
  assert.equal(editorSplitFromKey(60, 'Escape'), 60)
})

test('saved cursor and range map through edits made while the materials panel is open', () => {
  const mapped = mapEditorSelection({ from: 12, to: 18 }, (position, association) => position + (position > 14 || (position === 14 && association > 0) ? 3 : 0))
  assert.deepEqual(mapped, { from: 12, to: 21 })
  assert.deepEqual(mapEditorSelection({ from: 14, to: 14 }, (position, association) => position + (association > 0 ? 3 : 0)), { from: 17, to: 17 })
  assert.equal(mapEditorSelection(null, position => position), null)
})
