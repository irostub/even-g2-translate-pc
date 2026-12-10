# even-g2-translate-pc — SPEC (2026-12-10 사용자 승인)

작성 2026-12-10, 같은 날 수정(번역 엔진 → 홈서버 로컬 LLM).
저장소: `even-g2-translate-pc`(공개, 사용자가 만든다. 아직 없음). 비밀값은 서버 `.env`에만 두고 저장소에 넣지 않는다.

## 목표
- PC 화면에서 **마우스로 드래그해 선택한 글자**를 단축키 한 번으로 번역해 **Even Realities G2 안경**에 띄운다.
- 번역 방향: 영어·일본어·중국어 → 한국어(원문 언어 자동 감지). 나중에 언어를 늘릴 수 있게 만든다.
- 혼자 쓰는 개인 도구. 민감한 글이 있을 수 있으므로 **원문을 외부 번역 회사로 보내지 않는다.**

## 결정된 것 (사용자, 2026-12-10)
- 읽는 방식: **A(선택한 글자)** 먼저. **B(화면 영역 캡처 → OCR)**는 나중에 추가하고 트레이에서 고른다.
- PC: **트레이 상주 프로그램**. **Windows 먼저**, 잘 되면 Mac 추가.
- 폰: **iPhone**. G2에서 한글 표시는 된다(사용자 확인). R1 링은 배송 중.
- 번역: **홈서버의 LM Studio**(로컬 LLM). GPU 메모리 12GB 기준으로 모델을 고른다. 클라우드 번역은 쓰지 않는다.
- 통신: 일반 HTTPS(Cloudflare 경유). 따로 끝단 암호화는 하지 않는다.
- 서브도메인 **`g2t.nirobase.me`**, 단축키 기본값 **`Ctrl+Shift+Space`**(바꿀 수 있음).

## 구조
```
[PC 트레이 앱]  드래그 → Ctrl+Shift+Space → 선택 글자 복사(클립보드 원래 내용 복원)
      │ HTTPS POST /api/translate  (PC 토큰)
      ▼
[중계 서버 컨테이너, 홈서버]  → LM Studio(같은 서버, OpenAI 호환 API) 번역
      │                        → 최근 결과 보관(메모리) → 푸시
      │ WebSocket /ws  (안경 토큰)   + GET /api/latest (다시 깨어날 때)
      ▼
[G2 플러그인, iPhone Even 앱 안 WebView]  번역문 표시
```
- PC 앱은 복사해서 보내기만 한다. Windows·Mac 앱이 같은 서버를 쓴다.
- 플러그인은 등록한 HTTPS 도메인에만 접속할 수 있고 서버가 CORS를 허용해야 한다(Even Hub 문서). 그래서 중계는 공개 HTTPS 서브도메인에 둔다.

## 구성 요소

### 1) 중계 서버 `backend/` (Spring Boot, STANDARDS 그대로)
| 메서드 | 경로 | 인증 | 설명 |
|---|---|---|---|
| POST | `/api/translate` | PC 토큰 | `{text}` → `{id, sourceLang, original, translated, model, ms, at}`. 원문 최대 5,000자 |
| GET | `/api/latest?limit=` | 안경 토큰 | 최근 결과 최대 20개(플러그인이 다시 깨어날 때) |
| WS | `/ws` | 안경 토큰(첫 메시지) | 새 결과 푸시. 2단계에서 번역 중인 글을 흘려 보내기(스트리밍) |
| GET | `/api/status` | PC 토큰 | LM Studio 연결 상태·모델 이름(트레이 표시용) |
| GET | `/actuator/health` | 없음 | 배포 템플릿. LM Studio가 꺼져도 healthy(컨테이너 재시작 반복 방지) |
- 토큰: 서버 `.env`의 `G2T_PC_TOKEN`, `G2T_GLASSES_TOKEN`(긴 무작위 값). 계정·로그인 없음.
- 번역: LM Studio의 OpenAI 호환 API `POST {LLM_BASE_URL}/v1/chat/completions`. 시스템 프롬프트로 "원문 언어 감지 + 한국어 번역만 출력"을 지시하고, 응답을 `{sourceLang, translated}` JSON으로 받는다(구조화 출력, 안 되면 첫 줄 언어 코드 규칙).
  - 한국어 원문이면 번역하지 않고 "이미 한국어"로 표시.
  - 시간 제한 30초. LM Studio가 꺼져 있으면 503 + "번역 서버 꺼짐"(트레이·안경 모두 표시).
  - 모델은 서버 설정 `LLM_MODEL`. 후보(12GB, 4비트): **Qwen3 14B**, **Gemma 3 12B**. 1단계에서 둘 다 재 보고 정한다.
