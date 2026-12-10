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
