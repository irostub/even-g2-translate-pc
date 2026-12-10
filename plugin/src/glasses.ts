import {
  CreateStartUpPageContainer,
  OsEventTypeList,
  StartUpPageCreateResult,
  TextContainerProperty,
  TextContainerUpgrade,
  waitForEvenAppBridge,
  type EvenAppBridge,
  type EvenHubEvent,
} from '@evenrealities/even_hub_sdk';
import { debug } from './debug';

const STATUS = { id: 1, name: 'status' } as const;
const BODY = { id: 2, name: 'body' } as const;

// 화면 576x288. 위 40px 은 상태 줄, 나머지는 본문.
const WIDTH = 576;
const HEIGHT = 288;
const STATUS_HEIGHT = 40;

const BRIDGE_TIMEOUT_MS = 3000;

export async function connectBridge(): Promise<EvenAppBridge | null> {
  const timeout = new Promise<null>((resolve) => setTimeout(() => resolve(null), BRIDGE_TIMEOUT_MS));
  try {
    return await Promise.race([waitForEvenAppBridge(), timeout]);
  } catch {
    return null;
  }
}

export interface GlassesHandlers {
  onForegroundEnter(): void;
}

export class GlassesUi {
  private ready = false;

  constructor(private readonly bridge: EvenAppBridge) {}

  async init(handlers: GlassesHandlers, statusText: string): Promise<void> {
    const page = new CreateStartUpPageContainer({
      containerTotalNum: 2,
      textObject: [
        new TextContainerProperty({
          containerID: STATUS.id,
          containerName: STATUS.name,
          xPosition: 0,
          yPosition: 0,
          width: WIDTH,
          height: STATUS_HEIGHT,
          borderWidth: 0,
          paddingLength: 4,
          isEventCapture: 0,
          content: statusText,
        }),
        new TextContainerProperty({
          containerID: BODY.id,
          containerName: BODY.name,
          xPosition: 0,
          yPosition: STATUS_HEIGHT,
          width: WIDTH,
          height: HEIGHT - STATUS_HEIGHT,
          borderWidth: 0,
          paddingLength: 4,
          isEventCapture: 1,
          content: 'G2 번역 대기 중',
        }),
      ],
    });
    const result = await this.bridge.createStartUpPageContainer(page);
    this.ready = result === StartUpPageCreateResult.success;
    debug(`안경 화면 생성 ${this.ready ? '성공' : `실패(code ${String(result)})`}`);

    this.bridge.onEvenHubEvent((event) => this.handleEvent(event, handlers));
  }

  setStatus(text: string): void {
    void this.upgrade(STATUS.id, STATUS.name, text);
  }

  setBody(text: string): void {
    void this.upgrade(BODY.id, BODY.name, text);
  }

  private async upgrade(containerID: number, containerName: string, content: string): Promise<void> {
    if (!this.ready) return;
    try {
      const ok = await this.bridge.textContainerUpgrade(
        new TextContainerUpgrade({ containerID, containerName, content }),
      );
      if (!ok) debug(`안경 화면 갱신 실패(${containerName})`);
    } catch (e) {
      debug(`안경 화면 갱신 오류(${containerName}): ${e instanceof Error ? e.name : 'unknown'}`);
    }
  }

  private handleEvent(event: EvenHubEvent, handlers: GlassesHandlers): void {
    const type = event.sysEvent?.eventType ?? event.textEvent?.eventType;
    switch (type) {
      case OsEventTypeList.DOUBLE_CLICK_EVENT:
        debug('더블탭: 앱 종료');
        void this.bridge.shutDownPageContainer(0);
        break;
      case OsEventTypeList.FOREGROUND_ENTER_EVENT:
        debug('FOREGROUND_ENTER');
        handlers.onForegroundEnter();
        break;
      case OsEventTypeList.FOREGROUND_EXIT_EVENT:
        debug('FOREGROUND_EXIT');
        break;
      case OsEventTypeList.ABNORMAL_EXIT_EVENT:
        debug('ABNORMAL_EXIT');
        break;
      default:
        break;
    }
  }
}
