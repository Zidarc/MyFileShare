//! Protocol version 1 without any I/O: keys, sealed frames, messages. The contract is docs/PROTOCOL.md.

use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD as B64};
use ring::{aead, agreement, digest, hkdf, hmac, rand::{SecureRandom, SystemRandom}};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

pub const VERSION: u32 = 1;
const MAX_TEXT: usize = 200_000;
pub const MAX_CHUNK: usize = 256 * 1024;
/// Largest frame we accept: a chunk or a text (up to 4 bytes a character, more if JSON escapes it) plus overhead.
pub const MAX_FRAME: usize = 1024 * 1024;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Role {
    Phone,
    Laptop,
}

impl Role {
    pub fn name(self) -> &'static str {
        match self {
            Role::Phone => "phone",
            Role::Laptop => "laptop",
        }
    }
}

/// Whether a text is short enough for one frame (and for Android's clipboard).
pub fn text_fits(text: &str) -> bool {
    text.chars().count() <= MAX_TEXT && serde_json::to_string(text).is_ok_and(|json| json.len() < MAX_FRAME - 1024)
}

// --- Keys ---

pub fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    SystemRandom::new().fill(&mut bytes).expect("the system has no random numbers");
    bytes
}

/// Shown once in the QR code.
pub fn new_qr_key() -> String {
    B64.encode(random::<16>())
}

/// One half of the key exchange that makes the permanent key, so that key never travels and the QR code is worthless afterwards.
pub struct Exchange {
    private: agreement::EphemeralPrivateKey,
    /// What the other side needs from us.
    pub public: String,
}

impl Exchange {
    pub fn new() -> Exchange {
        let private = agreement::EphemeralPrivateKey::generate(&agreement::ECDH_P256, &SystemRandom::new()).expect("a random key");
        let public = B64.encode(private.compute_public_key().expect("a valid private key"));
        Exchange { private, public }
    }

    /// The permanent key, or `None` if the other half makes no sense.
    pub fn finish(self, qr_key: &str, theirs: &str) -> Option<String> {
        let theirs = agreement::UnparsedPublicKey::new(&agreement::ECDH_P256, B64.decode(theirs).ok()?);
        agreement::agree_ephemeral(self.private, &theirs, |shared| permanent_key(qr_key, shared)).ok()
    }
}

fn permanent_key(qr_key: &str, shared: &[u8]) -> String {
    B64.encode(hkdf::<32>(qr_key.as_bytes(), shared, b"mfs1 pair"))
}

fn hkdf<const N: usize>(salt: &[u8], secret: &[u8], info: &[u8]) -> [u8; N] {
    struct Len(usize);
    impl hkdf::KeyType for Len {
        fn len(&self) -> usize {
            self.0
        }
    }
    let mut out = [0; N];
    let prk = hkdf::Salt::new(hkdf::HKDF_SHA256, salt).extract(secret);
    prk.expand(&[info], Len(N)).and_then(|okm| okm.fill(&mut out)).expect("a valid length");
    out
}

