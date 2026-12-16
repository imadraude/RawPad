pub const DEFAULT_PORT: u16 = 26760;
pub const MAGIC: u8 = 0x47;
pub const PROTOCOL_VERSION: u8 = 1;
pub const INPUT_PACKET_LEN: usize = 16;
pub const MAX_SERVER_NAME_LEN: usize = 48;

pub const MSG_INPUT_STATE: u8 = 0x11;
pub const MSG_DISCOVER_REQ: u8 = 0x12;
pub const MSG_DISCOVER_ACK: u8 = 0x13;
pub const MSG_PING: u8 = 0x14;
pub const MSG_PONG: u8 = 0x15;
pub const MSG_DISCONNECT: u8 = 0x16;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct GamepadState {
    pub buttons: u16,
    pub left_trigger: u8,
    pub right_trigger: u8,
    pub thumb_lx: i16,
    pub thumb_ly: i16,
    pub thumb_rx: i16,
    pub thumb_ry: i16,
}

impl GamepadState {
    pub const NEUTRAL: Self = Self {
        buttons: 0,
        left_trigger: 0,
        right_trigger: 0,
        thumb_lx: 0,
        thumb_ly: 0,
        thumb_rx: 0,
        thumb_ry: 0,
    };
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Packet {
    InputState { seq: u16, state: GamepadState },
    DiscoverReq { nonce: u16 },
    DiscoverAck { nonce: u16, name: String },
    Ping { client_ts_ms: u32 },
    Pong { client_ts_ms: u32 },
    Disconnect,
}

pub fn decode(buf: &[u8]) -> Option<Packet> {
    if buf.len() < 2 || buf[0] != MAGIC {
        return None;
    }
    let version = buf[1] >> 4;
    if version != PROTOCOL_VERSION {
        return None;
    }
    match buf[1] {
        MSG_INPUT_STATE => {
            if buf.len() != INPUT_PACKET_LEN {
                return None;
            }
            let seq = u16::from_le_bytes([buf[2], buf[3]]);
            let buttons = u16::from_le_bytes([buf[4], buf[5]]);
            let left_trigger = buf[6];
            let right_trigger = buf[7];
            let thumb_lx = i16::from_le_bytes([buf[8], buf[9]]);
            let thumb_ly = i16::from_le_bytes([buf[10], buf[11]]);
            let thumb_rx = i16::from_le_bytes([buf[12], buf[13]]);
            let thumb_ry = i16::from_le_bytes([buf[14], buf[15]]);
            Some(Packet::InputState {
                seq,
                state: GamepadState {
                    buttons,
                    left_trigger,
                    right_trigger,
                    thumb_lx,
                    thumb_ly,
                    thumb_rx,
                    thumb_ry,
                },
            })
        }
        MSG_DISCOVER_REQ => {
            if buf.len() != 4 {
                return None;
            }
            let nonce = u16::from_le_bytes([buf[2], buf[3]]);
            Some(Packet::DiscoverReq { nonce })
        }
        MSG_DISCOVER_ACK => {
            if buf.len() < 5 {
                return None;
            }
            let nonce = u16::from_le_bytes([buf[2], buf[3]]);
            let name_len = buf[4] as usize;
            if name_len > MAX_SERVER_NAME_LEN || buf.len() != 5 + name_len {
                return None;
            }
            let name = std::str::from_utf8(&buf[5..5 + name_len]).ok()?.to_string();
            Some(Packet::DiscoverAck { nonce, name })
        }
        MSG_PING => {
            if buf.len() != 6 {
                return None;
            }
            let client_ts_ms = u32::from_le_bytes([buf[2], buf[3], buf[4], buf[5]]);
            Some(Packet::Ping { client_ts_ms })
        }
        MSG_PONG => {
            if buf.len() != 6 {
                return None;
            }
            let client_ts_ms = u32::from_le_bytes([buf[2], buf[3], buf[4], buf[5]]);
            Some(Packet::Pong { client_ts_ms })
        }
        MSG_DISCONNECT => {
            if buf.len() != 2 {
                return None;
            }
            Some(Packet::Disconnect)
        }
        _ => None,
    }
}

pub fn encode_input_state(seq: u16, state: &GamepadState, out: &mut [u8; 16]) {
    out[0] = MAGIC;
    out[1] = MSG_INPUT_STATE;
    out[2..4].copy_from_slice(&seq.to_le_bytes());
    out[4..6].copy_from_slice(&state.buttons.to_le_bytes());
    out[6] = state.left_trigger;
    out[7] = state.right_trigger;
    out[8..10].copy_from_slice(&state.thumb_lx.to_le_bytes());
    out[10..12].copy_from_slice(&state.thumb_ly.to_le_bytes());
    out[12..14].copy_from_slice(&state.thumb_rx.to_le_bytes());
    out[14..16].copy_from_slice(&state.thumb_ry.to_le_bytes());
}

pub fn encode_discover_req(nonce: u16, out: &mut [u8; 4]) {
    out[0] = MAGIC;
    out[1] = MSG_DISCOVER_REQ;
    out[2..4].copy_from_slice(&nonce.to_le_bytes());
}

pub fn encode_discover_ack(nonce: u16, name: &str, out: &mut [u8; 53]) -> usize {
    let mut end = name.len().min(MAX_SERVER_NAME_LEN);
    while end > 0 && !name.is_char_boundary(end) {
        end -= 1;
    }
    let name_bytes = &name.as_bytes()[..end];
    out[0] = MAGIC;
    out[1] = MSG_DISCOVER_ACK;
    out[2..4].copy_from_slice(&nonce.to_le_bytes());
    out[4] = end as u8;
    out[5..5 + end].copy_from_slice(name_bytes);
    5 + end
}

pub fn encode_ping(client_ts_ms: u32, out: &mut [u8; 6]) {
    out[0] = MAGIC;
    out[1] = MSG_PING;
    out[2..6].copy_from_slice(&client_ts_ms.to_le_bytes());
}

pub fn encode_pong(client_ts_ms: u32, out: &mut [u8; 6]) {
    out[0] = MAGIC;
    out[1] = MSG_PONG;
    out[2..6].copy_from_slice(&client_ts_ms.to_le_bytes());
}

pub fn encode_disconnect(out: &mut [u8; 2]) {
    out[0] = MAGIC;
    out[1] = MSG_DISCONNECT;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn input_state_exact_wire_vector() {
        let state = GamepadState {
            buttons: 0x9105, // DPAD_UP | DPAD_LEFT | LB | A | Y
            left_trigger: 200,
            right_trigger: 255,
            thumb_lx: -32768,
            thumb_ly: 32767,
            thumb_rx: 1234,
            thumb_ry: -5678,
        };
        let mut buf = [0u8; 16];
        encode_input_state(0x1234, &state, &mut buf);
        assert_eq!(
            buf,
            [
                0x47, 0x11, // magic, v1 + INPUT_STATE
                0x34, 0x12, // seq LE
                0x05, 0x91, // buttons LE
                200, 255,   // lt, rt
                0x00, 0x80, // lx = -32768
                0xFF, 0x7F, // ly = 32767
                0xD2, 0x04, // rx = 1234
                0xD2, 0xE9, // ry = -5678
            ]
        );
        assert_eq!(decode(&buf), Some(Packet::InputState { seq: 0x1234, state }));
    }

    #[test]
    fn control_packets_round_trip() {
        let mut req = [0u8; 4];
        encode_discover_req(0xBEEF, &mut req);
        assert_eq!(req, [0x47, 0x12, 0xEF, 0xBE]);
        assert_eq!(decode(&req), Some(Packet::DiscoverReq { nonce: 0xBEEF }));

        let mut ack = [0u8; 53];
        let n = encode_discover_ack(0xBEEF, "MyPC", &mut ack);
        assert_eq!(&ack[..n], &[0x47, 0x13, 0xEF, 0xBE, 4, b'M', b'y', b'P', b'C']);
        assert_eq!(
            decode(&ack[..n]),
            Some(Packet::DiscoverAck {
                nonce: 0xBEEF,
                name: "MyPC".to_string()
            })
        );

        let mut ping = [0u8; 6];
        encode_ping(0x01020304, &mut ping);
        assert_eq!(ping, [0x47, 0x14, 0x04, 0x03, 0x02, 0x01]);
        assert_eq!(decode(&ping), Some(Packet::Ping { client_ts_ms: 0x01020304 }));

        let mut pong = [0u8; 6];
        encode_pong(0x01020304, &mut pong);
        assert_eq!(pong, [0x47, 0x15, 0x04, 0x03, 0x02, 0x01]);
        assert_eq!(decode(&pong), Some(Packet::Pong { client_ts_ms: 0x01020304 }));

        let mut disc = [0u8; 2];
        encode_disconnect(&mut disc);
        assert_eq!(disc, [0x47, 0x16]);
        assert_eq!(decode(&disc), Some(Packet::Disconnect));
    }

    #[test]
    fn discover_ack_truncates_utf8_safely_at_48_bytes() {
        // 30 two-byte UTF-8 chars ('é') = 60 bytes -> safely truncated to 48 bytes (24 chars)
        let long_name = "é".repeat(30);
        let mut ack = [0u8; 53];
        let n = encode_discover_ack(7, &long_name, &mut ack);
        assert_eq!(n, 53);
        assert_eq!(ack[4], 48);
        assert_eq!(
            decode(&ack[..n]),
            Some(Packet::DiscoverAck {
                nonce: 7,
                name: "é".repeat(24)
            })
        );
    }

    #[test]
    fn decode_rejects_malformed_packets() {
        assert_eq!(decode(&[]), None);
        assert_eq!(decode(&[0x47]), None);
        assert_eq!(decode(&[0x00, 0x16]), None);
        assert_eq!(decode(&[0x47, 0x26]), None);
        assert_eq!(decode(&[0x47, 0x11, 0, 0]), None);
        assert_eq!(decode(&[0x47, 0x13, 1, 2, 10, b'a']), None);
        assert_eq!(decode(&[0x47, 0x13, 1, 2, 49]), None);
        assert_eq!(decode(&[0x47, 0x13, 1, 2, 2, 0xFF, 0xFE]), None);
    }
}
