//! 선택한 글자를 "Ctrl+C 흉내 -> 클립보드 읽기 -> 원래 클립보드 복원"으로 가져오는 로직.
//! 클립보드와 키 입력은 trait로 추상화해 단위 테스트한다.

use std::time::Duration;

/// 클립보드의 현재 상태.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClipState {
    /// 글자가 들어 있음
    Text(String),
    /// 비어 있음
    Empty,
    /// 글자가 아니거나(이미지·파일 등) 읽지 못함. 복원하지 않고 건드리지도 않는다.
    Other,
}

pub trait ClipboardAccess {
    fn read(&mut self) -> ClipState;
    fn write_text(&mut self, text: &str) -> Result<(), String>;
    fn clear(&mut self) -> Result<(), String>;
}

pub trait KeySender {
    /// 선택 영역을 복사하는 키 입력(Ctrl+C)을 보낸다. 단축키의 수식키가 눌려 있으면 먼저 뗀다.
    fn send_copy(&mut self) -> Result<(), String>;
}

#[derive(Debug, Clone)]
pub struct CaptureConfig {
    pub poll_interval: Duration,
    pub timeout: Duration,
}

impl Default for CaptureConfig {
    fn default() -> Self {
        CaptureConfig {
            poll_interval: Duration::from_millis(25),
            timeout: Duration::from_millis(500),
        }
    }
}

/// 선택한 글자를 가져온다. 선택이 없으면 `Ok(None)`.
/// - 원래 글자였으면: 비우고 -> 복사 -> 읽기 -> 원래 글자로 복원
/// - 원래 비어 있었으면: 복사한 글자를 읽은 뒤 다시 비움
/// - 글자가 아니었으면: 건드리지 않고(복원 시도 없음) 새 글자가 생기는지만 본다
pub fn capture_selection(
    clipboard: &mut dyn ClipboardAccess,
    keys: &mut dyn KeySender,
    sleep: &mut dyn FnMut(Duration),
    config: &CaptureConfig,
) -> Result<Option<String>, String> {
    let backup = clipboard.read();

    if let ClipState::Text(_) = backup {
        // 같은 글자를 다시 복사해도 알아챌 수 있도록 먼저 비운다.
        clipboard.clear()?;
    }

    if let Err(e) = keys.send_copy() {
        restore(clipboard, &backup, false);
        return Err(e);
    }

    let interval_ms = config.poll_interval.as_millis().max(1);
    let polls = (config.timeout.as_millis() / interval_ms) as usize + 1;
    let mut captured: Option<String> = None;
    for i in 0..polls {
        if let ClipState::Text(t) = clipboard.read() {
            if !t.trim().is_empty() {
                captured = Some(t);
                break;
            }
        }
        if i + 1 < polls {
            sleep(config.poll_interval);
        }
    }

    restore(clipboard, &backup, captured.is_some());
    Ok(captured)
}

