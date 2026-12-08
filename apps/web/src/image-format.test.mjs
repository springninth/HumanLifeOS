import test from 'node:test'
import assert from 'node:assert/strict'
import { imageStyle, normalizeImageAlign, normalizeImageWidth } from './image-format.ts'

test('normalizes legacy presets and accepts every integer width from 10 to 100', () => {
  for (const value of [25, 50, 75, 100]) assert.equal(normalizeImageWidth(value), value)
  assert.equal(normalizeImageWidth(37), 37)
  assert.equal(normalizeImageWidth(37.4), 37)
  assert.equal(normalizeImageWidth(undefined), 100)
  assert.equal(normalizeImageWidth('not-a-width'), 100)
  assert.equal(normalizeImageWidth(0), 10)
  assert.equal(normalizeImageWidth(140), 100)
})

test('align defaults to center and produces consistent intrinsic image styles', () => {
  assert.equal(normalizeImageAlign(undefined), 'center')
  assert.equal(normalizeImageAlign('left'), 'left')
  assert.equal(normalizeImageAlign('right'), 'right')
  assert.equal(normalizeImageAlign('other'), 'center')
  assert.equal(imageStyle(37, 'left'), 'display:block;width:37%;max-width:100%;height:auto;margin:0 auto 0 0')
  assert.equal(imageStyle(50, 'center'), 'display:block;width:50%;max-width:100%;height:auto;margin:0 auto')
  assert.equal(imageStyle(75, 'right'), 'display:block;width:75%;max-width:100%;height:auto;margin:0 0 0 auto')
})
