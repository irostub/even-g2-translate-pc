//! OS 클립보드와 키 입력의 실제 구현. 로직은 `g2t_core::clipboard`에 있다.

use g2t_core::clipboard::{ClipState, ClipboardAccess, KeySender};
use std::thread::sleep;
use std::time::Duration;

pub struct SystemClipboard;

impl SystemClipboard {
    fn open() -> Result<arboard::Clipboard, String> {
        arboard::Clipboard::new().map_err(|_| "클립보드를 열지 못했습니다".to_string())
    }
}

impl ClipboardAccess for SystemClipboard {
    fn read(&mut self) -> ClipState {
        // 다른 프로그램이 클립보드를 잡고 있으면 잠깐 기다렸다 다시 시도한다.
        for attempt in 0..5 {
            let mut cb = match Self::open() {
                Ok(cb) => cb,
                Err(_) => {
                    sleep(Duration::from_millis(20));
                    continue;
                }
            };
            match cb.get_text() {
                Ok(t) => {
                    return if t.is_empty() { ClipState::Empty } else { ClipState::Text(t) };
                }
                Err(arboard::Error::ContentNotAvailable) => return ClipState::Empty,
                Err(_) => {
                    if attempt < 4 {
                        sleep(Duration::from_millis(20));
                    }
                }
            }
        }
        ClipState::Other
    }

    fn write_text(&mut self, text: &str) -> Result<(), String> {
        let mut cb = Self::open()?;
        cb.set_text(text.to_string())
            .map_err(|_| "클립보드에 쓰지 못했습니다".to_string())
    }

    fn clear(&mut self) -> Result<(), String> {
        let mut cb = Self::open()?;
        cb.clear().map_err(|_| "클립보드를 비우지 못했습니다".to_string())
    }

    fn sequence(&mut self) -> Option<u32> {
        imp::clipboard_sequence()
    }
}

pub struct SystemKeys;

impl KeySender for SystemKeys {
    fn send_copy(&mut self) -> Result<(), String> {
        imp::send_copy()
    }
}

#[cfg(windows)]
mod imp {
    use std::thread::sleep;
    use std::time::Duration;

    #[link(name = "user32")]
    extern "system" {
        fn keybd_event(b_vk: u8, b_scan: u8, dw_flags: u32, dw_extra_info: usize);
        fn GetAsyncKeyState(v_key: i32) -> i16;
        fn GetClipboardSequenceNumber() -> u32;
    }

    const KEYEVENTF_KEYUP: u32 = 0x0002;
    const VK_SHIFT: u8 = 0x10;
    const VK_CONTROL: u8 = 0x11;
    const VK_MENU: u8 = 0x12;
    const VK_SPACE: u8 = 0x20;
    const VK_C: u8 = 0x43;
    const VK_LWIN: u8 = 0x5B;
    const VK_RWIN: u8 = 0x5C;

    /// 클립보드가 바뀔 때마다 달라지는 번호. 0이면 얻지 못한 것이다.
    pub fn clipboard_sequence() -> Option<u32> {
        // SAFETY: 인자 없는 읽기 전용 Win32 호출
        let n = unsafe { GetClipboardSequenceNumber() };
        if n == 0 {
            None
        } else {
            Some(n)
        }
    }

    fn is_down(vk: u8) -> bool {
        // SAFETY: 인자가 정수뿐인 읽기 전용 Win32 호출
        let state = unsafe { GetAsyncKeyState(vk as i32) };
        (state as u16 & 0x8000) != 0
    }

    fn key(vk: u8, up: bool) {
        let flags = if up { KEYEVENTF_KEYUP } else { 0 };
        // SAFETY: 인자가 정수뿐인 Win32 호출
        unsafe { keybd_event(vk, 0, flags, 0) };
    }

    pub fn send_copy() -> Result<(), String> {
        // 단축키(Ctrl+Shift+Space 등)가 아직 눌려 있으면 먼저 뗀다.
        // Alt나 Win만 단독으로 떼면 메뉴 막대·시작 메뉴가 활성화되므로, 먼저 Ctrl을 한 번 눌렀다 떼서 막는다.
        let alt = is_down(VK_MENU);
        let win = is_down(VK_LWIN) || is_down(VK_RWIN);
        if alt || win {
            key(VK_CONTROL, false);
            key(VK_CONTROL, true);
        }
        for vk in [VK_SHIFT, VK_MENU, VK_LWIN, VK_RWIN, VK_SPACE, VK_CONTROL] {
            if is_down(vk) {
                key(vk, true);
            }
        }
        sleep(Duration::from_millis(40));
        key(VK_CONTROL, false);
        key(VK_C, false);
        key(VK_C, true);
        key(VK_CONTROL, true);
        Ok(())
    }
}

#[cfg(not(windows))]
mod imp {
    pub fn send_copy() -> Result<(), String> {
        Err("이 운영체제에서는 아직 지원하지 않습니다".to_string())
    }

    pub fn clipboard_sequence() -> Option<u32> {
        None
    }
}
