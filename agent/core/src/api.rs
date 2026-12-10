//! 중계 서버 API 클라이언트. 원문·번역문·토큰은 로그나 오류 문자열에 넣지 않는다.

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use std::time::Duration;

/// 서버(Java `String.length`)와 같은 UTF-16 코드 단위 기준 최대 길이.
pub const MAX_CHARS: usize = 5000;
// 서버는 번역 하나에 30초, 대기열 3개까지 기다리게 할 수 있다.
pub const REQUEST_TIMEOUT: Duration = Duration::from_secs(150);
/// 상태 확인, 안경 연결 코드 요청의 제한 시간.
pub const SHORT_TIMEOUT: Duration = Duration::from_secs(10);

/// UTF-16 코드 단위로 5000을 넘으면 그 앞까지만 보낸다. 서로게이트 쌍(이모지 등)은 중간에서 끊지 않는다.
pub fn truncate_text(text: &str) -> String {
    let mut units = 0usize;
    let mut out = String::new();
    for c in text.chars() {
        let len = c.len_utf16();
        if units + len > MAX_CHARS {
            break;
        }
        units += len;
        out.push(c);
    }
    out
}

/// 알림용으로 앞부분만 자른다(문자 수 기준, 잘리면 …).
pub fn preview(text: &str, max_chars: usize) -> String {
    let flat: String = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if flat.chars().count() <= max_chars {
        flat
    } else {
        let mut s: String = flat.chars().take(max_chars).collect();
        s.push('…');
        s
    }
}

/// 끝의 `/`를 없애고 https인지 확인한다. http는 이 PC 안(localhost)일 때만 허용한다(토큰이 평문으로 나가지 않게).
pub fn normalize_server_url(url: &str) -> Option<String> {
    let u = url.trim().trim_end_matches('/');
    if u.len() <= 8 {
        return None;
    }
    if u.starts_with("https://") {
        return Some(u.to_string());
    }
    let rest = u.strip_prefix("http://")?;
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    if authority.contains('@') {
        return None;
    }
    let host = if authority.starts_with('[') {
        match authority.find(']') {
            Some(end) => &authority[..=end],
            None => return None,
        }
    } else {
        authority.split(':').next().unwrap_or("")
    };
    match host.to_ascii_lowercase().as_str() {
        "localhost" | "127.0.0.1" | "[::1]" => Some(u.to_string()),
        _ => None,
    }
}

