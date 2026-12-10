// 디버그 기록: 최근 100줄. 글 내용은 절대 넣지 않는다(길이만).
const MAX_LINES = 100;

let listEl: HTMLOListElement | null = null;

export function pad(n: number): string {
  return String(n).padStart(2, '0');
}

export function clock(d: Date = new Date()): string {
  return `${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function initDebug(el: HTMLOListElement): void {
  listEl = el;
}

export function debug(event: string): void {
  const d = new Date();
  console.log(`[g2t] ${event}`);
  if (!listEl) return;
  const li = document.createElement('li');
  const time = document.createElement('time');
  time.textContent = `${clock(d)}:${pad(d.getSeconds())}`;
  li.append(time, document.createTextNode(event));
  listEl.prepend(li);
  while (listEl.children.length > MAX_LINES) {
    listEl.lastElementChild?.remove();
  }
}
