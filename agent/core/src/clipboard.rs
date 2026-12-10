//! 선택한 글자를 "Ctrl+C 흉내 -> 클립보드 읽기 -> 원래 클립보드 복원"으로 가져오는 로직.
//! 클립보드와 키 입력은 trait로 추상화해 단위 테스트한다.
//!
//! 클립보드가 바뀌었는지는 가능하면 OS의 시퀀스 번호로 판단한다(Windows: GetClipboardSequenceNumber).
//! 번호를 얻을 수 없는 환경에서만 "비우고 기다리기" 방식으로 대신한다.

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
    /// 클립보드 내용이 바뀔 때마다 달라지는 번호. 얻을 수 없으면 `None`.
    fn sequence(&mut self) -> Option<u32>;
}

pub trait KeySender {
    /// 선택 영역을 복사하는 키 입력(Ctrl+C)을 보낸다. 단축키의 수식키가 눌려 있으면 먼저 뗀다.
    fn send_copy(&mut self) -> Result<(), String>;
}

#[derive(Debug, Clone)]
pub struct CaptureConfig {
    pub poll_interval: Duration,
    /// 복사 결과를 기다리는 최대 시간
    pub timeout: Duration,
    /// 시간 초과로 복원한 뒤, 늦은 복사가 있는지 더 지켜보는 시간
    pub late_watch: Duration,
}

impl Default for CaptureConfig {
    fn default() -> Self {
        CaptureConfig {
            poll_interval: Duration::from_millis(25),
            timeout: Duration::from_millis(1500),
            late_watch: Duration::from_millis(300),
        }
    }
}

/// `capture_selection`의 결과.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CaptureOutcome {
    /// 선택한 글자. 선택이 없으면 `None`.
    pub text: Option<String>,
    /// 원래 클립보드를 되돌리지 못했으면 true
    pub restore_failed: bool,
}

const RESTORE_ATTEMPTS: usize = 3;

/// 선택한 글자를 가져온다.
/// - 시퀀스 번호를 얻을 수 있으면: 번호가 바뀐 뒤 읽은 글자만 선택 글자로 인정한다(비우지 않는다).
/// - 얻을 수 없으면: 원래 글자였을 때 비운 뒤 복사하고 기다린다. 원래 내용이 글자가 아니었다면
///   처음 읽은 글자와 같은 글자는 예전 내용으로 보고 무시한다.
/// - 끝나면 원래 클립보드(글자 또는 빈 상태)로 되돌린다. 글자가 아니었던 내용은 복원할 수 없다.
/// - 시간 초과 시 복원한 뒤 잠깐 더 지켜보다가, 늦게 복사가 일어나면 다시 복원한다.
pub fn capture_selection(
    clipboard: &mut dyn ClipboardAccess,
    keys: &mut dyn KeySender,
    sleep: &mut dyn FnMut(Duration),
    config: &CaptureConfig,
) -> Result<CaptureOutcome, String> {
    let backup = clipboard.read();
    let seq0 = clipboard.sequence();

    if seq0.is_none() {
        if let ClipState::Text(_) = backup {
            // 같은 글자를 다시 복사해도 알아챌 수 있도록 먼저 비운다.
            clipboard.clear()?;
        }
    }

    if let Err(e) = keys.send_copy() {
        let dirty = is_dirty(clipboard, &backup, seq0, false);
        let ok = restore(clipboard, &backup, dirty, sleep);
        return Err(if ok { e } else { format!("{e}. 클립보드를 복원하지 못했습니다") });
    }

    let interval_ms = config.poll_interval.as_millis().max(1);
    let polls = (config.timeout.as_millis() / interval_ms) as usize + 1;
    let backup_is_other = matches!(backup, ClipState::Other);
    let mut captured: Option<String> = None;
    let mut first_read_done = false;
    let mut stale: Option<String> = None;
    for i in 0..polls {
        let changed = match seq0 {
            Some(s0) => clipboard.sequence() != Some(s0),
            None => true,
        };
        if changed {
            let state = clipboard.read();
            let first = !first_read_done;
            first_read_done = true;
            if let ClipState::Text(t) = state {
                let mut skip = false;
                if seq0.is_none() && backup_is_other {
                    if first {
                        stale = Some(t.clone());
                        skip = true;
                    } else if stale.as_deref() == Some(t.as_str()) {
                        skip = true;
                    }
                }
                if !skip && !t.trim().is_empty() {
                    captured = Some(t);
                    break;
                }
            }
        }
        if i + 1 < polls {
            sleep(config.poll_interval);
        }
    }

    let dirty = is_dirty(clipboard, &backup, seq0, captured.is_some());
    let mut restored = restore(clipboard, &backup, dirty, sleep);

    if captured.is_none() && seq0.is_some() {
        // 시간 초과: 늦게 도착하는 복사가 클립보드를 덮어쓸 수 있으니 잠깐 더 지켜본다.
        let baseline = clipboard.sequence();
        if baseline.is_some() {
            let watch_polls = (config.late_watch.as_millis() / interval_ms) as usize + 1;
            for _ in 0..watch_polls {
                sleep(config.poll_interval);
                if clipboard.sequence() != baseline {
                    restored = restore(clipboard, &backup, true, sleep);
                    break;
                }
            }
        }
    }

    Ok(CaptureOutcome { text: captured, restore_failed: !restored })
}

