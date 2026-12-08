// Reuse recent date windows across reading/editor navigation. Cursor changes bypass old entries.
const values = new Map<string, { expires: number; value: unknown }>()
const pending = new Map<string, Promise<unknown>>()
export async function readDayWindow<T>(key: string, load: () => Promise<T>): Promise<T> {
  const cached = values.get(key)
  if (cached && cached.expires > Date.now()) return cached.value as T
  if (pending.has(key)) return pending.get(key) as Promise<T>
  const task = load().then(value => {
    values.delete(key)
    values.set(key, { value, expires: Date.now() + 15000 })
    while (values.size > 12) values.delete(values.keys().next().value!)
    return value
  }).finally(() => pending.delete(key))
  pending.set(key, task)
  return task
}
