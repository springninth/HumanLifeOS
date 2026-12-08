import test from 'node:test'
import assert from 'node:assert/strict'
import { imageResizeAnchor, resizedImageWidth } from './image-resize-geometry.ts'

const image = { left: 240, right: 640, top: 100, bottom: 300 }
const editor = { left: 100, right: 800, top: 50, bottom: 700 }

test('resize drag follows each alignment anchor with the correct geometry', () => {
  assert.equal(resizedImageWidth(50, 40, 800, 'left'), 55)
  assert.equal(resizedImageWidth(50, 40, 800, 'center'), 60)
  assert.equal(resizedImageWidth(50, -40, 800, 'right'), 55)
  assert.equal(resizedImageWidth(50, 1000, 800, 'left'), 100)
  assert.equal(resizedImageWidth(50, -1000, 800, 'right'), 100)
})

test('resize handle anchors to the aligned lower corner and hides outside editor or viewport', () => {
  assert.deepEqual(imageResizeAnchor(image, editor, 1000, 800, 'left'), { left: 640, top: 300 })
  assert.deepEqual(imageResizeAnchor(image, editor, 1000, 800, 'center'), { left: 640, top: 300 })
  assert.deepEqual(imageResizeAnchor(image, editor, 1000, 800, 'right'), { left: 240, top: 300 })
  assert.equal(imageResizeAnchor({ ...image, bottom: 801 }, editor, 1000, 900, 'left'), null)
  assert.equal(imageResizeAnchor({ ...image, right: 1001 }, editor, 1100, 900, 'left'), null)
  assert.equal(imageResizeAnchor({ ...image, bottom: 801 }, { ...editor, bottom: 1200 }, 1000, 800, 'left'), null)
})
