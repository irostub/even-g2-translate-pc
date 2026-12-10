import type { EvenAppBridge } from '@evenrealities/even_hub_sdk';

export interface Settings {
  server: string;
  token: string;
}

export const DEFAULT_SERVER = 'https://g2t.nirobase.me';

const KEY_SERVER = 'g2t.server';
const KEY_TOKEN = 'g2t.token';

// 브리지가 있으면 앱 쪽 저장소, 없으면 브라우저 localStorage
export async function loadSettings(bridge: EvenAppBridge | null): Promise<Settings> {
  let server = '';
  let token = '';
  try {
    if (bridge) {
      server = (await bridge.getLocalStorage(KEY_SERVER)) ?? '';
      token = (await bridge.getLocalStorage(KEY_TOKEN)) ?? '';
    } else {
      server = window.localStorage.getItem(KEY_SERVER) ?? '';
      token = window.localStorage.getItem(KEY_TOKEN) ?? '';
    }
  } catch {
    // 저장소를 못 읽으면 기본값으로 시작한다
  }
  return { server: server || DEFAULT_SERVER, token };
}

export async function saveSettings(bridge: EvenAppBridge | null, s: Settings): Promise<void> {
  if (bridge) {
    await bridge.setLocalStorage(KEY_SERVER, s.server);
    await bridge.setLocalStorage(KEY_TOKEN, s.token);
  } else {
    window.localStorage.setItem(KEY_SERVER, s.server);
    window.localStorage.setItem(KEY_TOKEN, s.token);
  }
}

export type ClaimResult = { ok: true; token: string } | { ok: false; message: string };

/** 연결 코드를 서버에 내고 안경 토큰을 받는다. 토큰·코드는 기록하지 않는다. */
export async function claimToken(server: string, code: string): Promise<ClaimResult> {
  const base = server.trim().replace(/\/+$/, '');
  if (!/^https:\/\//i.test(base) && !/^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/i.test(base)) {
    return { ok: false, message: '서버 주소는 https:// 로 시작해야 합니다' };
  }
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 10_000);
  try {
    const res = await fetch(`${base}/api/pair/claim`, {
      method: 'POST',
      signal: ctrl.signal,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ code }),
    });
    if (res.ok) {
      const body = (await res.json()) as { glassesToken?: unknown };
      if (typeof body.glassesToken === 'string' && body.glassesToken) {
        return { ok: true, token: body.glassesToken };
      }
      return { ok: false, message: '서버 응답이 올바르지 않습니다' };
    }
    if (res.status === 400) return { ok: false, message: '코드가 틀렸거나 만료되었습니다' };
    if (res.status === 429) return { ok: false, message: '시도가 너무 많습니다. 잠시 뒤 다시 해 보세요' };
    if (res.status === 503) return { ok: false, message: '서버에 안경 토큰이 설정되지 않았습니다' };
    return { ok: false, message: `연결 실패(HTTP ${res.status})` };
  } catch {
    return { ok: false, message: '서버에 연결할 수 없습니다' };
  } finally {
    clearTimeout(timer);
  }
}
