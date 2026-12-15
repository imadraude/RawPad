use std::net::SocketAddr;
use std::time::{Duration, Instant};

use crate::protocol::GamepadState;

pub const WATCHDOG_TIMEOUT: Duration = Duration::from_millis(500);

pub fn is_newer_seq(seq: u16, last_seq: u16) -> bool {
    (seq.wrapping_sub(last_seq) as i16) > 0
}

#[derive(Debug, Clone, Copy)]
struct ActiveClient {
    peer: SocketAddr,
    last_seq: u16,
    last_seen: Instant,
}

pub struct Session {
    active: Option<ActiveClient>,
    watchdog_timeout: Duration,
}

impl Session {
    pub fn new(watchdog_timeout: Duration) -> Self {
        Self {
            active: None,
            watchdog_timeout,
        }
    }

    pub fn active_peer(&self) -> Option<SocketAddr> {
        self.active.map(|c| c.peer)
    }

    pub fn on_input(
        &mut self,
        peer: SocketAddr,
        seq: u16,
        state: GamepadState,
        now: Instant,
    ) -> Option<GamepadState> {
        if let Some(client) = self.active {
            if now.saturating_duration_since(client.last_seen) >= self.watchdog_timeout {
                self.active = None;
            }
        }

        match self.active.as_mut() {
            None => {
                self.active = Some(ActiveClient {
                    peer,
                    last_seq: seq,
                    last_seen: now,
                });
                Some(state)
            }
            Some(client) if client.peer == peer => {
                if !is_newer_seq(seq, client.last_seq) {
                    return None;
                }
                client.last_seq = seq;
                client.last_seen = now;
                Some(state)
            }
            Some(_) => None,
        }
    }

    pub fn on_ping(&mut self, peer: SocketAddr, now: Instant) {
        if let Some(client) = self.active.as_mut() {
            if client.peer == peer {
                client.last_seen = now;
            }
        }
    }

    pub fn on_disconnect(&mut self, peer: SocketAddr) -> bool {
        if let Some(client) = self.active {
            if client.peer == peer {
                self.active = None;
                return true;
            }
        }
        false
    }

    pub fn check_watchdog(&mut self, now: Instant) -> bool {
        if let Some(client) = self.active {
            if now.saturating_duration_since(client.last_seen) >= self.watchdog_timeout {
                self.active = None;
                return true;
            }
        }
        false
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accepts_monotonic_and_wraps_around_u16_boundary() {
        assert!(is_newer_seq(1, 0));
        assert!(is_newer_seq(0, 65535));
        assert!(is_newer_seq(10, 65530));
        assert!(!is_newer_seq(0, 0));
        assert!(!is_newer_seq(65534, 65535));
        assert!(!is_newer_seq(65535, 0));
    }

    #[test]
    fn drops_out_of_order_and_foreign_peer_while_active() {
        let mut s = Session::new(WATCHDOG_TIMEOUT);
        let p1: SocketAddr = "192.168.1.10:50000".parse().unwrap();
        let p2: SocketAddr = "192.168.1.11:50000".parse().unwrap();
        let t0 = Instant::now();
        let st = GamepadState {
            buttons: 0x1000,
            ..GamepadState::NEUTRAL
        };

        assert_eq!(s.on_input(p1, 10, st, t0), Some(st));
        assert_eq!(s.on_input(p1, 9, st, t0 + Duration::from_millis(5)), None);
        assert_eq!(s.on_input(p1, 10, st, t0 + Duration::from_millis(6)), None);
        assert_eq!(s.on_input(p2, 11, st, t0 + Duration::from_millis(7)), None);
        assert_eq!(s.on_input(p1, 11, st, t0 + Duration::from_millis(8)), Some(st));
    }

    #[test]
    fn disconnect_and_watchdog_reset_session_and_allow_seq_zero_reconnect() {
        let mut s = Session::new(Duration::from_millis(500));
        let p1: SocketAddr = "192.168.1.10:50000".parse().unwrap();
        let p2: SocketAddr = "192.168.1.10:51111".parse().unwrap();
        let t0 = Instant::now();
        let st = GamepadState {
            buttons: 0x2000,
            ..GamepadState::NEUTRAL
        };

        assert_eq!(s.on_input(p1, 42, st, t0), Some(st));
        assert!(!s.on_disconnect(p2));
        assert!(s.on_disconnect(p1));
        assert_eq!(s.active_peer(), None);
        assert_eq!(s.on_input(p2, 0, st, t0 + Duration::from_millis(10)), Some(st));
        assert!(!s.check_watchdog(t0 + Duration::from_millis(499)));
        assert!(s.check_watchdog(t0 + Duration::from_millis(510)));
        assert_eq!(s.active_peer(), None);
        assert_eq!(s.on_input(p1, 0, st, t0 + Duration::from_millis(520)), Some(st));
    }

    #[test]
    fn ping_from_active_peer_refreshes_watchdog_but_foreign_ping_does_not() {
        let mut s = Session::new(Duration::from_millis(500));
        let p1: SocketAddr = "192.168.1.10:50000".parse().unwrap();
        let p2: SocketAddr = "192.168.1.11:50000".parse().unwrap();
        let t0 = Instant::now();
        let st = GamepadState::NEUTRAL;

        assert_eq!(s.on_input(p1, 1, st, t0), Some(st));
        s.on_ping(p2, t0 + Duration::from_millis(400));
        s.on_ping(p1, t0 + Duration::from_millis(300));
        assert!(!s.check_watchdog(t0 + Duration::from_millis(750)));
        assert!(s.check_watchdog(t0 + Duration::from_millis(800)));
    }
}
