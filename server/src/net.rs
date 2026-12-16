use std::io;
use std::net::UdpSocket;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use crate::protocol::{decode, encode_discover_ack, encode_pong, Packet};
use crate::session::Session;
use crate::sink::GamepadSink;

pub struct ServerConfig {
    pub port: u16,
    pub name: String,
    pub watchdog_timeout: Duration,
}

const WSAEMSGSIZE: i32 = 10040;

pub(crate) fn is_ignorable_recv_error(err: &io::Error) -> bool {
    matches!(
        err.kind(),
        io::ErrorKind::WouldBlock
            | io::ErrorKind::TimedOut
            | io::ErrorKind::Interrupted
            | io::ErrorKind::ConnectionReset
    ) || err.raw_os_error() == Some(WSAEMSGSIZE)
}

pub fn run_loop<S: GamepadSink>(
    socket: UdpSocket,
    config: &ServerConfig,
    sink: &mut S,
    running: &AtomicBool,
) -> io::Result<()> {
    socket.set_read_timeout(Some(Duration::from_millis(50)))?;

    let mut session = Session::new(config.watchdog_timeout);
    let mut recv_buf = [0u8; 64];
    let mut ack_buf = [0u8; 53];
    let mut pong_buf = [0u8; 6];

    while running.load(Ordering::Relaxed) {
        match socket.recv_from(&mut recv_buf) {
            Ok((len, peer)) => {
                let now = Instant::now();
                if let Some(packet) = decode(&recv_buf[..len]) {
                    match packet {
                        Packet::InputState { seq, state } => {
                            let prev_peer = session.active_peer();
                            if let Some(applied) = session.on_input(peer, seq, state, now) {
                                if prev_peer != Some(peer) {
                                    println!("[session] client connected: {peer}");
                                }
                                if let Err(err) = sink.apply(&applied) {
                                    eprintln!("[sink] update error: {err}");
                                }
                            }
                        }
                        Packet::DiscoverReq { nonce } => {
                            let n = encode_discover_ack(nonce, &config.name, &mut ack_buf);
                            let _ = socket.send_to(&ack_buf[..n], peer);
                        }
                        Packet::Ping { client_ts_ms } => {
                            session.on_ping(peer, now);
                            encode_pong(client_ts_ms, &mut pong_buf);
                            let _ = socket.send_to(&pong_buf, peer);
                        }
                        Packet::Disconnect => {
                            if session.on_disconnect(peer) {
                                println!("[session] client disconnected: {peer}");
                                let _ = sink.reset();
                            }
                        }
                        Packet::DiscoverAck { .. } | Packet::Pong { .. } => {}
                    }
                }
            }
            Err(err) if is_ignorable_recv_error(&err) => {}
            Err(err) => {
                let _ = sink.reset();
                return Err(err);
            }
        }

        if session.check_watchdog(Instant::now()) {
            println!("[session] watchdog timeout: connection lost, resetting controller to neutral");
            let _ = sink.reset();
        }
    }

    let _ = sink.reset();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::{
        decode, encode_disconnect, encode_discover_req, encode_input_state, encode_ping,
        GamepadState, Packet,
    };
    use std::sync::atomic::Ordering;
    use std::sync::{Arc, Mutex};
    use std::thread;

    #[derive(Default, Clone)]
    struct MockSink {
        states: Arc<Mutex<Vec<GamepadState>>>,
        resets: Arc<Mutex<usize>>,
    }

    impl GamepadSink for MockSink {
        fn apply(&mut self, state: &GamepadState) -> Result<(), String> {
            self.states.lock().unwrap().push(*state);
            Ok(())
        }

        fn reset(&mut self) -> Result<(), String> {
            *self.resets.lock().unwrap() += 1;
            Ok(())
        }
    }

    #[test]
    fn loopback_handles_discovery_ping_input_garbage_and_watchdog() {
        let server_sock = UdpSocket::bind("127.0.0.1:0").unwrap();
        let server_addr = server_sock.local_addr().unwrap();
        let config = ServerConfig {
            port: server_addr.port(),
            name: "TestPC".to_string(),
            watchdog_timeout: Duration::from_millis(120),
        };

        let running = Arc::new(AtomicBool::new(true));
        let running_bg = Arc::clone(&running);
        let sink = MockSink::default();
        let mut sink_bg = sink.clone();

        let handle = thread::spawn(move || {
            run_loop(server_sock, &config, &mut sink_bg, &running_bg).unwrap();
        });

        let client = UdpSocket::bind("127.0.0.1:0").unwrap();
        client
            .set_read_timeout(Some(Duration::from_millis(500)))
            .unwrap();

        // 1. Discovery
        let mut req = [0u8; 4];
        encode_discover_req(0x4242, &mut req);
        client.send_to(&req, server_addr).unwrap();
        let mut resp = [0u8; 64];
        let (n, _) = client.recv_from(&mut resp).unwrap();
        assert_eq!(
            decode(&resp[..n]),
            Some(Packet::DiscoverAck {
                nonce: 0x4242,
                name: "TestPC".to_string()
            })
        );

        // 2. Ping -> Pong
        let mut ping = [0u8; 6];
        encode_ping(999, &mut ping);
        client.send_to(&ping, server_addr).unwrap();
        let (n, _) = client.recv_from(&mut resp).unwrap();
        assert_eq!(decode(&resp[..n]), Some(Packet::Pong { client_ts_ms: 999 }));

        // 3. Garbage packet + oversized (>64B) packet do not crash server
        client.send_to(&[0xDE, 0xAD, 0xBE, 0xEF], server_addr).unwrap();
        client.send_to(&[0xAB; 128], server_addr).unwrap();

        // 4. Input state reaches sink
        let expected = GamepadState {
            buttons: 0x1000,
            left_trigger: 255,
            ..GamepadState::NEUTRAL
        };
        let mut input = [0u8; 16];
        encode_input_state(1, &expected, &mut input);
        client.send_to(&input, server_addr).unwrap();

        // Wait briefly for delivery
        thread::sleep(Duration::from_millis(30));
        assert_eq!(*sink.states.lock().unwrap(), vec![expected]);

        // 5. Watchdog fires after >120 ms silence
        thread::sleep(Duration::from_millis(180));
        let resets_after_watchdog = *sink.resets.lock().unwrap();
        assert!(
            resets_after_watchdog >= 1,
            "expected watchdog reset, got {resets_after_watchdog}"
        );

        // 6. Reconnect + explicit DISCONNECT triggers reset
        encode_input_state(0, &expected, &mut input);
        client.send_to(&input, server_addr).unwrap();
        let mut disc = [0u8; 2];
        encode_disconnect(&mut disc);
        client.send_to(&disc, server_addr).unwrap();
        thread::sleep(Duration::from_millis(40));
        assert!(*sink.resets.lock().unwrap() > resets_after_watchdog);

        // 7. Clean shutdown
        running.store(false, Ordering::Relaxed);
        handle.join().unwrap();
    }

    #[test]
    fn ignores_transient_and_wsaemsgsize_recv_errors() {
        assert!(is_ignorable_recv_error(&io::Error::from(io::ErrorKind::WouldBlock)));
        assert!(is_ignorable_recv_error(&io::Error::from(io::ErrorKind::TimedOut)));
        assert!(is_ignorable_recv_error(&io::Error::from(io::ErrorKind::Interrupted)));
        assert!(is_ignorable_recv_error(&io::Error::from(io::ErrorKind::ConnectionReset)));
        assert!(is_ignorable_recv_error(&io::Error::from_raw_os_error(10040)));
        assert!(!is_ignorable_recv_error(&io::Error::from(io::ErrorKind::PermissionDenied)));
    }
}
