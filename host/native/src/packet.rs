//! UDP motion packet: layout, encryption and decryption.
//!
//! Layout and nonce are specified in `docs/PROTOCOL.md`, section "Motion over UDP".

use chacha20poly1305::aead::{AeadInOut, KeyInit};
use chacha20poly1305::{ChaCha20Poly1305, Nonce, Tag};

pub const PACKET_LEN: usize = 52;
pub const HEADER_LEN: usize = 12;
const PAYLOAD_LEN: usize = 24;
const PAYLOAD_END: usize = HEADER_LEN + PAYLOAD_LEN;

const VERSION: u8 = 1;
const KIND_MOTION: u8 = 1;
const DIRECTION_APP_TO_HOST: u32 = 1;

/// Clear part of a packet, authenticated but not encrypted.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Header {
    pub session_id: u32,
    pub seq: u32,
}

/// Running totals since session start, in 1/256 dp.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Motion {
    pub time_us: u64,
    pub x: i32,
    pub y: i32,
    pub scroll_x: i32,
    pub scroll_y: i32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PacketError {
    /// Wrong size, version or kind.
    Malformed,
    /// Tag check failed: wrong key, modified or forged packet.
    Auth,
}

/// Reads the header. Cheap, so unknown sessions are dropped before any crypto.
pub fn parse_header(buf: &[u8]) -> Result<Header, PacketError> {
    if buf.len() != PACKET_LEN || buf[0] != VERSION || buf[1] != KIND_MOTION {
        return Err(PacketError::Malformed);
    }
    Ok(Header {
        session_id: u32::from_be_bytes([buf[4], buf[5], buf[6], buf[7]]),
        seq: u32::from_be_bytes([buf[8], buf[9], buf[10], buf[11]]),
    })
}

/// ChaCha20-Poly1305 with the session key.
pub struct Cipher(ChaCha20Poly1305);

impl Cipher {
    pub fn new(key: &[u8; 32]) -> Self {
        Self(ChaCha20Poly1305::new(&(*key).into()))
    }

    /// Decrypts a packet whose header was read with [`parse_header`].
    pub fn open(&self, buf: &[u8], header: &Header) -> Result<Motion, PacketError> {
        let mut payload = [0u8; PAYLOAD_LEN];
        payload.copy_from_slice(&buf[HEADER_LEN..PAYLOAD_END]);
        let tag = Tag::try_from(&buf[PAYLOAD_END..]).map_err(|_| PacketError::Malformed)?;
        self.0
            .decrypt_inout_detached(
                &nonce(DIRECTION_APP_TO_HOST, header.seq),
                &buf[..HEADER_LEN],
                payload.as_mut_slice().into(),
                &tag,
            )
            .map_err(|_| PacketError::Auth)?;
        Ok(decode(&payload))
    }

    /// Builds an encrypted packet as the app sends it. Used by tests and tools.
    pub fn seal(&self, session_id: u32, seq: u32, motion: &Motion) -> [u8; PACKET_LEN] {
        let mut packet = [0u8; PACKET_LEN];
        packet[0] = VERSION;
        packet[1] = KIND_MOTION;
        packet[4..8].copy_from_slice(&session_id.to_be_bytes());
        packet[8..12].copy_from_slice(&seq.to_be_bytes());
        let (header, rest) = packet.split_at_mut(HEADER_LEN);
        let (payload, tag_out) = rest.split_at_mut(PAYLOAD_LEN);
        payload.copy_from_slice(&encode(motion));
        let tag = self
            .0
            .encrypt_inout_detached(&nonce(DIRECTION_APP_TO_HOST, seq), header, payload.into())
            .expect("payload length is fixed and valid");
        tag_out.copy_from_slice(&tag);
        packet
    }
}

fn nonce(direction: u32, seq: u32) -> Nonce {
    let mut n = [0u8; 12];
    n[0..4].copy_from_slice(&direction.to_be_bytes());
    n[8..12].copy_from_slice(&seq.to_be_bytes());
    n.into()
}

fn decode(p: &[u8; PAYLOAD_LEN]) -> Motion {
    let i32_at = |o: usize| i32::from_be_bytes([p[o], p[o + 1], p[o + 2], p[o + 3]]);
    let mut time = [0u8; 8];
    time.copy_from_slice(&p[0..8]);
    Motion {
        time_us: u64::from_be_bytes(time),
        x: i32_at(8),
        y: i32_at(12),
        scroll_x: i32_at(16),
        scroll_y: i32_at(20),
    }
}

fn encode(m: &Motion) -> [u8; PAYLOAD_LEN] {
    let mut p = [0u8; PAYLOAD_LEN];
    p[0..8].copy_from_slice(&m.time_us.to_be_bytes());
    p[8..12].copy_from_slice(&m.x.to_be_bytes());
    p[12..16].copy_from_slice(&m.y.to_be_bytes());
    p[16..20].copy_from_slice(&m.scroll_x.to_be_bytes());
    p[20..24].copy_from_slice(&m.scroll_y.to_be_bytes());
    p
}

#[cfg(test)]
mod tests {
    use super::*;

    fn key() -> [u8; 32] {
        core::array::from_fn(|i| i as u8)
    }

    fn sample() -> Motion {
        Motion {
            time_us: 1_000_000,
            x: 2560,
            y: -1280,
            scroll_x: 0,
            scroll_y: 0,
        }
    }

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn matches_spec_test_vector() {
        let packet = Cipher::new(&key()).seal(0x0102_0304, 1, &sample());
        assert_eq!(
            hex(&packet),
            "010100000102030400000001e10ae50fffdb354439cfa96c5b1f73133fad60bc6cb02f37d03d972d61beb468f6e59d4ab6350dd8"
        );
    }

    #[test]
    fn round_trip() {
        let cipher = Cipher::new(&key());
        let packet = cipher.seal(7, 42, &sample());
        let header = parse_header(&packet).unwrap();
        assert_eq!(
            header,
            Header {
                session_id: 7,
                seq: 42
            }
        );
        assert_eq!(cipher.open(&packet, &header), Ok(sample()));
    }

    #[test]
    fn rejects_modified_header_and_payload() {
        let cipher = Cipher::new(&key());
        for index in [8, 20, PACKET_LEN - 1] {
            let mut packet = cipher.seal(7, 42, &sample());
            packet[index] ^= 1;
            let header = parse_header(&packet).unwrap();
            assert_eq!(cipher.open(&packet, &header), Err(PacketError::Auth));
        }
    }

    #[test]
    fn rejects_wrong_key() {
        let packet = Cipher::new(&key()).seal(7, 1, &sample());
        let header = parse_header(&packet).unwrap();
        assert_eq!(
            Cipher::new(&[9; 32]).open(&packet, &header),
            Err(PacketError::Auth)
        );
    }

    #[test]
    fn rejects_malformed() {
        let packet = Cipher::new(&key()).seal(7, 1, &sample());
        assert_eq!(parse_header(&packet[..51]), Err(PacketError::Malformed));
        let mut wrong_version = packet;
        wrong_version[0] = 2;
        assert_eq!(parse_header(&wrong_version), Err(PacketError::Malformed));
    }
}
