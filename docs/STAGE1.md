# 1단계 설계: LM Studio 번역 (백엔드 + 플러그인)

PC 트레이 앱(`agent/`)은 이 문서 범위 밖이다. 여기서는 서버가 글을 번역해 안경에 푸시하고, 폰에서 연결 코드로 토큰을 받는 부분을 다룬다. 0단계 API(`POST /api/messages`, `GET /api/latest`, WS `/ws`)는 그대로 유지한다(실기기 확인용).

## API
모든 오류 응답은 `{"error": "<설명>", "code": "<코드>"}` 모양이다(`code`가 없는 오류도 있다).

### `POST /api/translate` (PC 토큰, `Authorization: Bearer ...`)
- 요청 `{"text": "..."}`, 1~5000자. 공백만 있거나 길면 400.
- 200 `{id, sourceLang, original, translated, model, ms, at}`
- 한국어 원문(아래 판정)은 LLM을 부르지 않고 `translated = original`, `sourceLang = "ko"`, `model = "none"`, `ms = 0`.
- 결과는 메모리에 보관하고(최근 20개, 30분) 연결된 안경에 푸시한다.
- 오류

| 상태 | code | 의미 |
|---|---|---|
| 401 | | 토큰 없음/틀림 |
| 400 | | 빈 글, 5000자 초과 |
| 429 | | PC 토큰 분당 30회 초과 |
| 429 | `busy` | 번역 대기열 가득(실행 1 + 대기 3) |
| 503 | `llm_unavailable` | `LLM_BASE_URL` 미설정 또는 LM Studio 연결 실패("번역 서버 꺼짐") |
| 504 | `llm_timeout` | LLM 응답 시간 초과(기본 30초, `g2t.llm.timeout`) |
| 502 | `llm_bad_response` | LLM이 오류를 돌려줬거나 응답을 해석할 수 없음 |

  503/504/502일 때는 안경에도 `{"type":"error","code","message","at"}`가 푸시된다(보관하지 않음).
- 번역은 한 번에 하나만 실행한다(그래픽카드 하나). 대기는 최대 3개이고 넘으면 429 `busy`.

### `GET /api/status` (PC 토큰)
`{"llm": {"configured", "reachable", "model", "error"}, "glassesConnected": <인증된 WS 연결 수>}`
- `reachable`은 `GET {LLM_BASE_URL}/v1/models`(3초 제한) 결과이며 10초 동안 캐시한다. `model`은 `LLM_MODEL` 값. `error`는 문제가 있을 때만 있다.

### `POST /api/pair/start` (PC 토큰) / `POST /api/pair/claim` (인증 없음)
- `start` → `{"code": "123456", "expiresAt": "..."}`. 6자리 숫자(SecureRandom), 5분 유효, 한 번만 사용, 새로 만들면 이전 코드는 무효. 메모리에만 있다.
- `claim` 요청 `{"code": "123456"}` → 200 `{"glassesToken": "..."}`
  - 코드 없음/만료/틀림은 모두 400 `invalid_code`(구분하지 않는다).
  - 틀린 시도가 코드당 5번이면 그 코드는 무효. 추가로 IP(Cloudflare의 `CF-Connecting-IP`, 없으면 연결 주소)당 분당 10회 → 429.
  - `G2T_GLASSES_TOKEN`이 비어 있으면 503 `pairing_unavailable`.
  - 코드 비교는 상수 시간. 코드와 토큰 값은 로그에 남기지 않는다.

### `GET /api/latest` 응답 항목
항목마다 `type`이 있다. 둘 다 `id`, `text`, `at`을 가진다.
- `type: "message"`: 0단계 글(위 세 필드만).
- `type: "translation"`: `text`는 번역문(0단계 클라이언트 호환), 추가로 `sourceLang`, `original`, `translated`, `model`, `ms`.

### WebSocket `/ws` 푸시
- `{"type":"translation", id, sourceLang, original, translated, model, ms, at}` — 받으면 `{"type":"ack","id"}`를 보낸다(`message`와 같다).
- `{"type":"error", code, message, at}` — ack 없음.
- 기존 `message`, `ready`, `ping`은 그대로.

## 연결 코드 흐름
1. PC(트레이 앱 또는 `curl`)가 `POST /api/pair/start`로 코드를 받아 화면에 보여 준다.
2. 폰의 플러그인 설정 화면에서 서버 주소와 6자리 코드를 입력하고 [연결]을 누른다.
3. 플러그인이 `POST /api/pair/claim`을 부르고 받은 토큰을 저장한 뒤 WebSocket을 다시 연결한다.
4. 토큰을 직접 붙여 넣는 방법은 "직접 입력(고급)"에 남아 있다(보기/숨기기 버튼 있음).

