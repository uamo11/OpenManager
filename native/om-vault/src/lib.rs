//! OpenManager Vault (`.om4`): files encrypted in independent 64 KB chunks with
//! XChaCha20-Poly1305, so any byte range can be read back (and a video seeked) without
//! decrypting the rest, and without a decrypted copy ever touching storage.
//!
//! Keys: password or PIN → Argon2id → KEK, which wraps the vault's random master key
//! (`vault.cfg`); each file has its own random key, wrapped by the master key in its header.
//! Changing the password re-wraps the master key only; a fingerprint unlock wraps the master
//! key with Android Keystore (Java side) and hands it to [`Session::from_master_key`].
//!
//! `.om4` layout (little endian):
//! ```text
//! core (160 bytes, AAD of everything else)
//!   0  magic "OM4VAULT"        8
//!   8  version u16, flags u16  4   flags bit 0: has a thumbnail
//!  12  chunk size u32          4   65536
//!  16  Argon2id m KiB, t, p    12  the vault's parameters, for reference
//!  28  salt                    16
//!  44  vault id                16
//!  60  nonce prefix            16  chunk nonce = prefix ‖ index u64
//!  76  original size u64       8
//!  84  key nonce               24
//! 108  wrapped file key        48  file key sealed by the master key, AAD = bytes 0..84
//! 156  thumbnail length u32    4   sealed length (0: none)
//! meta  nonce 24 + sealed 1024 + 16: u16 length ‖ JSON {name, mime, size} ‖ zero padding
//!       (a fixed size, so renaming rewrites it in place with a fresh nonce)
//! thumb nonce 24 + sealed bytes (when present)
//! data  chunks: sealed (≤ 64 KB + 16), AAD = core ‖ index u64 ‖ last u8
//! ```
//!
//! A thumbnail taken again bigger than the room of the one inside (the room cannot grow: every
//! chunk authenticates its length) goes to `.thumbs/<file name>` next to it:
//! `"OM4THMB1" ‖ nonce 24 ‖ sealed`, sealed by the file's own key with AAD = core[..156] ‖
//! "thumb-hq", so it only opens with that very file. It is read before the one inside.

pub mod jni_api;

use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::os::unix::fs::FileExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use zeroize::{Zeroize, Zeroizing};

pub const MAGIC: &[u8; 8] = b"OM4VAULT";
pub const CFG_MAGIC: &[u8; 8] = b"OMVAULTC";
pub const VERSION: u16 = 1;
pub const CHUNK: usize = 64 * 1024;
pub const TAG: usize = 16;
pub const CORE: usize = 160;
pub const META_PLAIN: usize = 1024;
pub const META_BLOCK: usize = 24 + META_PLAIN + TAG;
const FLAG_THUMB: u16 = 1;
pub const THUMB_MAGIC: &[u8; 8] = b"OM4THMB1";
pub const THUMB_DIR: &str = ".thumbs";

/// Where the bigger thumbnail of `path` is kept (see the layout above).
pub fn thumb_sidecar(path: &Path) -> PathBuf {
    let name = path.file_name().map(|n| n.to_os_string()).unwrap_or_default();
    path.parent().unwrap_or(Path::new(".")).join(THUMB_DIR).join(name)
}

/// Argon2id cost: 64 MiB, 3 passes, 1 lane (about half a second on a recent phone).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct KdfParams {
    pub m_kib: u32,
    pub t: u32,
    pub p: u32,
}

impl Default for KdfParams {
    fn default() -> Self {
        KdfParams { m_kib: 64 * 1024, t: 3, p: 1 }
    }
}

#[derive(Debug)]
pub enum VaultError {
    /// Wrong password, PIN or key (or a config that was tampered with).
    WrongSecret,
    /// Not a vault file, damaged or altered (an authentication tag did not match).
    Corrupt(String),
    /// The file belongs to another vault.
    OtherVault,
    Exists,
    Cancelled,
    Io(io::Error),
}

impl From<io::Error> for VaultError {
    fn from(e: io::Error) -> Self {
        VaultError::Io(e)
    }
}

