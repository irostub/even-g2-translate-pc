# 0단계 설계 메모 (저장소 생성 후 옮긴다)

확인한 패키지: `@evenrealities/even_hub_sdk` 0.0.16(Even App 2.2.10 이상), `@evenrealities/evenhub-cli` 0.3.1.

## SDK에서 확인한 것
- `waitForEvenAppBridge()` → bridge. 안경 UI는 `createStartUpPageContainer`를 먼저 불러야 한다.
- 페이지: 컨테이너 1~12개, text 최대 8, image 최대 4. `isEventCapture: 1`은 정확히 하나.
- 글 갱신: `textContainerUpgrade({containerID, containerName, content, textColor?})`. 밝기 0~4.
- 이벤트: `onEvenHubEvent` → `sysEvent.eventType`
  - `CLICK(0)`, `SCROLL_TOP(1)`, `SCROLL_BOTTOM(2)`, `DOUBLE_CLICK(3)`
  - `FOREGROUND_ENTER(4)`, `FOREGROUND_EXIT(5)`, `ABNORMAL_EXIT(6)`
  - `LONG_PRESS(9)`, `LONG_PRESS_RELEASE(10)`
  - `eventSource`로 오른쪽 안경다리·링·왼쪽 안경다리 구분
- 종료: `shutDownPageContainer(0)`. 저장: `bridge.setLocalStorage/getLocalStorage`(앱 쪽 저장소).
- 0.0.10 변경 기록에 "WebView background keep-alive 강화"가 있다. 잠금 상태 동작은 실기기로 확인해야 한다.

## app.json (CLI 0.3.1 검증 규칙)
```json
{
  "package_id": "me.nirobase.g2translate",
  "edition": "202601",
  "name": "G2 번역",
  "version": "0.1.0",
  "min_sdk_version": "0.0.16",
  "entrypoint": "index.html",
  "permissions": [
    {"name": "network", "desc": "PC에서 보낸 번역문을 중계 서버에서 받기 위해 사용합니다.", "whitelist": ["https://g2t.nirobase.me"]}
  ],
  "supported_languages": ["ko", "en"]
}
```
- package_id 규칙: `^[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+$`. 하이픈은 안 된다.
- name은 20자 이하.
- 포장: `evenhub pack app.json ./dist -o g2-translate.ehpk`
- 올리기(포털 또는 CLI, 로그인 필요):
  - `create` / `upload`
  - `testers add <메일>`
  - `promote <버전> --to beta`
- 아이콘: 24×24 PNG. 픽셀은 투명이나 `#F4F4F4`만 되고, 2×2 블록 단위로 그린다.

## 0단계 범위
- backend
  - `POST /api/messages {text}`(PC 토큰) → 메모리 최근 20개·30분 → WS 푸시
  - `GET /api/latest`(안경 토큰)
  - `WS /ws`(첫 메시지로 안경 토큰)
  - 안경 쪽 **받음 확인(ack)** 시각 기록 → 잠금 상태에서 전달됐는지 서버 로그(길이·시각만)로 판단
  - CORS 허용(쿠키 없음, 토큰 헤더)
  - DB 없음
- plugin
  - 상태 줄과 본문 텍스트 컨테이너
  - WS 연결과 재연결, 깨어날 때 `/api/latest`
  - 폰 화면에 설정(서버 주소·토큰)과 **디버그 기록**(수신 시각, FOREGROUND/visibility 이벤트)
- 확인 절차: PC에서 curl로 한·일·중 고정 문장 전송 → 폰 잠금 → 다시 전송 → 안경 표시와 ack 시각 비교