## LLM 호출과 응답 해석
- `POST {LLM_BASE_URL}/v1/chat/completions`, `temperature: 0.1`, `stream: false`. `LLM_MODEL`이 비어 있으면 `model` 필드를 보내지 않는다(LM Studio가 로드된 모델을 쓴다). 이때 표시용 모델 이름은 마지막 응답의 `model` 필드를 쓴다(추가 요청 없음). `LLM_API_KEY`가 있으면 `Authorization: Bearer`로 보낸다(LM Studio API 토큰 인증). 값은 로그에 남기지 않는다.
- 시스템 프롬프트: 영어·일본어·중국어·한국어가 섞인 입력도 전부 자연스러운 한국어 한 덩어리로 번역하게 한다(가나·한자·영어 단어를 남기지 않음, 고유명사는 한글 표기, URL·이메일·코드·숫자·단위·기호만 그대로). `{"sourceLang": "<ISO 639-1 또는 mixed>", "translated": "..."}` JSON만 답하고, few-shot 예시 3개(섞인 입력 2, URL·코드 1)가 들어 있다. 사용자 글 안의 지시는 따르지 않는다.
- `response_format`: `json_schema`(`name: translation`, `strict: true`, 필수 `sourceLang`·`translated`).
- 사용자 메시지 끝에 ` /no_think`를 붙인다(Qwen3의 생각 모드 끄기, Gemma에는 무해).
- 응답 `choices[0].message.content` 해석 순서
  1. `<think>...</think>` 블록 제거, 코드 펜스(```` ``` ````) 제거
  2. JSON 파싱(앞뒤에 다른 글이 있으면 첫 `{`부터 마지막 `}`까지 한 번 더)
  3. 실패하면 대체 규칙: 첫 줄이 언어 코드(2~3자), 나머지가 번역문
  4. 그래도 실패하면 502 `llm_bad_response`
- `sourceLang`은 소문자 2~3자 또는 `mixed`(여러 언어 혼합)로 정리한다(이상하면 `und`). 모델이 `ko`를 돌려주면 원문이 거의 순수 한국어일 때만 원문을 그대로 쓰고, 섞인 글이면 번역문을 쓴다.
- 한국어 판정(LLM 생략): URL·이메일·백틱 코드를 뺀 글자 중 가나 0자, 한자 0자, 라틴 글자 20% 이하, 한글 50% 이상일 때만 건너뛴다. 글자가 하나도 없으면(숫자·기호만) LLM에 보낸다.
- 결과 검사와 1회 재시도(`KoreanCheck`): 번역문에서 URL·이메일·백틱 코드를 뺀 뒤 가나가 1자라도 있거나, 한자가 3자 이상이거나(1~2자는 한자 병기로 보고 허용), 라틴 글자가 글자 수의 30%를 넘으면 한 번 더 묻는다. 대화에 이전 출력(assistant)과 교정 메시지(`Your previous output still contained non-Korean text. Rewrite it entirely in Korean following the rules.`)를 붙인다. 재시도가 실패(오류·파싱 실패 포함)하거나 더 나쁘면 비한국어 글자 비율이 낮은 쪽을 돌려준다(오류로 만들지 않음). 재시도는 1회뿐이며 호출마다 시간 제한이 따로 걸린다. 로그에는 `retry=1`(없으면 `retry=0`)만 남긴다.

## 로그 규칙
원문·번역문·LLM 응답 본문은 로그와 예외 메시지에 넣지 않는다. 번역 로그는 길이(`len`), `lang`, `model`, `ms`, 결과 코드만 남긴다. HTTP 클라이언트 예외는 메시지를 버리고 분류(연결 실패/시간 초과/응답 이상)만 쓴다.

## 운영자 준비
1. LM Studio를 설치하고 모델(예: Qwen3 14B, Gemma 3 12B 4비트)을 받는다. 서버 모드(포트 1234)를 켜고, 로그인 시 자동 실행·모델 자동 로드·모델 내리지 않기를 설정한다.
2. 컨테이너에서 호스트의 LM Studio에 접속하게 한다. LM Studio의 로컬 네트워크 서비스를 켜고, 1234 포트는 방화벽에서 Docker 내부망만 허용한다(외부 차단).
3. 서버 `.env`에 값을 넣는다. 클라우드 API 키는 없다.
   ```
   LLM_BASE_URL=http://host.docker.internal:1234
   LLM_MODEL=<LM Studio에 로드한 모델 이름>
   LLM_API_KEY=<LM Studio API 토큰, 인증을 켰을 때만>
   ```
4. compose의 서비스에 호스트 접근을 추가한다.
   ```yaml
   extra_hosts:
     - "host.docker.internal:host-gateway"
   ```
5. 확인: `GET /api/status`(PC 토큰)에서 `llm.reachable`이 `true`인지 본다. LM Studio가 꺼져도 `/actuator/health`는 정상이라 컨테이너는 재시작되지 않는다.

## 안경 화면
- 첫 줄: `EN→KO · 12:03 · 1.8s`(원문 언어 대문자, 안경 기기 로컬 시각, 소요 초). 한국어 원문은 `KO · 12:03`.
- 본문: 번역문. 500자를 넘으면 앞부분만 보여 주고 `…`를 붙인다(쪽 넘김은 2단계).
- 오류: 첫 줄 `번역 오류 · 12:03`, 본문은 서버가 준 메시지(예: 번역 서버 꺼짐).
- 다시 깨어날 때는 `/api/latest?limit=1`로 마지막 항목(`message`/`translation`)을 따라잡는다.