impl std::fmt::Display for VaultError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            VaultError::WrongSecret => write!(f, "wrong secret"),
            VaultError::Corrupt(m) => write!(f, "damaged vault file: {m}"),
            VaultError::OtherVault => write!(f, "file of another vault"),
            VaultError::Exists => write!(f, "already exists"),
            VaultError::Cancelled => write!(f, "cancelled"),
            VaultError::Io(e) => write!(f, "{e}"),
        }
    }
}

impl VaultError {
    /// Code for Java: 0 ok, 1 wrong secret, 2 corrupt, 3 other vault, 4 exists, 5 cancelled, 6 I/O.
    pub fn code(&self) -> i32 {
        match self {
            VaultError::WrongSecret => 1,
            VaultError::Corrupt(_) => 2,
            VaultError::OtherVault => 3,
            VaultError::Exists => 4,
            VaultError::Cancelled => 5,
            VaultError::Io(_) => 6,
        }
    }
}

pub type Result<T> = std::result::Result<T, VaultError>;

pub fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    getrandom::getrandom(&mut b).expect("system random source");
    b
}

fn u16_at(b: &[u8], o: usize) -> u16 {
    u16::from_le_bytes([b[o], b[o + 1]])
}
fn u32_at(b: &[u8], o: usize) -> u32 {
    u32::from_le_bytes(b[o..o + 4].try_into().unwrap())
}
fn u64_at(b: &[u8], o: usize) -> u64 {
    u64::from_le_bytes(b[o..o + 8].try_into().unwrap())
}

fn seal(key: &[u8; 32], nonce: &[u8; 24], plain: &[u8], aad: &[u8]) -> Vec<u8> {
    XChaCha20Poly1305::new(key.into())
        .encrypt(XNonce::from_slice(nonce), Payload { msg: plain, aad })
        .expect("XChaCha20-Poly1305 seal")
}

fn open(key: &[u8; 32], nonce: &[u8], sealed: &[u8], aad: &[u8]) -> Option<Zeroizing<Vec<u8>>> {
    XChaCha20Poly1305::new(key.into())
        .decrypt(XNonce::from_slice(nonce), Payload { msg: sealed, aad })
        .ok()
        .map(Zeroizing::new)
}

fn derive_kek(secret: &[u8], salt: &[u8; 16], p: KdfParams) -> Zeroizing<[u8; 32]> {
    let params = argon2::Params::new(p.m_kib, p.t, p.p, Some(32)).expect("Argon2 parameters");
    let argon = argon2::Argon2::new(argon2::Algorithm::Argon2id, argon2::Version::V0x13, params);
    let mut out = Zeroizing::new([0u8; 32]);
    argon.hash_password_into(secret, salt, out.as_mut()).expect("Argon2id");
    out
}

/// `vault.cfg`: magic 8, version u16, m t p u32, salt 16, vault id 16, nonce 24, sealed master
/// key 48 (AAD: everything before the nonce), then a check sealed by the master key itself
/// (nonce 24 + 30), so a key coming back from the fingerprint path can be verified.
const CFG_PLAIN_HEAD: usize = 8 + 2 + 12 + 16 + 16;
const CFG_CHECK: &[u8; 14] = b"om-vault-check";
const CFG_CHECK_AT: usize = CFG_PLAIN_HEAD + 24 + 48;
const CFG_LEN: usize = CFG_CHECK_AT + 24 + CFG_CHECK.len() + TAG;

fn cfg_bytes(p: KdfParams, salt: &[u8; 16], vault_id: &[u8; 16], kek: &[u8; 32], mk: &[u8; 32]) -> Vec<u8> {
    let mut b = Vec::with_capacity(CFG_LEN);
    b.extend_from_slice(CFG_MAGIC);
    b.extend_from_slice(&VERSION.to_le_bytes());
    b.extend_from_slice(&p.m_kib.to_le_bytes());
    b.extend_from_slice(&p.t.to_le_bytes());
    b.extend_from_slice(&p.p.to_le_bytes());
    b.extend_from_slice(salt);
    b.extend_from_slice(vault_id);
    let nonce: [u8; 24] = random();
    let sealed = seal(kek, &nonce, mk, &b);
    b.extend_from_slice(&nonce);
    b.extend_from_slice(&sealed);
    let check_nonce: [u8; 24] = random();
    let check = seal(mk, &check_nonce, CFG_CHECK, vault_id);
    b.extend_from_slice(&check_nonce);
    b.extend_from_slice(&check);
    b
}