/// 두 서버 주소가 같은 곳을 가리키는지(끝의 `/`와 대소문자 무시). 둘 중 하나라도 올바르지 않으면 false.
pub fn same_server(a: &str, b: &str) -> bool {
    match (normalize_server_url(a), normalize_server_url(b)) {
        (Some(x), Some(y)) => x.eq_ignore_ascii_case(&y),
        _ => false,
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ApiError {
    InvalidServerUrl,
    Unauthorized,
    Busy,
    ServerOff,
    Timeout,
    /// 서버가 준 오류 메시지(400, 502)
    Server(String),
    BadResponse,
    Network,
    Http(u16),
}

#[derive(Deserialize)]
struct ErrorBody {
    // 서버는 `{"error": 문구, "code": ...}`로 보낸다. `message`도 받는다.
    #[serde(alias = "error")]
    message: Option<String>,
}

impl ApiError {
    /// 상태 코드와 오류 JSON(`{error, code}` 또는 `{message}`)으로 오류를 만든다.
    pub fn from_response(status: u16, body: &str) -> ApiError {
        let message = serde_json::from_str::<ErrorBody>(body)
            .ok()
            .and_then(|b| b.message)
            .map(|m| preview(&m, 100))
            .filter(|m| !m.is_empty());
        match status {
            401 | 403 => ApiError::Unauthorized,
            429 => ApiError::Busy,
            503 => ApiError::ServerOff,
            504 => ApiError::Timeout,
            400 | 502 => ApiError::Server(message.unwrap_or_else(|| format!("서버 오류 ({status})"))),
            s => ApiError::Http(s),
        }
    }

    pub fn user_message(&self) -> String {
        match self {
            ApiError::InvalidServerUrl => "서버 주소를 확인하세요".to_string(),
            ApiError::Unauthorized => "PC 토큰을 확인하세요".to_string(),
            ApiError::Busy => "번역 대기 중입니다. 잠시 뒤 다시 시도하세요".to_string(),
            ApiError::ServerOff => "번역 서버가 꺼져 있습니다".to_string(),
            ApiError::Timeout => "번역 시간이 초과되었습니다".to_string(),
            ApiError::Server(m) => m.clone(),
            ApiError::BadResponse => "서버 응답을 해석하지 못했습니다".to_string(),
            ApiError::Network => "서버에 연결하지 못했습니다. 네트워크와 서버 주소를 확인하세요".to_string(),
            ApiError::Http(s) => format!("서버 오류 ({s})"),
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TranslateResponse {
    pub translated: String,
    #[serde(default)]
    pub source_lang: String,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub ms: u64,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct LlmStatus {
    pub configured: bool,
    pub reachable: bool,
    pub model: Option<String>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct StatusResponse {
    pub llm: LlmStatus,
    pub glasses_connected: u32,
}

impl StatusResponse {
    /// 트레이 메뉴와 설정 창에 보일 한 줄.
    pub fn summary(&self) -> String {
        let server = if !self.llm.configured {
            "설정 안 됨".to_string()
        } else if self.llm.reachable {
            match &self.llm.model {
                Some(m) if !m.is_empty() => format!("연결됨({m})"),
                _ => "연결됨".to_string(),
            }
        } else {
            "꺼짐".to_string()
        };
        let glasses = if self.glasses_connected > 0 { "연결됨" } else { "없음" };
        format!("번역 서버: {server} · 안경: {glasses}")
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairResponse {
    pub code: String,
    /// 서버 형식(ISO 문자열 또는 epoch)을 그대로 UI에 넘긴다.
    #[serde(default)]
    pub expires_at: serde_json::Value,
}

/// 토큰을 들고 있으므로 Debug를 구현하지 않는다.
pub struct Client {
    http: reqwest::Client,
    base: String,
    token: String,
}

impl Client {
    pub fn new(server_url: &str, token: &str) -> Result<Client, ApiError> {
        let base = normalize_server_url(server_url).ok_or(ApiError::InvalidServerUrl)?;
        let http = reqwest::Client::builder().build().map_err(|_| ApiError::Network)?;
        Ok(Client { http, base, token: token.trim().to_string() })
    }

    pub async fn translate(&self, text: &str) -> Result<TranslateResponse, ApiError> {
        let body = serde_json::json!({ "text": truncate_text(text) });
        let req = self.http.post(format!("{}/api/translate", self.base)).json(&body);
        self.call(req, REQUEST_TIMEOUT).await
    }

    pub async fn status(&self) -> Result<StatusResponse, ApiError> {
        self.call(self.http.get(format!("{}/api/status", self.base)), SHORT_TIMEOUT).await
    }

    pub async fn pair_start(&self) -> Result<PairResponse, ApiError> {
        self.call(self.http.post(format!("{}/api/pair/start", self.base)), SHORT_TIMEOUT).await
    }

    async fn call<T: DeserializeOwned>(
        &self,
        req: reqwest::RequestBuilder,
        timeout: Duration,
    ) -> Result<T, ApiError> {
        let resp = req.timeout(timeout).bearer_auth(&self.token).send().await.map_err(map_net)?;
        let status = resp.status().as_u16();
        let body = resp.text().await.map_err(map_net)?;
        if (200..300).contains(&status) {
            serde_json::from_str::<T>(&body).map_err(|_| ApiError::BadResponse)
        } else {
            Err(ApiError::from_response(status, &body))
        }
    }
}

fn map_net(e: reqwest::Error) -> ApiError {
    if e.is_timeout() {
        ApiError::Timeout
    } else {
        ApiError::Network
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::TcpListener;

    #[test]
    fn truncates_by_characters_not_bytes() {
        let long: String = "가".repeat(6000);
        let t = truncate_text(&long);
        assert_eq!(t.chars().count(), 5000);
        assert_eq!(truncate_text("short"), "short");
    }

    #[test]
    fn truncates_by_utf16_units_without_splitting_surrogate_pairs() {
        // 이모지는 UTF-16으로 2단위. 4999 + 2 = 5001이라 이모지는 통째로 버린다.
        let text = format!("{}😀tail", "a".repeat(4999));
        let t = truncate_text(&text);
        assert_eq!(t, "a".repeat(4999));
        assert_eq!(t.encode_utf16().count(), 4999);

        // 정확히 5000 단위에서는 이모지가 들어간다.
        let text = format!("{}😀tail", "a".repeat(4998));
        let t = truncate_text(&text);
        assert_eq!(t.encode_utf16().count(), 5000);
        assert!(t.ends_with('😀'));

        // 이모지만 있어도 5000 단위(2500개)를 넘지 않는다.
        let t = truncate_text(&"😀".repeat(3000));
        assert_eq!(t.encode_utf16().count(), 5000);
        assert_eq!(t.chars().count(), 2500);
    }

    #[test]
    fn preview_flattens_and_clips() {
        assert_eq!(preview("a  b\nc", 10), "a b c");
        assert_eq!(preview("abcdef", 3), "abc…");
    }

    #[test]
    fn normalizes_server_url() {
        assert_eq!(normalize_server_url(" https://x.example/ "), Some("https://x.example".to_string()));
        assert_eq!(normalize_server_url("x.example"), None);
        assert_eq!(normalize_server_url("https://"), None);
    }

    #[test]
    fn same_server_ignores_slash_and_case() {
        assert!(same_server("https://g2t.example/", "https://G2T.example"));
        assert!(!same_server("https://a.example", "https://b.example"));
        assert!(!same_server("nope", "nope"));
    }

    #[test]
    fn http_is_only_allowed_for_localhost() {
        assert_eq!(normalize_server_url("http://localhost:8080/"), Some("http://localhost:8080".to_string()));
        assert_eq!(normalize_server_url("http://127.0.0.1:8080"), Some("http://127.0.0.1:8080".to_string()));
        assert_eq!(normalize_server_url("http://[::1]:8080"), Some("http://[::1]:8080".to_string()));
        assert_eq!(normalize_server_url("http://example.com"), None);
        assert_eq!(normalize_server_url("http://localhost.example.com"), None);
        assert_eq!(normalize_server_url("http://localhost@example.com"), None);
        assert!(matches!(Client::new("http://example.com", "t"), Err(ApiError::InvalidServerUrl)));
    }

    #[test]
    fn maps_status_codes_to_errors() {
        assert_eq!(ApiError::from_response(401, ""), ApiError::Unauthorized);
        assert_eq!(ApiError::from_response(429, "{}"), ApiError::Busy);
        assert_eq!(ApiError::from_response(503, ""), ApiError::ServerOff);
        assert_eq!(ApiError::from_response(504, ""), ApiError::Timeout);
        assert_eq!(
            ApiError::from_response(502, r#"{"code":"LLM_BAD","message":"번역 응답 오류"}"#),
            ApiError::Server("번역 응답 오류".to_string())
        );
        assert_eq!(
            ApiError::from_response(400, r#"{"error":"text too long","code":"too_long"}"#),
            ApiError::Server("text too long".to_string())
        );
        assert_eq!(ApiError::from_response(500, ""), ApiError::Http(500));
        assert!(ApiError::from_response(401, "").user_message().contains("PC 토큰"));
        assert!(ApiError::from_response(429, "").user_message().contains("대기"));
        assert!(ApiError::from_response(503, "").user_message().contains("꺼져"));
        assert!(ApiError::from_response(504, "").user_message().contains("시간"));
    }

    #[test]
    fn parses_status_and_summarizes() {
        let s: StatusResponse = serde_json::from_str(
            r#"{"llm":{"configured":true,"reachable":true,"model":"qwen3-14b"},"glassesConnected":1}"#,
        )
        .unwrap();
        assert_eq!(s.summary(), "번역 서버: 연결됨(qwen3-14b) · 안경: 연결됨");

        let s: StatusResponse = serde_json::from_str(
            r#"{"llm":{"configured":true,"reachable":false,"error":"x"},"glassesConnected":0}"#,
        )
        .unwrap();
        assert_eq!(s.summary(), "번역 서버: 꺼짐 · 안경: 없음");
    }

    /// 한 번만 응답하는 가짜 서버. 받은 요청 전체(헤더+본문)를 돌려준다.
    fn fake_server(status_line: &'static str, body: &'static str) -> (String, std::thread::JoinHandle<String>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut buf: Vec<u8> = Vec::new();
            let mut chunk = [0u8; 2048];
            loop {
                let n = stream.read(&mut chunk).unwrap();
                if n == 0 {
                    break;
                }
                buf.extend_from_slice(&chunk[..n]);
                let text = String::from_utf8_lossy(&buf).to_string();
                if let Some(pos) = text.find("\r\n\r\n") {
                    let head = text[..pos].to_lowercase();
                    let len = head
                        .lines()
                        .find_map(|l| l.strip_prefix("content-length:").map(|v| v.trim().parse::<usize>().unwrap_or(0)))
                        .unwrap_or(0);
                    if buf.len() >= pos + 4 + len {
                        break;
                    }
                }
            }
            let resp = format!(
                "HTTP/1.1 {}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                status_line,
                body.len(),
                body
            );
            stream.write_all(resp.as_bytes()).unwrap();
            let _ = stream.flush();
            String::from_utf8_lossy(&buf).to_string()
        });
        (format!("http://{addr}"), handle)
    }

    #[tokio::test]
    async fn translate_sends_bearer_and_truncated_text() {
        let (url, handle) = fake_server(
            "200 OK",
            r#"{"id":"1","sourceLang":"en","original":"hi","translated":"안녕","model":"m","ms":12,"at":"2026-01-01T00:00:00Z"}"#,
        );
        let client = Client::new(&url, " secret-token ").unwrap();
        let long: String = "a".repeat(6000);
        let res = client.translate(&long).await.unwrap();
        assert_eq!(res.translated, "안녕");
        assert_eq!(res.ms, 12);

        let request = handle.join().unwrap();
        let lower = request.to_lowercase();
        assert!(lower.starts_with("post /api/translate"));
        assert!(lower.contains("authorization: bearer secret-token"));
        let body = request.split("\r\n\r\n").nth(1).unwrap();
        let v: serde_json::Value = serde_json::from_str(body).unwrap();
        assert_eq!(v["text"].as_str().unwrap().chars().count(), 5000);
    }

    #[tokio::test]
    async fn translate_maps_401_and_bad_body() {
        let (url, handle) = fake_server("401 Unauthorized", r#"{"code":"UNAUTHORIZED","message":"no"}"#);
        let client = Client::new(&url, "t").unwrap();
        assert_eq!(client.translate("x").await.unwrap_err(), ApiError::Unauthorized);
        let _ = handle.join();

        let (url, handle) = fake_server("200 OK", "not json");
        let client = Client::new(&url, "t").unwrap();
        assert_eq!(client.status().await.unwrap_err(), ApiError::BadResponse);
        let _ = handle.join();
    }

    #[tokio::test]
    async fn unreachable_server_is_network_error() {
        // 포트를 잡았다가 바로 닫아 연결이 거부되게 한다.
        let port = {
            let l = TcpListener::bind("127.0.0.1:0").unwrap();
            l.local_addr().unwrap().port()
        };
        let client = Client::new(&format!("http://127.0.0.1:{port}"), "t").unwrap();
        assert_eq!(client.status().await.unwrap_err(), ApiError::Network);
    }

    #[test]
    fn invalid_server_url_is_rejected() {
        assert!(matches!(Client::new("nope", "t"), Err(ApiError::InvalidServerUrl)));
    }
}
