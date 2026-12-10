import { debug } from './debug';

/** 0단계 글. */
export interface PlainMessage {
  kind: 'message';
  id: string;
  text: string;
  at: string;
}

/** 번역 결과. text 는 번역문. */
export interface TranslationMessage {
  kind: 'translation';
  id: string;
  sourceLang: string;
  text: string;
  ms: number | null;
  at: string;
}

/** 번역 실패 알림(id 없음, 보관되지 않음). */
export interface ErrorMessage {
  kind: 'error';
  code: string;
  text: string;
  at: string;
}

export type IncomingMessage = PlainMessage | TranslationMessage | ErrorMessage;

export type ConnState = 'idle' | 'connecting' | 'connected' | 'reconnecting';

export interface ConnectionOptions {
  getSettings(): { server: string; token: string };
  onMessage(msg: IncomingMessage): void;
  onState(state: ConnState): void;
}

const BACKOFF_MIN_MS = 1000;
const BACKOFF_MAX_MS = 30000;
const MAX_SEEN = 200;
// 서버 ping(30초)이 이보다 오래 안 오면 연결이 죽은 것으로 본다
const STALE_MS = 60000;

export function toWsUrl(server: string): string {
  const base = server.trim().replace(/\/+$/, '');
  return `${base.replace(/^http/i, 'ws')}/ws`;
}

export class Connection {
  private ws: WebSocket | null = null;
  private state: ConnState = 'idle';
  private attempt = 0;
  private timer: number | null = null;
  private generation = 0;
  private lastFrameAt = 0;
  private readonly seen: string[] = [];

  constructor(private readonly opts: ConnectionOptions) {}

  /** 설정이 바뀌었거나 처음 시작할 때. 기존 연결은 닫는다. */
  start(): void {
    this.stop();
    const { server, token } = this.opts.getSettings();
    if (!server || !token) {
      this.setState('idle');
      return;
    }
    this.attempt = 0;
    this.open('connecting');
  }

  stop(): void {
    this.generation++;
    if (this.timer !== null) {
      window.clearTimeout(this.timer);
      this.timer = null;
    }
    if (this.ws) {
      this.ws.onclose = null;
      this.ws.close();
      this.ws = null;
    }
    this.setState('idle');
  }