fn write_atomic(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let tmp = path.with_extension("tmp");
    {
        let mut f = File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
    }
    fs::rename(&tmp, path)
}

struct Cfg {
    params: KdfParams,
    salt: [u8; 16],
    vault_id: [u8; 16],
    bytes: Vec<u8>,
}

fn read_cfg(path: &Path) -> Result<Cfg> {
    let bytes = fs::read(path)?;
    if bytes.len() != CFG_LEN || &bytes[..8] != CFG_MAGIC || u16_at(&bytes, 8) != VERSION {
        return Err(VaultError::Corrupt("vault.cfg".into()));
    }
    let params = KdfParams { m_kib: u32_at(&bytes, 10), t: u32_at(&bytes, 14), p: u32_at(&bytes, 18) };
    if params.m_kib < 8 || params.m_kib > 1 << 22 || params.t == 0 || params.t > 64 || params.p == 0 || params.p > 16 {
        return Err(VaultError::Corrupt("vault.cfg parameters".into()));
    }
    Ok(Cfg {
        params,
        salt: bytes[22..38].try_into().unwrap(),
        vault_id: bytes[38..54].try_into().unwrap(),
        bytes,
    })
}

/// An unlocked vault: the master key, wiped from memory when dropped.
pub struct Session {
    mk: Zeroizing<[u8; 32]>,
    vault_id: [u8; 16],
    params: KdfParams,
    salt: [u8; 16],
}

impl Session {
    /// Creates `cfg` (it must not exist) with a new random master key sealed by `secret`.
    pub fn create(cfg: &Path, secret: &[u8], params: KdfParams) -> Result<Session> {
        if cfg.exists() {
            return Err(VaultError::Exists);
        }
        let salt: [u8; 16] = random();
        let vault_id: [u8; 16] = random();
        let mk = Zeroizing::new(random::<32>());
        let kek = derive_kek(secret, &salt, params);
        write_atomic(cfg, &cfg_bytes(params, &salt, &vault_id, &kek, &mk))?;
        Ok(Session { mk, vault_id, params, salt })
    }

    pub fn unlock(cfg: &Path, secret: &[u8]) -> Result<Session> {
        let c = read_cfg(cfg)?;
        let kek = derive_kek(secret, &c.salt, c.params);
        let mk = open(&kek, &c.bytes[CFG_PLAIN_HEAD..CFG_PLAIN_HEAD + 24], &c.bytes[CFG_PLAIN_HEAD + 24..CFG_CHECK_AT], &c.bytes[..CFG_PLAIN_HEAD])
            .ok_or(VaultError::WrongSecret)?;
        let mut key = Zeroizing::new([0u8; 32]);
        key.copy_from_slice(&mk);
        Ok(Session { mk: key, vault_id: c.vault_id, params: c.params, salt: c.salt })
    }

    /// Fingerprint unlock: the master key as Keystore gave it back, checked against the
    /// config's check value.
    pub fn from_master_key(cfg: &Path, mk: &[u8]) -> Result<Session> {
        let c = read_cfg(cfg)?;
        if mk.len() != 32 {
            return Err(VaultError::WrongSecret);
        }
        let mut key = Zeroizing::new([0u8; 32]);
        key.copy_from_slice(mk);
        let check = open(&key, &c.bytes[CFG_CHECK_AT..CFG_CHECK_AT + 24], &c.bytes[CFG_CHECK_AT + 24..], &c.vault_id)
            .ok_or(VaultError::WrongSecret)?;
        if check.as_slice() != CFG_CHECK {
            return Err(VaultError::WrongSecret);
        }
        Ok(Session { mk: key, vault_id: c.vault_id, params: c.params, salt: c.salt })
    }

