# AI 작업 규칙

새 프로젝트 표준(STANDARDS.md)을 따른다. 기획은 `docs/SPEC.md`(전체)와 `docs/STAGE0.md`(0단계 설계)이고, 승인된 단계만 구현한다.

## 이 저장소의 규칙
- 백엔드는 `backend/`(Gradle, Kotlin DSL). 테스트는 `cd backend && ./gradlew test`. JDK 25. 패키지는 `me.nirobase.g2translate`.
- **DB가 없다.** JPA, Flyway, datasource 의존성을 넣지 않는다. 글은 메모리에 최근 20개, 30분만 둔다.
- API를 바꾸면 테스트가 `docs/openapi.json`을 다시 쓴다. 그 파일을 같이 커밋한다.
- **원문·번역문(text)을 어떤 로그에도 남기지 않는다.** 길이, id, 시간(ms)만 남긴다. 예외 메시지에 본문이 섞일 수 있는 곳도 주의한다.
- 토큰(`G2T_PC_TOKEN`, `G2T_GLASSES_TOKEN`)은 환경변수로만 받는다. 코드·문서·로그·커밋에 값을 쓰지 않는다. 비교는 상수 시간(`MessageDigest.isEqual`). `preview` 프로필의 가짜 토큰만 예외.
- `plugin/`은 Vite + TypeScript(strict), 프레임워크 없음. 기준은 `npm run build`(`tsc --noEmit` + `vite build`). 테스트 코드는 쓰지 않는다. Even Hub SDK(0.0.16)에 있는 타입만 쓴다.
- `agent/`(PC 트레이 앱)는 1단계부터. 이미지에는 `backend/`만 들어간다.
- 이 저장소는 공개다. 서버 주소, 계정, 내부 경로를 쓰지 않는다(공개 서브도메인 `g2t.nirobase.me`만 예외).
- 테스트는 꼭 필요한 곳만(스모크, API 명세, 권한·만료·제한·로그 규칙). 기존 테스트를 지우거나 약하게 만들지 않는다.
