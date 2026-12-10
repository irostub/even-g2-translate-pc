import './style.css';
import { clock, debug, initDebug } from './debug';
import { Connection, type ConnState, type IncomingMessage } from './connection';
import { connectBridge, GlassesUi } from './glasses';
import { claimToken, DEFAULT_SERVER, loadSettings, saveSettings, type Settings } from './settings';

const STATE_LABEL: Record<ConnState, string> = {
  idle: '설정 필요',
  connecting: '연결 중',
  connected: '연결됨',
  reconnecting: '재연결 중',
};

// 안경 본문에 한 번에 넣는 글자 수 한계. 넘으면 앞부분만 + "…" (쪽 넘김은 2단계)
const MAX_BODY_CHARS = 500;

function clip(text: string): string {
  const chars = Array.from(text);
  return chars.length > MAX_BODY_CHARS ? `${chars.slice(0, MAX_BODY_CHARS).join('')}…` : text;
}

function hhmm(at: string): string {
  const d = new Date(at);
  return Number.isNaN(d.getTime()) ? clock() : clock(d);
}

/** 상태 줄: `EN→KO · 12:03 · 1.8s`, 한국어 원문은 `KO · 12:03`, 오류는 `번역 오류 · 12:03` */
function headerOf(msg: IncomingMessage): string {
  switch (msg.kind) {
    case 'translation': {
      const lang = msg.sourceLang.toUpperCase();
      if (!lang || lang === 'KO') return `KO · ${hhmm(msg.at)}`;
      const sec = msg.ms === null ? '' : ` · ${(msg.ms / 1000).toFixed(1)}s`;
      return `${lang}→KO · ${hhmm(msg.at)}${sec}`;
    }
    case 'error':
      return `번역 오류 · ${hhmm(msg.at)}`;
    default:
      return '';
  }
}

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
  const codeInput = byId<HTMLInputElement>('code');
  const pairButton = byId<HTMLButtonElement>('pair');
  const pairResult = byId('pair-result');
  const tokenToggle = byId<HTMLButtonElement>('token-toggle');

  const bridge = await connectBridge();
  glassesEl.textContent = bridge ? '브리지 연결됨' : '브리지 없음(폰 화면만 동작)';
  debug(bridge ? '브리지 연결됨' : '브리지 없음: 폰 화면만 동작');

  let settings: Settings = await loadSettings(bridge);
  serverInput.value = settings.server || DEFAULT_SERVER;
  tokenInput.value = settings.token;

  let glasses: GlassesUi | null = null;
  let lastReceived = '';
  let header = ''; // 마지막으로 표시한 번역/오류의 상태 줄. 비면 연결 상태를 보여 준다
  let state: ConnState = 'idle';
  let shownAt = Number.NEGATIVE_INFINITY; // 화면에 표시된 글의 at(ms)

  const statusLine = (): string =>
    state === 'connected' && header ? header : `${STATE_LABEL[state]} · ${lastReceived || clock()}`;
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
      if (msg.kind !== 'error' && !Number.isNaN(at)) {
        if (at <= shownAt) {
          debug(`더 오래된 글이라 본문 유지 kind=${msg.kind}`);
          refreshStatus();
          return;
        }
        shownAt = at;
      }
      header = headerOf(msg);
      glasses?.setBody(clip(msg.text));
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

  tokenToggle.addEventListener('click', () => {
    const hidden = tokenInput.type === 'password';
    tokenInput.type = hidden ? 'text' : 'password';
    tokenToggle.textContent = hidden ? '숨기기' : '보기';
  });

  codeInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      pairButton.click();
    }
  });

  pairButton.addEventListener('click', () => {
    const code = codeInput.value.trim();
    if (!/^\d{6}$/.test(code)) {
      pairResult.textContent = '숫자 6자리를 입력하세요';
      return;
    }
    const server = serverInput.value.trim();
    if (!server) {
      pairResult.textContent = '서버 주소를 입력하세요';
      return;
    }
    pairButton.disabled = true;
    pairResult.textContent = '연결 중';
    claimToken(server, code)
      .then(async (result) => {
        if (result.ok) {
          settings = { server, token: result.token };
          tokenInput.value = result.token;
          await saveSettings(bridge, settings);
          codeInput.value = '';
          pairResult.textContent = '연결되었습니다';
          debug('연결 코드로 토큰 저장');
          conn.start();
        } else {
          pairResult.textContent = result.message;
          debug(`연결 코드 실패: ${result.message}`);
        }
      })
      .catch(() => {
        pairResult.textContent = '저장 실패';
        debug('연결 코드 처리 오류');
      })
      .finally(() => {
        pairButton.disabled = false;
      });
  });

  conn.start();
  refreshStatus();
}

main().catch((e: unknown) => {
  debug(`시작 오류: ${e instanceof Error ? e.name : 'unknown'}`);
});