- **저장하지 않는다**: 원문·번역문은 메모리에 최근 20개만, 30분 뒤 지움. DB 없음. **로그에 원문·번역문을 남기지 않는다**(길이·언어·모델·소요 시간만).
- 요청 제한: PC 토큰당 분당 30회. 번역은 한 번에 하나씩(그래픽카드 하나), 대기 최대 3개.

### 2) G2 플러그인 `plugin/` (Vite + TypeScript + `@evenrealities/even_hub_sdk`)
- 화면(576×288, 초록 16단계, 글꼴 고정):
  - 맨 위 한 줄: `EN→KO · 12:03 · 1.8s` 같은 상태 줄
  - 본문: 번역문. 길면 쪽으로 나누고 위·아래 스와이프로 넘김
  - 탭: 원문 보기 ↔ 번역 보기 / 길게 누르기: 최근 기록(최대 20개)
  - 루트 화면 더블탭: 시스템 종료(Even Hub 규칙)
- 연결: WebSocket 유지, 끊기면 다시 연결. 다시 깨어나면 `/api/latest`로 놓친 결과를 받음.
- 설정(서버 주소·안경 토큰)은 처음 한 번 입력해 `localStorage`에 저장.
- 배포: `.ehpk`를 개발자 포털에 올리고 **베타(테스터 = 본인)**로만 쓴다.
- 플러그인 표시 이름에는 "Even"을 넣지 않는다(스토어 규칙). 예: "G2 번역".

### 3) PC 트레이 앱 `agent/` (Tauri 2, Rust + 작은 웹 설정 창)
- 이유: Windows·Mac 한 코드로 트레이·전역 단축키·클립보드, 설치 파일 수 MB. B(OCR)는 OS 기능(Windows OCR, macOS Vision)을 플랫폼별로 붙인다.
- 동작(A): `Ctrl+Shift+Space` → 클립보드 백업 → `Ctrl+C` 입력 → 새 글자 읽기 → 클립보드 복원 → 서버로 전송 → 트레이 알림(실패 때만, 설정으로 성공도).
- 트레이 메뉴: 상태(LM Studio 연결·모델), 단축키 변경, 서버 주소·PC 토큰 설정, 시작 시 자동 실행, 종료.
- 토큰은 OS 자격 증명 저장소(Windows 자격 증명 관리자, macOS 키체인)에 저장.
- 빌드: GitHub Actions `windows-latest`에서 설치 파일(.msi) 생성 → 사용자가 내려받아 설치. **Mac mini에서는 Windows 앱을 실행해 볼 수 없으므로 Windows 동작 확인은 사용자가 한다.**
- 코드 서명 없음(개인용). Windows SmartScreen 경고가 뜰 수 있다.

## 하지 않을 것 (1차)
- 클라우드 번역(Google·Azure·DeepL·Claude·Gemini). 엔진은 OpenAI 호환 주소 하나라 나중에 붙이려면 설정만 추가하면 된다.
- 끝단 암호화(사용자 결정: HTTPS로 충분)
- 계정·다중 사용자, 번역 기록 영구 저장, 스토어 공개
- B(OCR)와 Mac 앱(뒤 단계)