    pub fn master_key(&self) -> &[u8; 32] {
        &self.mk
    }

    /// Seals the master key with a new password or PIN (files are untouched).
    pub fn change_secret(&self, cfg: &Path, new_secret: &[u8]) -> Result<()> {
        let salt: [u8; 16] = random();
        let kek = derive_kek(new_secret, &salt, self.params);
        write_atomic(cfg, &cfg_bytes(self.params, &salt, &self.vault_id, &kek, &self.mk))?;
        Ok(())
    }

    /// Encrypts `src` into `dst` (written as `dst.part`, renamed at the end). `meta` is the JSON
    /// kept encrypted with it (name, mime, size), `thumb` an optional encrypted picture.
    pub fn encrypt_file(
        &self,
        src: &Path,
        dst: &Path,
        meta: &str,
        thumb: Option<&[u8]>,
        cancel: &AtomicBool,
        on_progress: &mut dyn FnMut(u64, u64) -> bool,
    ) -> Result<u64> {
        if dst.exists() {
            return Err(VaultError::Exists);
        }
        let mut input = File::open(src)?;
        let size = input.metadata()?.len();
        let part = PathBuf::from(format!("{}.part", dst.display()));
        let result = (|| -> Result<u64> {
            let mut out = io::BufWriter::with_capacity(1 << 20, File::create(&part)?);
            let fk = Zeroizing::new(random::<32>());
            let prefix: [u8; 16] = random();
            let key_nonce: [u8; 24] = random();
            let mut core = Vec::with_capacity(CORE);
            core.extend_from_slice(MAGIC);
            core.extend_from_slice(&VERSION.to_le_bytes());
            core.extend_from_slice(&(if thumb.is_some() { FLAG_THUMB } else { 0 }).to_le_bytes());
            core.extend_from_slice(&(CHUNK as u32).to_le_bytes());
            core.extend_from_slice(&self.params.m_kib.to_le_bytes());
            core.extend_from_slice(&self.params.t.to_le_bytes());
            core.extend_from_slice(&self.params.p.to_le_bytes());
            core.extend_from_slice(&self.salt);
            core.extend_from_slice(&self.vault_id);
            core.extend_from_slice(&prefix);
            core.extend_from_slice(&size.to_le_bytes());
            let wrapped = seal(&self.mk, &key_nonce, fk.as_ref(), &core);
            core.extend_from_slice(&key_nonce);
            core.extend_from_slice(&wrapped);
            let thumb_sealed = thumb.map(|t| {
                let n: [u8; 24] = random();
                (n, seal(&fk, &n, t, &[&core[..156], b"thumb"].concat()))
            });
            let thumb_len = thumb_sealed.as_ref().map(|(_, s)| s.len() as u32).unwrap_or(0);
            core.extend_from_slice(&thumb_len.to_le_bytes());
            debug_assert_eq!(core.len(), CORE);
            out.write_all(&core)?;
            out.write_all(&meta_block(&fk, &core, meta)?)?;
            if let Some((n, s)) = &thumb_sealed {
                out.write_all(n)?;
                out.write_all(s)?;
            }
            let mut buf = Zeroizing::new(vec![0u8; CHUNK]);
            let mut done = 0u64;
            let chunks = chunk_count(size);
            for idx in 0..chunks {
                if cancel.load(Ordering::Relaxed) {
                    return Err(VaultError::Cancelled);
                }
                let want = ((size - done) as usize).min(CHUNK);
                input.read_exact(&mut buf[..want])?;
                let sealed = seal(&fk, &chunk_nonce(&prefix, idx), &buf[..want], &chunk_aad(&core, idx, idx + 1 == chunks));
                out.write_all(&sealed)?;
                done += want as u64;
                if idx % 16 == 15 && !on_progress(done, size) {
                    return Err(VaultError::Cancelled);
                }
            }
            // The source grew or shrank while it was read: not the size sealed in the header.
            let mut probe = [0u8; 1];
            if input.read(&mut probe)? != 0 {
                return Err(VaultError::Corrupt("source changed while encrypting".into()));
            }
            let f = out.into_inner().map_err(|e| VaultError::Io(e.into_error()))?;
            f.sync_all()?;
            on_progress(size, size);
            Ok(size)
        })();
        match result {
            Ok(n) => {
                fs::rename(&part, dst)?;
                Ok(n)
            }
            Err(e) => {
                let _ = fs::remove_file(&part);
                Err(e)
            }
        }
    }