/// 복원이 필요한 상태인지(우리가 클립보드를 바꿨거나 바뀌었는지).
fn is_dirty(
    clipboard: &mut dyn ClipboardAccess,
    backup: &ClipState,
    seq0: Option<u32>,
    captured: bool,
) -> bool {
    match seq0 {
        Some(s0) => clipboard.sequence() != Some(s0),
        None => captured || matches!(backup, ClipState::Text(_)),
    }
}

/// 원래 클립보드로 되돌린다. 쓰기·비우기는 3번까지 다시 시도하고, 성공 여부를 돌려준다.
fn restore(
    clipboard: &mut dyn ClipboardAccess,
    backup: &ClipState,
    dirty: bool,
    sleep: &mut dyn FnMut(Duration),
) -> bool {
    if !dirty {
        return true;
    }
    for attempt in 0..RESTORE_ATTEMPTS {
        let result = match backup {
            ClipState::Text(original) => clipboard.write_text(original),
            ClipState::Empty => clipboard.clear(),
            ClipState::Other => return true,
        };
        if result.is_ok() {
            return true;
        }
        if attempt + 1 < RESTORE_ATTEMPTS {
            sleep(Duration::from_millis(30));
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::collections::VecDeque;
    use std::rc::Rc;

    struct Shared {
        state: ClipState,
        /// 복사 키가 눌리면 클립보드에 들어갈 글자(None이면 선택 없음)
        on_copy: Option<String>,
        pending: Option<String>,
        /// 복사 후 이 횟수만큼 read/sequence를 부른 뒤에야 글자가 나타남
        delay_reads: usize,
        key_fails: bool,
        log: Vec<&'static str>,
        /// 시퀀스 번호 지원 여부
        seq_enabled: bool,
        seq_val: u32,
        /// 앞선 read 호출이 돌려줄 값(예전 내용을 흉내)
        read_script: VecDeque<ClipState>,
        /// 앞으로 실패할 write_text 횟수(usize::MAX면 항상 실패)
        write_fail_left: usize,
        write_attempts: usize,
    }

    impl Shared {
        /// 시간이 한 칸 흐른다: 복사 결과가 나타날 때가 되면 클립보드에 반영한다.
        fn tick(&mut self) {
            if self.pending.is_some() {
                if self.delay_reads == 0 {
                    let t = self.pending.take().unwrap();
                    self.state = ClipState::Text(t);
                    self.seq_val += 1;
                } else {
                    self.delay_reads -= 1;
                }
            }
        }
    }

    fn make(state: ClipState, on_copy: Option<&str>, seq_enabled: bool) -> Rc<RefCell<Shared>> {
        Rc::new(RefCell::new(Shared {
            state,
            on_copy: on_copy.map(|s| s.to_string()),
            pending: None,
            delay_reads: 0,
            key_fails: false,
            log: vec![],
            seq_enabled,
            seq_val: 100,
            read_script: VecDeque::new(),
            write_fail_left: 0,
            write_attempts: 0,
        }))
    }

    /// 시퀀스 번호 없는 환경
    fn shared(state: ClipState, on_copy: Option<&str>) -> Rc<RefCell<Shared>> {
        make(state, on_copy, false)
    }

    /// 시퀀스 번호가 있는 환경(Windows)
    fn shared_seq(state: ClipState, on_copy: Option<&str>) -> Rc<RefCell<Shared>> {
        make(state, on_copy, true)
    }

    struct MockClip(Rc<RefCell<Shared>>);
    struct MockKeys(Rc<RefCell<Shared>>);

    impl ClipboardAccess for MockClip {
        fn read(&mut self) -> ClipState {
            let mut s = self.0.borrow_mut();
            s.tick();
            if let Some(v) = s.read_script.pop_front() {
                return v;
            }
            s.state.clone()
        }
        fn write_text(&mut self, text: &str) -> Result<(), String> {
            let mut s = self.0.borrow_mut();
            s.write_attempts += 1;
            if s.write_fail_left > 0 {
                if s.write_fail_left != usize::MAX {
                    s.write_fail_left -= 1;
                }
                return Err("write".to_string());
            }
            s.log.push("write");
            s.state = ClipState::Text(text.to_string());
            s.seq_val += 1;
            Ok(())
        }
        fn clear(&mut self) -> Result<(), String> {
            let mut s = self.0.borrow_mut();
            s.log.push("clear");
            s.state = ClipState::Empty;
            s.seq_val += 1;
            Ok(())
        }
        fn sequence(&mut self) -> Option<u32> {
            let mut s = self.0.borrow_mut();
            s.tick();
            if s.seq_enabled {
                Some(s.seq_val)
            } else {
                None
            }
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

    fn run_outcome(sh: &Rc<RefCell<Shared>>) -> Result<CaptureOutcome, String> {
        let mut c = MockClip(sh.clone());
        let mut k = MockKeys(sh.clone());
        capture_selection(&mut c, &mut k, &mut |_| {}, &CaptureConfig::default())
    }

    fn run(sh: &Rc<RefCell<Shared>>) -> Result<Option<String>, String> {
        run_outcome(sh).map(|o| o.text)
    }

    // ---------- 시퀀스 번호가 없는 환경(비우고 기다리기) ----------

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

        // 첫 read는 아직 복사 전이라 Other로 보인다.
        let sh = shared(ClipState::Other, Some("selected"));
        sh.borrow_mut().delay_reads = 1;
        assert_eq!(run(&sh), Ok(Some("selected".to_string())));
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn other_backup_ignores_old_text_seen_on_first_read() {
        // 백업을 읽을 때는 Other였는데(읽기 실패 등) 첫 poll에서는 예전 글자가 읽힌다.
        let sh = shared(ClipState::Text("old".into()), None);
        sh.borrow_mut().read_script = VecDeque::from(vec![ClipState::Other]);
        assert_eq!(run(&sh), Ok(None));
        // 백업이 Other라 복원 쓰기도 하지 않는다.
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn other_backup_accepts_different_text_after_first_read() {
        let sh = shared(ClipState::Text("old".into()), Some("new"));
        sh.borrow_mut().read_script = VecDeque::from(vec![ClipState::Other]);
        sh.borrow_mut().delay_reads = 3;
        // 첫 poll: 예전 글자 "old"(무시), 이후 "new"가 나타남
        assert_eq!(run(&sh), Ok(Some("new".to_string())));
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

    // ---------- 시퀀스 번호가 있는 환경 ----------

    #[test]
    fn seq_same_text_counts_when_sequence_changes() {
        let sh = shared_seq(ClipState::Text("abc".into()), Some("abc"));
        let out = run_outcome(&sh).unwrap();
        assert_eq!(out.text, Some("abc".to_string()));
        assert!(!out.restore_failed);
        assert_eq!(sh.borrow().state, ClipState::Text("abc".into()));
    }

    #[test]
    fn seq_unchanged_means_no_selection_even_if_text_is_present() {
        // 선택이 없어 복사가 일어나지 않았다. 클립보드의 예전 글자는 선택이 아니다.
        let sh = shared_seq(ClipState::Text("abc".into()), None);
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Text("abc".into()));
        // 바뀐 게 없으니 쓰거나 비우지도 않는다.
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn seq_other_backup_with_stale_text_is_not_a_selection() {
        let sh = shared_seq(ClipState::Text("old".into()), None);
        sh.borrow_mut().read_script = VecDeque::from(vec![ClipState::Other]);
        assert_eq!(run(&sh), Ok(None));
    }

    #[test]
    fn seq_other_backup_accepts_new_text() {
        let sh = shared_seq(ClipState::Other, Some("selected"));
        assert_eq!(run(&sh), Ok(Some("selected".to_string())));
        // 글자가 아닌 원래 내용은 복원하지 않는다.
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn seq_empty_backup_is_cleared_after_capture() {
        let sh = shared_seq(ClipState::Empty, Some("selected"));
        assert_eq!(run(&sh), Ok(Some("selected".to_string())));
        assert_eq!(sh.borrow().state, ClipState::Empty);
    }

    #[test]
    fn seq_gives_up_without_touching_clipboard() {
        let sh = shared_seq(ClipState::Text("o".into()), Some("late"));
        sh.borrow_mut().delay_reads = 10_000;
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Text("o".into()));
        assert!(sh.borrow().log.is_empty());
    }

    #[test]
    fn default_timeout_is_one_and_a_half_seconds() {
        let c = CaptureConfig::default();
        assert_eq!(c.timeout, Duration::from_millis(1500));
        assert_eq!(c.late_watch, Duration::from_millis(300));
    }

    #[test]
    fn late_copy_after_timeout_is_restored_again() {
        // 시간 초과 뒤 지켜보는 동안 복사가 늦게 도착한다 -> 원래 글자로 다시 복원.
        let sh = shared_seq(ClipState::Text("o".into()), Some("late"));
        sh.borrow_mut().delay_reads = 70;
        let out = run_outcome(&sh).unwrap();
        assert_eq!(out.text, None);
        assert!(!out.restore_failed);
        assert_eq!(sh.borrow().state, ClipState::Text("o".into()));
        assert_eq!(sh.borrow().log, vec!["write"]);
    }

    #[test]
    fn late_copy_with_empty_backup_is_cleared_again() {
        let sh = shared_seq(ClipState::Empty, Some("late"));
        sh.borrow_mut().delay_reads = 70;
        assert_eq!(run(&sh), Ok(None));
        assert_eq!(sh.borrow().state, ClipState::Empty);
    }

    // ---------- 복원 재시도 ----------

    #[test]
    fn restore_retries_and_succeeds() {
        let sh = shared(ClipState::Text("o".into()), Some("sel"));
        sh.borrow_mut().write_fail_left = 2;
        let out = run_outcome(&sh).unwrap();
        assert_eq!(out.text, Some("sel".to_string()));
        assert!(!out.restore_failed);
        assert_eq!(sh.borrow().write_attempts, 3);
        assert_eq!(sh.borrow().state, ClipState::Text("o".into()));
    }

    #[test]
    fn restore_failure_is_reported_after_three_attempts() {
        let sh = shared(ClipState::Text("o".into()), Some("sel"));
        sh.borrow_mut().write_fail_left = usize::MAX;
        let out = run_outcome(&sh).unwrap();
        assert_eq!(out.text, Some("sel".to_string()));
        assert!(out.restore_failed);
        assert_eq!(sh.borrow().write_attempts, 3);
    }
}
