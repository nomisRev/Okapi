// One process-local test bucket. No durability or sharing across workers.
const data = new Map()
let count = 0n

export class Bucket {
  get(key) { return data.get(key)?.slice() }
  set(key, bytes) { data.set(key, bytes.slice()) }
}

export function open(name) {
  if (name !== "") throw {tag: "no-such-store"}
  return new Bucket()
}

// The guest uses a separate key for the counter.
export function increment(bucket, key, delta) {
  if (!(bucket instanceof Bucket) || key !== "n") throw {tag: "access-denied"}
  count += delta
  return count
}
