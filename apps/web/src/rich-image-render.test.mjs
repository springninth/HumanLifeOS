import test from 'node:test'
import assert from 'node:assert/strict'
import { LifeImage } from './rich-document.ts'

test('LifeImage renderHTML uses the data attributes emitted by its width and align attributes', () => {
  const output = LifeImage.config.renderHTML({ HTMLAttributes: {
    src: '/api/v1/editor-assets/example/content', alt: 'sample', width: undefined, align: undefined,
    'data-width': 50, 'data-align': 'right',
  } })
  assert.equal(output[0], 'img')
  assert.equal(output[1]['data-width'], 50)
  assert.equal(output[1]['data-align'], 'right')
  assert.equal(output[1].style, 'display:block;width:50%;max-width:100%;height:auto;margin:0 0 0 auto')
})