    /// Opens an `.om4` of this vault for reading by range.
    pub fn open_file(&self, path: &Path) -> Result<VaultFile> {
        VaultFile::open(self, path)
    }

    /// Rewrites the encrypted name/metadata of `path` in place (fresh nonce).
    pub fn rewrite_meta(&self, path: &Path, meta: &str) -> Result<()> {
        let vf = self.open_file(path)?;
        let block = meta_block(&vf.fk, &vf.core, meta)?;
        let f = OpenOptions::new().write(true).open(path)?;
        f.write_all_at(&block, CORE as u64)?;
        f.sync_all()?;
        Ok(())
    }

    /// Replaces the thumbnail of `path` (fresh nonce). Its sealed length is in the core, which
    /// every chunk authenticates, so it cannot change: a `thumb` (a JPEG) that fits is padded with
    /// zeros to the old length, which a JPEG decoder ignores past its end marker, and written in
    /// place; a bigger one, or one for a file with none inside, goes to [`thumb_sidecar`].
    pub fn rewrite_thumb(&self, path: &Path, thumb: &[u8]) -> Result<()> {
        let vf = self.open_file(path)?;
        let room = vf.thumb_at.map(|(_, len)| (len as usize).saturating_sub(TAG)).unwrap_or(0);
        let Some((at, len)) = vf.thumb_at.filter(|_| thumb.len() <= room) else {
            let n: [u8; 24] = random();
            let mut b = Vec::with_capacity(8 + 24 + thumb.len() + TAG);
            b.extend_from_slice(THUMB_MAGIC);
            b.extend_from_slice(&n);
            b.extend_from_slice(&seal(&vf.fk, &n, thumb, &[&vf.core[..156], b"thumb-hq"].concat()));
            let side = thumb_sidecar(path);
            if let Some(d) = side.parent() {
                fs::create_dir_all(d)?;
            }
            return Ok(write_atomic(&side, &b)?);
        };
        let _ = fs::remove_file(thumb_sidecar(path));
        let mut plain = Zeroizing::new(vec![0u8; room]);
        plain[..thumb.len()].copy_from_slice(thumb);
        let n: [u8; 24] = random();
        let mut b = Vec::with_capacity(24 + len as usize);
        b.extend_from_slice(&n);
        b.extend_from_slice(&seal(&vf.fk, &n, &plain, &[&vf.core[..156], b"thumb"].concat()));
        debug_assert_eq!(b.len(), 24 + len as usize);
        let f = OpenOptions::new().write(true).open(path)?;
        f.write_all_at(&b, at)?;
        f.sync_all()?;
        Ok(())
    }

    /// Room for a new thumbnail of `path` (see [`Session::rewrite_thumb`]), 0 when it has none.
    pub fn thumb_room(&self, path: &Path) -> Result<usize> {
        let vf = self.open_file(path)?;
        Ok(vf.thumb_at.map(|(_, len)| (len as usize).saturating_sub(TAG)).unwrap_or(0))
    }
}

fn chunk_count(size: u64) -> u64 {
    if size == 0 {
        1
    } else {
        size.div_ceil(CHUNK as u64)
    }
}

fn chunk_nonce(prefix: &[u8; 16], idx: u64) -> [u8; 24] {
    let mut n = [0u8; 24];
    n[..16].copy_from_slice(prefix);
    n[16..].copy_from_slice(&idx.to_le_bytes());
    n
}

fn chunk_aad(core: &[u8], idx: u64, last: bool) -> Vec<u8> {
    let mut a = Vec::with_capacity(CORE + 9);
    a.extend_from_slice(core);
    a.extend_from_slice(&idx.to_le_bytes());
    a.push(last as u8);
    a
}

