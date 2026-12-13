/** Navigation-only cache. A full browser reload discards all values and requests. */
export class MemoryRequestCache {
  private entries = new Map<string, Promise<unknown>>();

  get<T>(key: string, load: () => Promise<T>): Promise<T> {
    const existing = this.entries.get(key);
    if (existing) return existing as Promise<T>;
    const pending = Promise.resolve().then(load).catch(error => {
      if (this.entries.get(key) === pending) this.entries.delete(key);
      throw error;
    });
    this.entries.set(key, pending);
    return pending;
  }

  invalidate(matches: (key: string) => boolean) {
    for (const key of this.entries.keys()) if (matches(key)) this.entries.delete(key);
  }
}

export function metricsCacheKey(repo: string, branch: string, head: string, count: number, resource: string) {
  return JSON.stringify([repo, branch, head, count, resource]);
}
