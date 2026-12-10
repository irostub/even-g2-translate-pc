import './style.css';
import { clock, debug, initDebug } from './debug';
import { Connection, type ConnState } from './connection';
import { connectBridge, GlassesUi } from './glasses';
import { DEFAULT_SERVER, loadSettings, saveSettings, type Settings } from './settings';

const STATE_LABEL: Record<ConnState, string> = {
  idle: '설정 필요',
  connecting: '연결 중',
  connected: '연결됨',
  reconnecting: '재연결 중',
};

function byId<T extends HTMLElement>(id: string): T {
  const el = document.getElementById(id);
  if (!el) throw new Error(`#${id} 없음`);
  return el as T;
}

async function main(): Promise<void> {
  initDebug(byId<HTMLOListElement>('debug'));
  const stateEl = byId('conn-state');
  const glassesEl = byId('glasses-state');
  const serverInput = byId<HTMLInputElement>('server');
  const tokenInput = byId<HTMLInputElement>('token');
  const savedEl = byId('saved');

  const bridge = await connectBridge();
  glassesEl.textContent = bridge ? '브리지 연결됨' : '브리지 없음(폰 화면만 동작)';
  debug(bridge ? '브리지 연결됨' : '브리지 없음: 폰 화면만 동작');

  let settings: Settings = await loadSettings(bridge);
  serverInput.value = settings.server || DEFAULT_SERVER;
  tokenInput.value = settings.token;

  let glasses: GlassesUi | null = null;
  let lastReceived = '';
  let state: ConnState = 'idle';
  let shownAt = Number.NEGATIVE_INFINITY; // 화면에 표시된 글의 at(ms)

  const statusLine = (): string => `${STATE_LABEL[state]} · ${lastReceived || clock()}`;
  const refreshStatus = (): void => {
    stateEl.textContent = STATE_LABEL[state];
    glasses?.setStatus(statusLine());
  };

  const conn = new Connection({
    getSettings: () => settings,
    onState: (s) => {
      if (s !== state) debug(`연결 상태: ${STATE_LABEL[s]}`);
      state = s;
      refreshStatus();
    },
    onMessage: (msg) => {
      lastReceived = clock();
      // catchUp 이 늦게 도착해도 더 최근 글을 덮어쓰지 않는다
      const at = Date.parse(msg.at);
      if (!Number.isNaN(at)) {
        if (at <= shownAt) {
          debug(`더 오래된 글이라 본문 유지 id=${msg.id}`);
          refreshStatus();
          return;
        }
        shownAt = at;
      }
      glasses?.setBody(msg.text);
      refreshStatus();
    },
  });

  if (bridge) {
    glasses = new GlassesUi(bridge);
    await glasses.init({ onForegroundEnter: () => conn.wake('FOREGROUND_ENTER') }, statusLine());
  }

  document.addEventListener('visibilitychange', () => {
    debug(`visibilitychange: ${document.visibilityState}`);
    if (document.visibilityState === 'visible') conn.wake('visibility 복귀');
  });

  byId<HTMLFormElement>('settings').addEventListener('submit', (e) => {
    e.preventDefault();
    settings = { server: serverInput.value.trim(), token: tokenInput.value.trim() };
    savedEl.textContent = '저장 중';
    saveSettings(bridge, settings)
      .then(() => {
        savedEl.textContent = '저장됨';
        debug('설정 저장');
        conn.start();
      })
      .catch(() => {
        savedEl.textContent = '저장 실패';
        debug('설정 저장 실패');
      });
  });

  conn.start();
  refreshStatus();
}

main().catch((e: unknown) => {
  debug(`시작 오류: ${e instanceof Error ? e.name : 'unknown'}`);
});
