// Values are deliberately coarse and are only read while a challenge is open.
export function challengeEnvironment(browser: Window = window) {
  try {
    const pointer = (value: string) => browser.matchMedia?.(`(pointer: ${value})`).matches;
    const primaryPointer = pointer('fine') ? 'f' : pointer('coarse') ? 'c' : pointer('none') ? 'n' : 'u';
    const points = browser.navigator.maxTouchPoints;
    const touch = Number.isInteger(points) && points >= 0 ? Math.min(points, 2) : 'u';
    const webdriver = browser.navigator.webdriver;
    return `1.${primaryPointer}.${touch}.${typeof webdriver === 'boolean' ? Number(webdriver) : 'u'}`;
  } catch {
    // Privacy settings can disable browser capability APIs.
    return undefined;
  }
}

export function challengeActivity(start: number) {
  const counts = { move: 0, down: 0, key: 0, activate: 0 };
  let previous: { id: number; x: number; y: number } | undefined;
  let distance = 0;
  const bucket = (value: number) => value < 2 ? value : value < 5 ? 2 : 3;
  return {
    move(id: number, x: number, y: number, trusted: boolean) {
      if (!trusted || !Number.isFinite(x) || !Number.isFinite(y)) return;
      if (counts.move < 5) counts.move++;
      if (distance >= 160) return;
      if (previous?.id === id) {
        distance = Math.min(160, distance + Math.hypot(x - previous.x, y - previous.y));
      }
      previous = distance < 160 ? { id, x, y } : undefined;
    },
    endPointer() {
      previous = undefined;
    },
    record(activity: 'down' | 'key' | 'activate', trusted: boolean) {
      if (trusted && counts[activity] < 5) counts[activity]++;
    },
    header(now: number) {
      const duration = now - start;
      const elapsed = duration < 800 ? 0 : duration < 3000 ? 1 : duration < 15000 ? 2 : 3;
      const travel = distance < 8 ? 0 : distance < 48 ? 1 : distance < 160 ? 2 : 3;
      return [1, bucket(counts.move), bucket(counts.down), bucket(counts.key), bucket(counts.activate), elapsed, travel].join('.');
    },
  };
}