fn restore(clipboard: &mut dyn ClipboardAccess, backup: &ClipState, captured: bool) {
    match backup {
        ClipState::Text(original) => {
            let _ = clipboard.write_text(original);
        }
        ClipState::Empty => {
            if captured {
                let _ = clipboard.clear();
            }
        }
        ClipState::Other => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::rc::Rc;

    struct Shared {
        state: ClipState,
        /// 복사 키가 눌리면 클립보드에 들어갈 글자(None이면 선택 없음)
        on_copy: Option<String>,
        pending: Option<String>,
        /// 복사 후 이 횟수만큼 읽은 뒤에야 글자가 나타남
        delay_reads: usize,
        key_fails: bool,
        log: Vec<&'static str>,
    }

    fn shared(state: ClipState, on_copy: Option<&str>) -> Rc<RefCell<Shared>> {
        Rc::new(RefCell::new(Shared {
            state,
            on_copy: on_copy.map(|s| s.to_string()),
            pending: None,
            delay_reads: 0,
            key_fails: false,
            log: vec![],
        }))
    }

    struct MockClip(Rc<RefCell<Shared>>);
    struct MockKeys(Rc<RefCell<Shared>>);

    impl ClipboardAccess for MockClip {
        fn read(&mut self) -> ClipState {
            let mut s = self.0.borrow_mut();
            if s.pending.is_some() {
                if s.delay_reads == 0 {
                    let t = s.pending.take().unwrap();
                    s.state = ClipState::Text(t);
                } else {
                    s.delay_reads -= 1;
                }
            }
            s.state.clone()
        }
        fn write_text(&mut self, text: &str) -> Result<(), String> {
            let mut s = self.0.borrow_mut();
            s.log.push("write");
            s.state = ClipState::Text(text.to_string());
            Ok(())
        }
        fn clear(&mut self) -> Result<(), String> {
            let mut s = self.0.borrow_mut();
            s.log.push("clear");
            s.state = ClipState::Empty;
            Ok(())
        }
    }

    impl KeySender for MockKeys {
        fn send_copy(&mut self) -> Result<(), String> {
            let mut s = self.0.borrow_mut();
            if s.key_fails {
                return Err("key".to_string());
            }
            s.pending = s.on_copy.clone();
            Ok(())
        }
    }

    fn run(sh: &Rc<RefCell<Shared>>) -> Result<Option<String>, String> {
        let mut c = MockClip(sh.clone());
        let mut k = MockKeys(sh.clone());
        capture_selection(&mut c, &mut k, &mut |_| {}, &CaptureConfig::default())
    }

    #[test]
    fn text_backup_is_restored_after_capture() {
        let sh = shared(ClipState::Text("original".into()), Some("selected"));
        assert_eq!(run(&sh), Ok(Some("selected".to_string())));
        assert_eq!(sh.borrow().state, ClipState::Text("original".into()));
    }

    #[test]
    fn same_text_as_original_is_still_detected() {
        let sh = shared(ClipState::Text("abc".into()), Some("abc"));
        assert_eq!(run(&sh), Ok(Some("abc".to_string())));
        assert_eq!(sh.borrow().state, ClipState::Text("abc".into()));
    }

    #[test]
    fn no_selection_returns_none_and_restores_text() {
        let sh = shared(ClipState::Text("original".into()), None);
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Text("original".into()));
    }

    #[test]
    fn empty_original_is_cleared_after_capture() {
        let sh = shared(ClipState::Empty, Some("selected"));
        assert_eq!(run(&sh), Ok(Some("selected".to_string())));
        assert_eq!(sh.borrow().state, ClipState::Empty);
    }

    #[test]
    fn empty_original_and_no_selection_is_untouched() {
        let sh = shared(ClipState::Empty, None);
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Empty);
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn non_text_clipboard_is_never_written_or_cleared() {
        let sh = shared(ClipState::Other, None);
        assert_eq!(run(&sh), Ok(None));
        assert!(sh.borrow().log.is_empty());
        assert_eq!(sh.borrow().state, ClipState::Other);

        let sh = shared(ClipState::Other, Some("selected"));
        assert_eq!(run(&sh), Ok(Some("selected".to_string())));
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn waits_for_delayed_copy() {
        let sh = shared(ClipState::Text("o".into()), Some("late"));
        sh.borrow_mut().delay_reads = 5;
        assert_eq!(run(&sh), Ok(Some("late".to_string())));
    }

    #[test]
    fn gives_up_when_copy_is_too_late() {
        let sh = shared(ClipState::Text("o".into()), Some("late"));
        sh.borrow_mut().delay_reads = 10_000;
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Text("o".into()));
    }

    #[test]
    fn whitespace_only_selection_counts_as_empty() {
        let sh = shared(ClipState::Text("o".into()), Some("  \n\t "));
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Text("o".into()));
    }

    #[test]
    fn key_failure_restores_backup_and_returns_error() {
        let sh = shared(ClipState::Text("o".into()), Some("x"));
        sh.borrow_mut().key_fails = true;
        assert!(run(&sh).is_err());
        assert_eq!(sh.borrow().state, ClipState::Text("o".into()));
    }
}