fn meta_block(fk: &[u8; 32], core: &[u8], meta: &str) -> Result<Vec<u8>> {
    let m = meta.as_bytes();
    if m.len() > META_PLAIN - 2 {
        return Err(VaultError::Corrupt("name too long".into()));
    }
    let mut plain = Zeroizing::new(vec![0u8; META_PLAIN]);
    plain[..2].copy_from_slice(&(m.len() as u16).to_le_bytes());
    plain[2..2 + m.len()].copy_from_slice(m);
    let n: [u8; 24] = random();
    let mut b = Vec::with_capacity(META_BLOCK);
    b.extend_from_slice(&n);
    b.extend_from_slice(&seal(fk, &n, &plain, &[&core[..156], b"meta"].concat()));
    Ok(b)
}

struct Cache {
    idx: u64,
    plain: Zeroizing<Vec<u8>>,
}

/// An open `.om4`: its file key and the last decrypted chunk (a player reads in small pieces).
pub struct VaultFile {
    file: File,
    fk: Zeroizing<[u8; 32]>,
    core: Vec<u8>,
    prefix: [u8; 16],
    size: u64,
    data_start: u64,
    meta: String,
    thumb_at: Option<(u64, u32)>,
    path: PathBuf,
    cache: Mutex<Option<Cache>>,
}

impl VaultFile {
    fn open(s: &Session, path: &Path) -> Result<VaultFile> {
        let file = File::open(path)?;
        let mut head = vec![0u8; CORE + META_BLOCK];
        file.read_exact_at(&mut head, 0).map_err(|_| VaultError::Corrupt("too short".into()))?;
        let core = head[..CORE].to_vec();
        if &core[..8] != MAGIC {
            return Err(VaultError::Corrupt("not an .om4".into()));
        }
        if u16_at(&core, 8) != VERSION || u32_at(&core, 12) as usize != CHUNK {
            return Err(VaultError::Corrupt("unsupported .om4 version".into()));
        }
        if core[44..60] != s.vault_id {
            return Err(VaultError::OtherVault);
        }
        let fk_plain = open(&s.mk, &core[84..108], &core[108..156], &core[..84]).ok_or(VaultError::WrongSecret)?;
        let mut fk = Zeroizing::new([0u8; 32]);
        fk.copy_from_slice(&fk_plain);
        let prefix: [u8; 16] = core[60..76].try_into().unwrap();
        let size = u64_at(&core, 76);
        let meta_plain = open(&fk, &head[CORE..CORE + 24], &head[CORE + 24..], &[&core[..156], b"meta"].concat())
            .ok_or_else(|| VaultError::Corrupt("name".into()))?;
        let len = u16_at(&meta_plain, 0) as usize;
        let meta = String::from_utf8_lossy(&meta_plain[2..2 + len.min(META_PLAIN - 2)]).into_owned();
        let thumb_len = u32_at(&core, 156);
        let after_meta = (CORE + META_BLOCK) as u64;
        let (thumb_at, data_start) = if thumb_len > 0 && u16_at(&core, 10) & FLAG_THUMB != 0 {
            (Some((after_meta, thumb_len)), after_meta + 24 + thumb_len as u64)
        } else {
            (None, after_meta)
        };
        let expected = data_start + size + chunk_count(size) * TAG as u64;
        if file.metadata()?.len() != expected {
            return Err(VaultError::Corrupt("truncated or extended".into()));
        }
        Ok(VaultFile { file, fk, core, prefix, size, data_start, meta, thumb_at, path: path.to_path_buf(), cache: Mutex::new(None) })
    }

    pub fn size(&self) -> u64 {
        self.size
    }

    pub fn meta(&self) -> &str {
        &self.meta
    }