  /** 앞으로 돌아왔을 때: 연결이 죽었으면 바로 다시 붙고, 아니면 마지막 글만 확인한다. */
  wake(reason: string): void {
    const { server, token } = this.opts.getSettings();
    if (!server || !token) return;
    const stale = Date.now() - this.lastFrameAt > STALE_MS;
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN || stale) {
      if (this.state !== 'connecting') {
        debug(`${reason}: ${stale ? '프레임이 60초 넘게 없어' : '연결이 없어'} 즉시 재연결`);
        if (this.timer !== null) {
          window.clearTimeout(this.timer);
          this.timer = null;
        }
        this.attempt = 0;
        this.open('reconnecting');
      }
      return;
    }
    void this.catchUp(reason);
  }

  private setState(s: ConnState): void {
    this.state = s;
    this.opts.onState(s);
  }

  private open(label: ConnState): void {
    const { server, token } = this.opts.getSettings();
    const gen = ++this.generation;
    if (this.ws) {
      this.ws.onclose = null;
      this.ws.close();
    }
    this.setState(label);
    let ws: WebSocket;
    try {
      ws = new WebSocket(toWsUrl(server));
    } catch {
      debug('WS 주소가 올바르지 않음');
      this.scheduleReconnect(gen);
      return;
    }
    this.ws = ws;
    this.lastFrameAt = Date.now();
    ws.onopen = () => {
      if (gen !== this.generation) return;
      debug('WS 연결됨(인증 보냄)');
      ws.send(JSON.stringify({ type: 'auth', token }));
    };
    ws.onmessage = (ev: MessageEvent) => {
      if (gen !== this.generation) return;
      this.onFrame(ws, ev.data);
    };
    ws.onclose = (ev: CloseEvent) => {
      if (gen !== this.generation) return;
      debug(`WS 끊김(code ${ev.code})`);
      this.ws = null;
      this.scheduleReconnect(gen);
    };
    ws.onerror = () => {
      // 상세 원인은 브라우저가 주지 않는다. 끊김은 onclose 에서 처리한다.
    };
  }

  private scheduleReconnect(gen: number): void {
    if (gen !== this.generation) return;
    this.setState('reconnecting');
    const delay = Math.min(BACKOFF_MAX_MS, BACKOFF_MIN_MS * 2 ** this.attempt);
    this.attempt++;
    debug(`${Math.round(delay / 1000)}초 뒤 재연결`);
    this.timer = window.setTimeout(() => {
      this.timer = null;
      if (gen !== this.generation) return;
      this.open('reconnecting');
    }, delay);
  }

  private onFrame(ws: WebSocket, data: unknown): void {
    this.lastFrameAt = Date.now();
    if (typeof data !== 'string') return;
    let m: Record<string, unknown>;
    try {
      m = JSON.parse(data) as Record<string, unknown>;
    } catch {
      return;
    }
    switch (m.type) {
      case 'ready':
        this.attempt = 0;
        this.setState('connected');
        debug('WS 인증 완료(ready)');
        void this.catchUp('재연결');
        break;
      case 'ping':
        ws.send(JSON.stringify({ type: 'pong' }));
        break;
      case 'message':
      case 'translation': {
        const msg = parseMessage(m);
        if (!msg || msg.kind === 'error') return;
        const fresh = this.accept(msg, 'ws');
        // 이미 본 글이어도 서버는 ack 를 기다릴 수 있으니 보낸다
        ws.send(JSON.stringify({ type: 'ack', id: msg.id }));
        if (fresh) debug(`ack 보냄 id=${msg.id}`);
        break;
      }
      case 'error': {
        const msg = parseMessage(m);
        if (msg?.kind === 'error') {
          debug(`오류 수신 code=${msg.code}`);
          this.opts.onMessage(msg);
        }
        break;
      }
      default:
        break;
    }
  }

  private accept(msg: PlainMessage | TranslationMessage, via: string): boolean {
    if (this.seen.includes(msg.id)) return false;
    this.seen.push(msg.id);
    if (this.seen.length > MAX_SEEN) this.seen.shift();
    debug(`수신(${via}) ${msg.kind} id=${msg.id} 길이=${msg.text.length}`);
    this.opts.onMessage(msg);
    return true;
  }

  /** 마지막 글 하나를 가져와 아직 안 본 것이면 표시한다. */
  async catchUp(reason: string): Promise<void> {
    const { server, token } = this.opts.getSettings();
    if (!server || !token) return;
    try {
      const res = await fetch(`${server.trim().replace(/\/+$/, '')}/api/latest?limit=1`, {
        headers: { Authorization: `Bearer ${token}` },
      });
      if (!res.ok) {
        debug(`latest 실패(${reason}) HTTP ${res.status}`);
        return;
      }
      const list = (await res.json()) as unknown;
      const parsed = Array.isArray(list) ? parseMessage(list[0] as Record<string, unknown> | undefined) : null;
      const first = parsed && parsed.kind !== 'error' ? parsed : null;
      if (first && !this.seen.includes(first.id)) {
        this.accept(first, `latest/${reason}`);
      } else {
        debug(`latest 확인(${reason}): 새 글 없음`);
      }
    } catch (e) {
      debug(`latest 오류(${reason}): ${e instanceof Error ? e.name : 'unknown'}`);
    }
  }
}

/**
 * WS 프레임과 /api/latest 항목이 같은 모양이다. type 이 translation 이면 sourceLang·ms 를 읽고
 * (본문은 text 또는 translated), error 면 code·message, 그 밖(message 나 type 없음)은 0단계 글로 본다.
 */
function parseMessage(m: Record<string, unknown> | undefined): IncomingMessage | null {
  if (!m) return null;
  const at = typeof m.at === 'string' ? m.at : '';
  if (m.type === 'error') {
    if (typeof m.code !== 'string') return null;
    return { kind: 'error', code: m.code, text: typeof m.message === 'string' ? m.message : '', at };
  }
  if (typeof m.id !== 'string') return null;
  if (m.type === 'translation') {
    const body = typeof m.translated === 'string' ? m.translated : m.text;
    if (typeof body !== 'string') return null;
    return {
      kind: 'translation',
      id: m.id,
      sourceLang: typeof m.sourceLang === 'string' ? m.sourceLang : '',
      text: body,
      ms: typeof m.ms === 'number' ? m.ms : null,
      at,
    };
  }
  if (typeof m.text !== 'string') return null;
  return { kind: 'message', id: m.id, text: m.text, at };
}