fn sha256(prefix: &str, key: &str) -> digest::Digest {
    digest::digest(&digest::SHA256, format!("{prefix}{key}").as_bytes())
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn room(key: &str) -> String {
    hex(sha256("room:", key).as_ref())
}

pub fn lan_id(key: &str) -> String {
    hex(&sha256("lan:", key).as_ref()[..16])
}

/// `https://<hub>/pair#k=<key>`. Gives back the hub address and the key.
pub fn parse_pair_url(url: &str) -> Option<(String, String)> {
    let (hub, key) = url.trim().split_once("/pair#k=")?;
    let valid = B64.decode(key).is_ok_and(|bytes| bytes.len() == 16);
    (valid && hub.starts_with("http")).then(|| (hub.to_owned(), key.to_owned()))
}

// --- Finding the phone on the Wi-Fi ---

fn probe_code(key: &str, parts: &[&[u8]]) -> [u8; 16] {
    let mut ctx = hmac::Context::with_key(&hmac::Key::new(hmac::HMAC_SHA256, sha256("probe:", key).as_ref()));
    parts.iter().for_each(|part| ctx.update(part));
    ctx.sign().as_ref()[..16].try_into().unwrap()
}

pub fn probe_ask(key: &str, nonce: &[u8; 16]) -> Vec<u8> {
    [b"MFS?".as_slice(), nonce, &probe_code(key, &[b"?", nonce])].concat()
}

/// The nonce, if the question is for this pairing.
pub fn check_probe_ask(key: &str, packet: &[u8]) -> Option<[u8; 16]> {
    let nonce: [u8; 16] = packet.get(4..20)?.try_into().ok()?;
    (packet == probe_ask(key, &nonce)).then_some(nonce)
}

pub fn probe_answer(key: &str, nonce: &[u8; 16], port: u16) -> Vec<u8> {
    let port = port.to_be_bytes();
    [b"MFS!".as_slice(), &port, &probe_code(key, &[b"!", nonce, &port])].concat()
}

/// The phone's port, if the answer is genuine.
pub fn check_probe_answer(key: &str, nonce: &[u8; 16], packet: &[u8]) -> Option<u16> {
    let port = u16::from_be_bytes(packet.get(4..6)?.try_into().ok()?);
    (packet == probe_answer(key, nonce, port)).then_some(port)
}

// --- Session ---

#[derive(Serialize, Deserialize)]
pub struct Hello {
    pub v: u32,
    n: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<String>,
}

impl Hello {
    pub fn frame(nonce: &[u8; 16], id: Option<String>) -> Vec<u8> {
        let hello = Hello { v: VERSION, n: B64.encode(nonce), id };
        [&[0], serde_json::to_vec(&hello).expect("plain data").as_slice()].concat()
    }

    pub fn parse(frame: &[u8]) -> Option<Hello> {
        serde_json::from_slice(frame.strip_prefix(&[0])?).ok()
    }

    pub fn nonce(&self) -> Option<[u8; 16]> {
        B64.decode(&self.n).ok()?.try_into().ok()
    }
}

const TAG: usize = 4;
const HEADER: usize = 1 + TAG;

/// Fresh keys for one connection: one half seals what we send, the other opens what we get.
pub fn session(key: &str, role: Role, mine: &[u8; 16], theirs: &[u8; 16]) -> (Sealer, Opener) {
    let (phone, laptop) = if role == Role::Phone { (mine, theirs) } else { (theirs, mine) };
    let out: [u8; 32 + 32 + TAG] = hkdf(&[phone.as_slice(), laptop].concat(), key.as_bytes(), b"mfs1");
    let half = |bytes: &[u8]| Half {
        key: aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, bytes).expect("32 bytes")),
        tag: out[64..].try_into().unwrap(),
        counter: 0,
    };
    let (from_phone, from_laptop) = (half(&out[..32]), half(&out[32..64]));
    match role {
        Role::Phone => (Sealer(from_phone), Opener(from_laptop)),
        Role::Laptop => (Sealer(from_laptop), Opener(from_phone)),
    }
}

struct Half {
    key: aead::LessSafeKey,
    tag: [u8; TAG],
    counter: u64,
}

impl Half {
    /// Never repeats for a key: the counter only goes up and every session has its own keys.
    fn next_nonce(&mut self) -> aead::Nonce {
        let mut nonce = [0; 12];
        nonce[4..].copy_from_slice(&self.counter.to_be_bytes());
        self.counter += 1;
        aead::Nonce::assume_unique_for_key(nonce)
    }
}

pub struct Sealer(Half);
pub struct Opener(Half);

/// A frame that carries our session's tag but doesn't open: the link can't be trusted any more.
#[derive(Debug, PartialEq)]
pub struct Broken;

impl Sealer {
    pub fn seal(&mut self, plain: &Plain) -> Vec<u8> {
        let mut frame = Vec::with_capacity(HEADER + plain.size_hint() + aead::AES_256_GCM.tag_len());
        frame.push(1);
        frame.extend_from_slice(&self.0.tag);
        plain.write(&mut frame);
        let nonce = self.0.next_nonce();
        let tag = self.0.key.seal_in_place_separate_tag(nonce, aead::Aad::empty(), &mut frame[HEADER..]).expect("not that long");
        frame.extend_from_slice(tag.as_ref());
        frame
    }
}

impl Opener {
    /// `None`: the frame is left over from an older session, ignore it.
    pub fn open(&mut self, mut frame: Vec<u8>) -> Result<Option<Vec<u8>>, Broken> {
        if frame.len() < HEADER || frame[0] != 1 || frame[1..HEADER] != self.0.tag {
            return Ok(None);
        }
        let nonce = self.0.next_nonce();
        let plain = self.0.key.open_within(nonce, aead::Aad::empty(), &mut frame, HEADER..).map_err(|_| Broken)?;
        let len = plain.len();
        frame.truncate(len);
        Ok(Some(frame))
    }
}

