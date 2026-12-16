use crate::protocol::GamepadState;

pub trait GamepadSink {
    fn apply(&mut self, state: &GamepadState) -> Result<(), String>;
    fn reset(&mut self) -> Result<(), String>;
}

#[derive(Default)]
pub struct DryRunSink {
    last: Option<GamepadState>,
}

impl DryRunSink {
    pub fn new() -> Self {
        Self { last: None }
    }
}

impl GamepadSink for DryRunSink {
    fn apply(&mut self, state: &GamepadState) -> Result<(), String> {
        if self.last.as_ref() != Some(state) {
            println!(
                "[dry-run] btn=0x{:04X} lt={:3} rt={:3} L=({:6},{:6}) R=({:6},{:6})",
                state.buttons,
                state.left_trigger,
                state.right_trigger,
                state.thumb_lx,
                state.thumb_ly,
                state.thumb_rx,
                state.thumb_ry,
            );
            self.last = Some(*state);
        }
        Ok(())
    }

    fn reset(&mut self) -> Result<(), String> {
        if self.last != Some(GamepadState::NEUTRAL) {
            println!("[dry-run] RESET -> neutral");
            self.last = Some(GamepadState::NEUTRAL);
        }
        Ok(())
    }
}

#[cfg(windows)]
pub struct VigemSink {
    target: vigem_client::Xbox360Wired<vigem_client::Client>,
}

#[cfg(windows)]
impl VigemSink {
    pub fn connect() -> Result<Self, String> {
        let client = vigem_client::Client::connect().map_err(|e| {
            format!(
                "Не вдалося підключитися до драйвера ViGEmBus ({e:?}).\n\
                 Встановіть ViGEmBusSetup_x64.exe з https://github.com/nefarius/ViGEmBus/releases\n\
                 Або запустіть сервер з прапором --dry-run для перевірки мережі без драйвера."
            )
        })?;
        let mut target =
            vigem_client::Xbox360Wired::new(client, vigem_client::TargetId::XBOX360_WIRED);
        target
            .plugin()
            .map_err(|e| format!("ViGEmBus plugin error: {e:?}"))?;
        target
            .wait_ready()
            .map_err(|e| format!("ViGEmBus wait_ready error: {e:?}"))?;
        Ok(Self { target })
    }

    fn to_xgamepad(state: &GamepadState) -> vigem_client::XGamepad {
        vigem_client::XGamepad {
            buttons: vigem_client::XButtons { raw: state.buttons },
            left_trigger: state.left_trigger,
            right_trigger: state.right_trigger,
            thumb_lx: state.thumb_lx,
            thumb_ly: state.thumb_ly,
            thumb_rx: state.thumb_rx,
            thumb_ry: state.thumb_ry,
        }
    }
}

#[cfg(windows)]
impl GamepadSink for VigemSink {
    fn apply(&mut self, state: &GamepadState) -> Result<(), String> {
        let report = Self::to_xgamepad(state);
        self.target
            .update(&report)
            .map_err(|e| format!("ViGEmBus update error: {e:?}"))
    }

    fn reset(&mut self) -> Result<(), String> {
        self.apply(&GamepadState::NEUTRAL)
    }
}

#[cfg(windows)]
impl Drop for VigemSink {
    fn drop(&mut self) {
        let _ = self.reset();
        let _ = self.target.unplug();
    }
}
