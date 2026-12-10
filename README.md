# even-g2-translate-pc

PC 화면에서 드래그해 고른 글자를 단축키 한 번으로 번역해 Even Realities G2 안경에 띄우는 개인 도구입니다. 이 저장소에는 중계 서버(`backend/`, Spring Boot)와 안경 플러그인(`plugin/`, Vite + TypeScript)이 있습니다. 0단계는 PC가 보낸 글을 WebSocket으로 안경에 전달하는 최소 구성이고, 1단계(백엔드 + 플러그인)는 서버가 LM Studio로 한국어 번역을 해서 안경에 보냅니다. 기획은 [docs/SPEC.md](docs/SPEC.md), 설계는 [docs/STAGE0.md](docs/STAGE0.md), [docs/STAGE1.md](docs/STAGE1.md)를 보세요.

PC 트레이 앱(`agent/`, Tauri 2)은 단축키로 선택한 글자를 서버에 보냅니다. 설치와 사용법은 [agent/README.md](agent/README.md)를 보세요.

## 로컬 실행
JDK 25가 필요합니다.

```bash
# 서버(가짜 토큰 preview-pc / preview-glasses)
cd backend
./gradlew bootRun --args='--spring.profiles.active=preview'

# 플러그인(브라우저에서는 폰 화면만 동작)
cd plugin
npm ci
npm run dev
```

플러그인 포장: `npm run build && npm run pack` (`g2-translate.ehpk` 생성).

## 환경변수 (서버)
| 이름 | 설명 |
|---|---|
| `G2T_PC_TOKEN` | PC가 글을 보낼 때 쓰는 토큰. 비어 있으면 `POST /api/messages`는 항상 거부 |
| `G2T_GLASSES_TOKEN` | 안경이 글을 받을 때 쓰는 토큰. 비어 있으면 `GET /api/latest`와 `/ws`는 항상 거부 |
| `LLM_BASE_URL` | 번역에 쓰는 LM Studio 주소(예 `http://host.docker.internal:1234`). 비어 있으면 번역은 503 |
| `LLM_MODEL` | LM Studio에 로드한 모델 이름 |
| `LLM_API_KEY` | LM Studio API 토큰(인증을 켰을 때만) |
| `G2T_ALLOWED_ORIGINS` | CORS·WebSocket 허용 origin(쉼표 구분). 기본 `*` |

## 0단계 확인 방법
1. 서버를 띄우고(위 preview 프로필이면 토큰은 `preview-pc` / `preview-glasses`), 플러그인 폰 화면에 서버 주소와 안경 토큰을 저장합니다.
2. PC에서 글을 보냅니다. 토큰은 환경변수로 둡니다.
   ```bash
   export G2T_PC_TOKEN=...   # PC 토큰
   curl -sS -X POST "$G2T_SERVER/api/messages" \
     -H "Authorization: Bearer $G2T_PC_TOKEN" \
     -H 'Content-Type: application/json' \
     -d '{"text":"こんにちは。你好。Hello."}'
   # 201 {"id":"...","at":"...","delivered":1}
   ```
3. 폰을 잠그고 다시 보냅니다. 서버 로그의 `ack id=... latencyMs=...`와 폰 화면의 디버그 기록, 안경 표시를 비교합니다. 글 내용은 로그에 남지 않습니다(id와 지연만).
4. 잠금을 풀었을 때 `FOREGROUND_ENTER` 기록과 `/api/latest`로 마지막 글을 따라잡는지 봅니다.

## 1단계 사용법 (번역)
1. 서버에 `LLM_BASE_URL`, `LLM_MODEL`을 설정하고 LM Studio를 켭니다([docs/STAGE1.md](docs/STAGE1.md)의 운영자 준비).
2. 폰 연결: PC에서 연결 코드를 만들고, 플러그인 설정 화면에 서버 주소와 코드를 입력해 [연결]을 누릅니다.
   ```bash
   curl -sS -X POST "$G2T_SERVER/api/pair/start" -H "Authorization: Bearer $G2T_PC_TOKEN"
   # {"code":"123456","expiresAt":"..."}  5분 안에, 한 번만
   ```
3. 번역 요청(트레이 앱이 하는 일):
   ```bash
   curl -sS -X POST "$G2T_SERVER/api/translate" \
     -H "Authorization: Bearer $G2T_PC_TOKEN" -H 'Content-Type: application/json' \
     -d '{"text":"Hello, world."}'
   ```
   안경 첫 줄에 `EN→KO · 12:03 · 1.8s`, 본문에 번역문이 뜹니다. 상태는 `GET /api/status`로 봅니다.