## 홈서버 준비 (운영자가 직접 한다)
1. LM Studio 설치, 모델 내려받기(Qwen3 14B·Gemma 3 12B, 4비트).
2. 서버 모드 켜기(`lms server start`, 포트 1234). 로그인 시 자동 실행 + 모델 자동 로드 + **모델 내리지 않기**(첫 번역 지연 방지).
3. 컨테이너에서 접속 허용: LM Studio "로컬 네트워크에서 서비스" 켜기 → 1234 포트는 **방화벽에서 Docker 내부망만 허용**(공유기·외부에서는 막기). 정확한 명령은 1단계 때 정리.
4. 서버 compose에 `extra_hosts: ["host.docker.internal:host-gateway"]`(컨테이너 → 호스트 LM Studio). 배포 템플릿이 만드는 compose에 이게 없으면 따로 추가한다.

## 단계 계획
| 단계 | 내용 | 확인 |
|---|---|---|
| 0 (하루 안) | **실기기 확인용 최소 구성**: 중계 서버(고정 문장 보내기 API + WS) + 플러그인(받은 글 표시). 베타로 설치 | iPhone에서 ① 한글·일본어·중국어 표시 ② **폰 잠금 상태에서 새 글이 뜨는지** ③ 잠금 해제 뒤 복구 |
| 1 | LM Studio 번역 + Windows 트레이 앱 A | 사용자 PC에서 드래그 → 안경 표시까지 시간(목표 3초 이내), 모델 두 개 비교 |
| 2 | 흘려 보내기(번역되는 대로 표시), 쪽 넘김, 원문 보기, 최근 기록, 링 입력 | 미리보기·실기기 |
| 3 | B: 화면 영역 캡처 → Windows OCR → 번역. 트레이에서 A/B 선택 | 사용자 PC |
| 4 | Mac 트레이 앱(A, B는 Vision) | 사용자 Mac |
| 5(선택) | 스토어 공개 준비 | 심사 |

- 0단계 결과에 따라: 잠금 상태에서 WebSocket이 끊기면 "잠금 해제 때 바로 따라잡기"로 운영하고, 다른 방법을 조사한다.

## 배포
- `deploy/service.yaml`: `name: even-g2-translate-pc`, `subdomain: g2t`, `port: 8080`, `health.path: /actuator/health`, `database: false`, `access: false`(플러그인이 Cloudflare Access 로그인을 할 수 없음, 토큰 인증), `env`: `G2T_PC_TOKEN`, `G2T_GLASSES_TOKEN`, `LLM_BASE_URL`(예: `http://host.docker.internal:1234`), `LLM_MODEL`. 값은 서버 `.env`에 사용자가 넣는다. **API 키 없음.**
- 저장소 구조: STANDARDS에서 `frontend/` 대신 `plugin/`(G2 앱), `agent/`(PC 앱) 추가. 이미지에는 `backend/`만 들어간다. CI: 백엔드 테스트 + 플러그인 빌드 + 에이전트는 별도 워크플로(Windows 빌드, 태그를 달 때만).

## 테스트
- 백엔드: 토큰 없는/틀린 요청 401, 길이 제한, 한국어 원문 처리, LM Studio 꺼짐 503, 시간 초과, 최근 20개·30분 만료, WS 푸시, **로그에 원문이 남지 않는지**. LM Studio는 가짜 OpenAI 호환 서버로 대체.
- 플러그인: 쪽 나누기 단위 테스트, 시뮬레이터 스크린샷.
- 에이전트: 클립보드 백업·복원 로직 단위 테스트. 실제 단축키·복사 동작은 사용자 PC에서 확인.

## 사용자가 해 줄 것
- 저장소 `even-g2-translate-pc` 만들기(공개, README 초기화)
- 홈서버 LM Studio 준비(위 "홈서버 준비")
- Even 개발자 포털 로그인(폰 앱과 같은 계정) → 베타 테스터에 본인 추가
- Windows PC에서 설치 파일 실행·확인