// --- What travels inside a sealed frame ---

#[derive(Clone, Debug, PartialEq)]
pub enum Plain {
    Msg(Msg),
    Chunk { id: Uuid, offset: u64, data: Vec<u8> },
}

const CHUNK_HEADER: usize = 1 + 16 + 8;

impl Plain {
    fn size_hint(&self) -> usize {
        match self {
            Plain::Msg(_) => 256,
            Plain::Chunk { data, .. } => CHUNK_HEADER + data.len(),
        }
    }

    fn write(&self, out: &mut Vec<u8>) {
        match self {
            Plain::Msg(msg) => {
                out.push(0);
                serde_json::to_writer(out, msg).expect("plain data");
            }
            Plain::Chunk { id, offset, data } => {
                out.push(1);
                out.extend_from_slice(id.as_bytes());
                out.extend_from_slice(&offset.to_be_bytes());
                out.extend_from_slice(data);
            }
        }
    }

    /// `None` for anything we don't know: a newer version may say more than we understand.
    pub fn read(mut bytes: Vec<u8>) -> Option<Plain> {
        match *bytes.first()? {
            0 => serde_json::from_slice(&bytes[1..]).ok().map(Plain::Msg),
            1 if bytes.len() >= CHUNK_HEADER => {
                let id = Uuid::from_slice(&bytes[1..17]).ok()?;
                let offset = u64::from_be_bytes(bytes[17..CHUNK_HEADER].try_into().ok()?);
                bytes.drain(..CHUNK_HEADER);
                Some(Plain::Chunk { id, offset, data: bytes })
            }
            _ => None,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "t", rename_all = "lowercase")]
pub enum Msg {
    Info(Info),
    Clip { id: Uuid, text: String },
    Text { id: Uuid, text: String },
    File(Offer),
    Go { id: Uuid, at: u64 },
    Ack { id: Uuid, at: u64 },
    Done { id: Uuid },
    Stop { id: Uuid, why: Why },
    Want { id: Uuid },
    Pair { r#pub: String },
    Paired { r#pub: String },
    Bye,
    Ping,
    Pong,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Info {
    pub name: String,
    pub os: String,
    pub app: String,
    pub metered: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub port: Option<u16>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub ips: Vec<std::net::Ipv4Addr>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Offer {
    pub id: Uuid,
    pub name: String,
    pub size: u64,
    #[serde(default, skip_serializing_if = "is_false")]
    pub resume: bool,
    #[serde(default, skip_serializing_if = "is_false")]
    pub clip: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub batch: Option<Uuid>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub count: Option<usize>,
}

fn is_false(value: &bool) -> bool {
    !value
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Why {
    #[serde(rename = "cancelled")]
    Cancelled,
    #[serde(rename = "no space")]
    NoSpace,
    #[serde(rename = "gone")]
    Gone,
    /// The file was edited after it was added.
    #[serde(rename = "changed")]
    Changed,
    #[serde(rename = "failed", other)]
    Failed,
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    fn vectors() -> Value {
        serde_json::from_str(include_str!("../../../../../docs/protocol-vectors.json")).unwrap()
    }
    fn unhex(value: &Value) -> Vec<u8> {
        let text = value.as_str().unwrap();
        (0..text.len()).step_by(2).map(|i| u8::from_str_radix(&text[i..i + 2], 16).unwrap()).collect()
    }
    fn nonce(value: &Value) -> [u8; 16] {
        B64.decode(value.as_str().unwrap()).unwrap().try_into().unwrap()
    }

    #[test]
    fn keys_match_the_vectors() {
        let v = vectors();
        let key = v["key"].as_str().unwrap();
        assert_eq!(room(key), v["room"]);
        assert_eq!(lan_id(key), v["lanId"]);
        assert_eq!(new_qr_key().len(), 22);
    }

    #[test]
    fn both_sides_work_out_the_same_permanent_key() {
        let v = vectors();
        assert_eq!(permanent_key(v["key"].as_str().unwrap(), &unhex(&v["pairing"]["shared"])), v["pairing"]["key"]);
        let (phone, laptop) = (Exchange::new(), Exchange::new());
        let (for_laptop, for_phone) = (phone.public.clone(), laptop.public.clone());
        let key = phone.finish("qr", &for_phone).unwrap();
        assert_eq!(key.len(), 43);
        assert_eq!(laptop.finish("qr", &for_laptop), Some(key));
        assert_eq!(Exchange::new().finish("qr", "AAAA"), None);
    }

    #[test]
    fn frames_match_the_vectors() {
        let v = vectors();
        let (key, phone, laptop) = (v["key"].as_str().unwrap(), nonce(&v["phoneNonce"]), nonce(&v["laptopNonce"]));
        let mut from_phone = session(key, Role::Phone, &phone, &laptop);
        let mut from_laptop = session(key, Role::Laptop, &laptop, &phone);
        for f in v["frames"].as_array().unwrap() {
            let (sender, receiver) =
                if f["from"] == "phone" { (&mut from_phone.0, &mut from_laptop.1) } else { (&mut from_laptop.0, &mut from_phone.1) };
            let plain = Plain::read(unhex(&f["plain"])).expect("a known message");
            let frame = sender.seal(&plain);
            assert_eq!(hex(&frame), f["frame"]);
            assert_eq!(receiver.open(frame).unwrap(), Some(unhex(&f["plain"])));
        }
    }

    #[test]
    fn chunks_and_probes_match_the_vectors() {
        let v = vectors();
        let (c, p, key) = (&v["chunk"], &v["probe"], v["key"].as_str().unwrap());
        let chunk = Plain::Chunk { id: c["id"].as_str().unwrap().parse().unwrap(), offset: c["offset"].as_u64().unwrap(), data: unhex(&c["data"]) };
        let mut bytes = Vec::new();
        chunk.write(&mut bytes);
        assert_eq!(bytes, unhex(&c["bytes"]));
        assert_eq!(Plain::read(bytes), Some(chunk));

        let nonce: [u8; 16] = unhex(&p["nonce"]).try_into().unwrap();
        let port = p["port"].as_u64().unwrap() as u16;
        assert_eq!(probe_ask(key, &nonce), unhex(&p["ask"]));
        assert_eq!(probe_answer(key, &nonce, port), unhex(&p["answer"]));
        assert_eq!(check_probe_ask(key, &unhex(&p["ask"])), Some(nonce));
        assert_eq!(check_probe_ask("another key", &unhex(&p["ask"])), None);
        assert_eq!(check_probe_answer(key, &nonce, &unhex(&p["answer"])), Some(port));
        assert_eq!(check_probe_answer(key, &[0; 16], &unhex(&p["answer"])), None);
        assert_eq!(check_probe_ask(key, b"MFS?"), None);
    }

    #[test]
    fn changed_replayed_and_foreign_frames_do_not_open() {
        let (a, b) = (random(), random());
        let (mut seal, _) = session("k", Role::Phone, &a, &b);
        let (_, mut open) = session("k", Role::Laptop, &b, &a);
        let ping = Plain::Msg(Msg::Ping);
        let first = seal.seal(&ping);
        assert!(open.open(first.clone()).unwrap().is_some());
        assert_eq!(open.open(first), Err(Broken), "replayed");

        let (mut seal, _) = session("k", Role::Phone, &a, &b);
        let (_, mut open) = session("k", Role::Laptop, &b, &a);
        let mut bent = seal.seal(&ping);
        *bent.last_mut().unwrap() ^= 1;
        assert_eq!(open.open(bent), Err(Broken), "changed");

        let (mut old, _) = session("k", Role::Phone, &random(), &b);
        assert_eq!(open.open(old.seal(&ping)), Ok(None), "from an older session");
        assert_eq!(open.open(vec![1, 2]), Ok(None), "too short");
    }

    #[test]
    fn unknown_messages_are_ignored_and_unknown_reasons_mean_failed() {
        assert_eq!(Plain::read(b"\0{\"t\":\"dance\"}".to_vec()), None);
        assert_eq!(Plain::read(vec![]), None);
        assert_eq!(Plain::read(vec![7, 7]), None);
        let id = Uuid::new_v4();
        let stop = format!("\0{{\"t\":\"stop\",\"id\":\"{id}\",\"why\":\"moon phase\",\"extra\":1}}");
        assert_eq!(Plain::read(stop.into_bytes()), Some(Plain::Msg(Msg::Stop { id, why: Why::Failed })));
    }

    #[test]
    fn pairing_links() {
        let key = new_qr_key();
        assert_eq!(parse_pair_url(&format!("https://hub.example/pair#k={key}")), Some(("https://hub.example".into(), key)));
        assert_eq!(parse_pair_url("https://hub.example/pair#k=short"), None);
        assert_eq!(parse_pair_url("https://example.com"), None);
    }
}
