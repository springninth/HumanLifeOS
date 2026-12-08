import { normalizeImageAlign, normalizeImageWidth, type ImageAlign } from './image-format.ts'

export type ImageRect = { left: number; right: number; top: number; bottom: number }
export type ResizePoint = { left: number; top: number }

export function resizedImageWidth(startWidth: number, deltaX: number, containerWidth: number, align: ImageAlign): number {
  if (!Number.isFinite(containerWidth) || containerWidth <= 0) return normalizeImageWidth(startWidth)
  const direction = normalizeImageAlign(align) === 'right' ? -1 : 1
  const scale = normalizeImageAlign(align) === 'center' ? 2 : 1
  return normalizeImageWidth(startWidth + direction * scale * deltaX * 100 / containerWidth)
}

export function imageResizeAnchor(image: ImageRect, editor: ImageRect, viewportWidth: number, viewportHeight: number, align: ImageAlign): ResizePoint | null {
  const point = { left: normalizeImageAlign(align) === 'right' ? image.left : image.right, top: image.bottom }
  if (point.left < editor.left || point.left > editor.right || point.top < editor.top || point.top > editor.bottom) return null
  if (point.left < 0 || point.left > viewportWidth || point.top < 0 || point.top > viewportHeight) return null
  return point
}