    /// The thumbnail: the bigger one taken again ([`thumb_sidecar`]) when it opens with this
    /// file's key, else the one inside.
    pub fn thumbnail(&self) -> Result<Option<Zeroizing<Vec<u8>>>> {
        if let Ok(b) = fs::read(thumb_sidecar(&self.path)) {
            if b.len() > 8 + 24 + TAG && &b[..8] == THUMB_MAGIC {
                if let Some(t) = open(&self.fk, &b[8..32], &b[32..], &[&self.core[..156], b"thumb-hq"].concat()) {
                    return Ok(Some(t));
                }
            }
        }
        let Some((at, len)) = self.thumb_at else { return Ok(None) };
        let mut b = vec![0u8; 24 + len as usize];
        self.file.read_exact_at(&mut b, at)?;
        open(&self.fk, &b[..24], &b[24..], &[&self.core[..156], b"thumb"].concat())
            .map(Some)
            .ok_or_else(|| VaultError::Corrupt("thumbnail".into()))
    }

    fn chunk(&self, idx: u64) -> Result<Zeroizing<Vec<u8>>> {
        let chunks = chunk_count(self.size);
        let plain_len = if idx + 1 == chunks { (self.size - idx * CHUNK as u64) as usize } else { CHUNK };
        let mut sealed = vec![0u8; plain_len + TAG];
        self.file.read_exact_at(&mut sealed, self.data_start + idx * (CHUNK + TAG) as u64)?;
        open(&self.fk, &chunk_nonce(&self.prefix, idx), &sealed, &chunk_aad(&self.core, idx, idx + 1 == chunks))
            .ok_or_else(|| VaultError::Corrupt(format!("chunk {idx}")))
    }

    /// Copies decrypted bytes from `offset` into `out`; returns how many (0 at the end).
    pub fn read_at(&self, offset: u64, out: &mut [u8]) -> Result<usize> {
        if offset >= self.size || out.is_empty() {
            return Ok(0);
        }
        let mut written = 0usize;
        let mut pos = offset;
        let mut cache = self.cache.lock().unwrap_or_else(|p| p.into_inner());
        while written < out.len() && pos < self.size {
            let idx = pos / CHUNK as u64;
            if cache.as_ref().map(|c| c.idx) != Some(idx) {
                *cache = Some(Cache { idx, plain: self.chunk(idx)? });
            }
            let c = cache.as_ref().unwrap();
            let within = (pos - idx * CHUNK as u64) as usize;
            let n = (c.plain.len() - within).min(out.len() - written);
            out[written..written + n].copy_from_slice(&c.plain[within..within + n]);
            written += n;
            pos += n as u64;
        }
        Ok(written)
    }

    /// Decrypts the whole file to `dst` (export), via `dst.part`.
    pub fn export(&self, dst: &Path, cancel: &AtomicBool, on_progress: &mut dyn FnMut(u64, u64) -> bool) -> Result<()> {
        if dst.exists() {
            return Err(VaultError::Exists);
        }
        let part = PathBuf::from(format!("{}.part", dst.display()));
        let r = (|| -> Result<()> {
            let mut out = io::BufWriter::with_capacity(1 << 20, File::create(&part)?);
            for idx in 0..chunk_count(self.size) {
                if cancel.load(Ordering::Relaxed) {
                    return Err(VaultError::Cancelled);
                }
                out.write_all(&self.chunk(idx)?)?;
                let done = ((idx + 1) * CHUNK as u64).min(self.size);
                if idx % 16 == 15 && !on_progress(done, self.size) {
                    return Err(VaultError::Cancelled);
                }
            }
            let f = out.into_inner().map_err(|e| VaultError::Io(e.into_error()))?;
            f.sync_all()?;
            Ok(())
        })();
        match r {
            Ok(()) => {
                fs::rename(&part, dst)?;
                on_progress(self.size, self.size);
                Ok(())
            }
            Err(e) => {
                let _ = fs::remove_file(&part);
                Err(e)
            }
        }
    }
}

impl Drop for VaultFile {
    fn drop(&mut self) {
        if let Ok(mut c) = self.cache.lock() {
            *c = None;
        }
        self.core.zeroize();
    }
}

/// True when `path` starts with the `.om4` magic (no key needed).
pub fn is_om4(path: &Path) -> bool {
    let mut b = [0u8; 8];
    File::open(path).and_then(|mut f| {
        f.seek(SeekFrom::Start(0))?;
        f.read_exact(&mut b)
    })
    .map(|_| &b == MAGIC)
    .unwrap_or(false)
}
