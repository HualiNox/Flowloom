#[cfg(unix)]
use std::fs::OpenOptions;
use std::fs::{self, File};
use std::io::Write;
#[cfg(unix)]
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
use std::path::{Path, PathBuf};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use ed25519_dalek::SigningKey;
use rand::rngs::OsRng;
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret as X25519StaticSecret};
use zeroize::Zeroizing;

use thiserror::Error;

/// 设备密钥初始化与加载错误。
#[derive(Debug, Error)]
pub enum IdentityError {
    /// 密钥目录中仅存在部分密钥文件，拒绝自动覆盖。
    #[error("incomplete key files in {}: refusing to overwrite partial identity", dir.display())]
    PartialKeyFiles { dir: PathBuf },

    /// 密钥文件内容不是合法的无填充 Base64URL 编码。
    #[error("invalid Base64URL encoding in key file {}: {source}", path.display())]
    InvalidKeyEncoding {
        path: PathBuf,
        #[source]
        source: base64::DecodeError,
    },

    /// 解码后的密钥长度不等于 32 字节。
    #[error("invalid key length in {} (expected 32 bytes, got {len})", path.display())]
    InvalidKeyLength { path: PathBuf, len: usize },

    /// 公钥与私钥推导结果不一致，或为全零无效公钥。
    #[error("mismatched or invalid {kind} public key in {}", path.display())]
    InvalidPublicKey { kind: &'static str, path: PathBuf },

    /// 底层文件系统读写错误。
    #[error("identity I/O error: {0}")]
    Io(#[from] std::io::Error),
}

const KEYS_DIR_NAME: &str = "keys";
const ED25519_PRIV_FILE: &str = "ed25519.key";
const ED25519_PUB_FILE: &str = "ed25519.pub";
const X25519_PRIV_FILE: &str = "x25519.key";
const X25519_PUB_FILE: &str = "x25519.pub";

/// 保存在 `--home/keys` 下的设备长期密钥对集合（Ed25519 + X25519）。
///
/// 所有公私钥均按协议规范采用 **32 字节原始字节的无填充 Base64URL** 文本格式存储；
/// 其中 Ed25519 公钥（43 字符）同时作为全局唯一的 `agentId`。
#[derive(Clone)]
pub struct DeviceIdentity {
    ed25519_signing: SigningKey,
    x25519_secret: X25519StaticSecret,
}

/// 密钥加载或首次初始化的结果。
pub struct InitOutcome {
    pub identity: DeviceIdentity,
    /// `true` 表示本次新生成了密钥对，`false` 表示复用了已有密钥对。
    pub created: bool,
}

impl DeviceIdentity {
    /// 仅在密钥文件已全部存在时加载设备密钥对；若尚未初始化则返回 `Ok(None)`，存在半成品则报错。
    pub fn load_existing(home: &Path) -> Result<Option<Self>, IdentityError> {
        let keys_dir = home.join(KEYS_DIR_NAME);
        let paths = KeyPaths::new(&keys_dir);

        let present_count = paths.all().into_iter().filter(|p| p.exists()).count();
        match present_count {
            0 => Ok(None),
            4 => Self::load_all(&paths).map(Some),
            _ => Err(IdentityError::PartialKeyFiles { dir: keys_dir }),
        }
    }

    /// 在 `home` 目录下初始化或加载 Ed25519 与 X25519 密钥对：
    ///
    /// - 若密钥文件均不存在，则使用操作系统安全随机数生成两对密钥并持久化到 `<home>/keys/`；
    /// - 若密钥文件均已存在，则加载并校验公私钥配对一致性后复用；
    /// - 若仅存在部分文件，则拒绝覆盖并返回 [`IdentityError::PartialKeyFiles`]。
    pub fn init_or_load(home: &Path) -> Result<InitOutcome, IdentityError> {
        let keys_dir = home.join(KEYS_DIR_NAME);
        let paths = KeyPaths::new(&keys_dir);

        let present_count = paths.all().into_iter().filter(|p| p.exists()).count();
        match present_count {
            0 => {
                ensure_keys_dir(&keys_dir)?;
                let identity = Self::generate();
                identity.save_all(&paths)?;
                Ok(InitOutcome {
                    identity,
                    created: true,
                })
            }
            4 => {
                let identity = Self::load_all(&paths)?;
                harden_existing_keys(&keys_dir, &paths)?;
                Ok(InitOutcome {
                    identity,
                    created: false,
                })
            }
            _ => Err(IdentityError::PartialKeyFiles { dir: keys_dir }),
        }
    }

    /// 返回 Ed25519 原始 32 字节公钥（对应协议中的 `ed25519PublicKey`）。
    pub fn ed25519_public_key_bytes(&self) -> [u8; 32] {
        self.ed25519_signing.verifying_key().to_bytes()
    }

    /// 返回无填充 Base64URL 编码的 Ed25519 公钥（43 字符，即 `agentId`）。
    pub fn ed25519_public_key_b64(&self) -> String {
        URL_SAFE_NO_PAD.encode(self.ed25519_public_key_bytes())
    }

    /// 返回 X25519 原始 32 字节公钥。
    pub fn x25519_public_key_bytes(&self) -> [u8; 32] {
        X25519PublicKey::from(&self.x25519_secret).to_bytes()
    }

    /// 返回无填充 Base64URL 编码的 X25519 公钥（43 字符）。
    pub fn x25519_public_key_b64(&self) -> String {
        URL_SAFE_NO_PAD.encode(self.x25519_public_key_bytes())
    }

    /// 返回 Ed25519 签名私钥引用（用于对 `/register/confirm` 原始请求体签名）。
    pub fn ed25519_signing_key(&self) -> &SigningKey {
        &self.ed25519_signing
    }

    /// 返回 X25519 静态私钥引用。
    pub fn x25519_secret(&self) -> &X25519StaticSecret {
        &self.x25519_secret
    }

    fn generate() -> Self {
        let ed25519_signing = SigningKey::generate(&mut OsRng);
        let x25519_secret = X25519StaticSecret::random_from_rng(OsRng);
        Self {
            ed25519_signing,
            x25519_secret,
        }
    }

    fn save_all(&self, paths: &KeyPaths) -> Result<(), IdentityError> {
        let ed_priv_bytes = Zeroizing::new(self.ed25519_signing.to_bytes());
        let ed_priv_b64 = Zeroizing::new(URL_SAFE_NO_PAD.encode(*ed_priv_bytes));
        let ed_pub_b64 = self.ed25519_public_key_b64();

        let x_priv_bytes = Zeroizing::new(self.x25519_secret.to_bytes());
        let x_priv_b64 = Zeroizing::new(URL_SAFE_NO_PAD.encode(*x_priv_bytes));
        let x_pub_b64 = self.x25519_public_key_b64();

        // 若写入中途失败，清理本次新建文件以免留下半成品状态。
        if let Err(err) = write_all_files(
            paths,
            ed_priv_b64.as_str(),
            &ed_pub_b64,
            x_priv_b64.as_str(),
            &x_pub_b64,
        ) {
            for path in paths.all() {
                let _ = fs::remove_file(path);
            }
            return Err(err);
        }

        Ok(())
    }

    fn load_all(paths: &KeyPaths) -> Result<Self, IdentityError> {
        let ed_priv_raw = read_key_32(&paths.ed25519_priv)?;
        let ed_pub_raw = read_key_32(&paths.ed25519_pub)?;
        let x_priv_raw = read_key_32(&paths.x25519_priv)?;
        let x_pub_raw = read_key_32(&paths.x25519_pub)?;

        let ed25519_signing = SigningKey::from_bytes(&ed_priv_raw);
        let expected_ed_pub = ed25519_signing.verifying_key().to_bytes();
        if *ed_pub_raw != expected_ed_pub {
            return Err(IdentityError::InvalidPublicKey {
                kind: "Ed25519",
                path: paths.ed25519_pub.clone(),
            });
        }

        let x25519_secret = X25519StaticSecret::from(*x_priv_raw);
        let expected_x_pub = X25519PublicKey::from(&x25519_secret).to_bytes();
        if expected_x_pub.iter().all(|&b| b == 0) || *x_pub_raw != expected_x_pub {
            return Err(IdentityError::InvalidPublicKey {
                kind: "X25519",
                path: paths.x25519_pub.clone(),
            });
        }

        Ok(Self {
            ed25519_signing,
            x25519_secret,
        })
    }
}

struct KeyPaths {
    ed25519_priv: PathBuf,
    ed25519_pub: PathBuf,
    x25519_priv: PathBuf,
    x25519_pub: PathBuf,
}

impl KeyPaths {
    fn new(keys_dir: &Path) -> Self {
        Self {
            ed25519_priv: keys_dir.join(ED25519_PRIV_FILE),
            ed25519_pub: keys_dir.join(ED25519_PUB_FILE),
            x25519_priv: keys_dir.join(X25519_PRIV_FILE),
            x25519_pub: keys_dir.join(X25519_PUB_FILE),
        }
    }

    fn all(&self) -> [&PathBuf; 4] {
        [
            &self.ed25519_priv,
            &self.ed25519_pub,
            &self.x25519_priv,
            &self.x25519_pub,
        ]
    }
}

#[cfg(unix)]
fn ensure_keys_dir(keys_dir: &Path) -> Result<(), IdentityError> {
    if !keys_dir.exists() {
        fs::create_dir_all(keys_dir)?;
    }
    fs::set_permissions(keys_dir, fs::Permissions::from_mode(0o700))?;
    Ok(())
}

#[cfg(windows)]
fn ensure_keys_dir(keys_dir: &Path) -> Result<(), IdentityError> {
    if let Some(parent) = keys_dir.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)?;
        }
    }
    win_acl::create_or_harden_keys_dir(keys_dir)?;
    Ok(())
}

#[cfg(not(any(unix, windows)))]
fn ensure_keys_dir(keys_dir: &Path) -> Result<(), IdentityError> {
    if !keys_dir.exists() {
        fs::create_dir_all(keys_dir)?;
    }
    Ok(())
}

fn harden_existing_keys(keys_dir: &Path, paths: &KeyPaths) -> Result<(), IdentityError> {
    #[cfg(unix)]
    {
        fs::set_permissions(keys_dir, fs::Permissions::from_mode(0o700))?;
        fs::set_permissions(&paths.ed25519_priv, fs::Permissions::from_mode(0o600))?;
        fs::set_permissions(&paths.x25519_priv, fs::Permissions::from_mode(0o600))?;
        fs::set_permissions(&paths.ed25519_pub, fs::Permissions::from_mode(0o644))?;
        fs::set_permissions(&paths.x25519_pub, fs::Permissions::from_mode(0o644))?;
    }
    #[cfg(windows)]
    {
        win_acl::harden_keys_dir(keys_dir)?;
        win_acl::harden_key_file(&paths.ed25519_priv, true)?;
        win_acl::harden_key_file(&paths.x25519_priv, true)?;
        win_acl::harden_key_file(&paths.ed25519_pub, false)?;
        win_acl::harden_key_file(&paths.x25519_pub, false)?;
    }
    #[cfg(not(any(unix, windows)))]
    let _ = (keys_dir, paths);
    Ok(())
}

fn write_all_files(
    paths: &KeyPaths,
    ed_priv_b64: &str,
    ed_pub_b64: &str,
    x_priv_b64: &str,
    x_pub_b64: &str,
) -> Result<(), IdentityError> {
    write_key_file(&paths.ed25519_priv, ed_priv_b64, true)?;
    write_key_file(&paths.ed25519_pub, ed_pub_b64, false)?;
    write_key_file(&paths.x25519_priv, x_priv_b64, true)?;
    write_key_file(&paths.x25519_pub, x_pub_b64, false)?;
    Ok(())
}

fn write_key_file(path: &Path, content: &str, private: bool) -> Result<(), IdentityError> {
    let mut file = open_new_key_file(path, private)?;
    file.write_all(content.as_bytes())?;
    file.write_all(b"\n")?;
    file.sync_all()?;
    Ok(())
}

#[cfg(unix)]
fn open_new_key_file(path: &Path, private: bool) -> Result<File, std::io::Error> {
    let mode = if private { 0o600 } else { 0o644 };
    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true).mode(mode);
    let file = opts.open(path)?;
    file.set_permissions(fs::Permissions::from_mode(mode))?;
    Ok(file)
}

#[cfg(windows)]
fn open_new_key_file(path: &Path, private: bool) -> Result<File, std::io::Error> {
    win_acl::create_new_key_file(path, private)
}

#[cfg(not(any(unix, windows)))]
fn open_new_key_file(path: &Path, _private: bool) -> Result<File, std::io::Error> {
    std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(path)
}

#[cfg(windows)]
mod win_acl {
    use std::ffi::OsStr;
    use std::fs::File;
    use std::io;
    use std::os::windows::ffi::OsStrExt;
    use std::os::windows::io::{FromRawHandle, RawHandle};
    use std::path::Path;
    use std::ptr;

    use windows_sys::Win32::Foundation::{
        CloseHandle, ERROR_ALREADY_EXISTS, FALSE, GetLastError, HANDLE, HLOCAL,
        INVALID_HANDLE_VALUE, LocalFree,
    };
    use windows_sys::Win32::Security::Authorization::{
        ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW,
        SDDL_REVISION_1, SE_FILE_OBJECT, SetNamedSecurityInfoW,
    };
    use windows_sys::Win32::Security::{
        ACL, DACL_SECURITY_INFORMATION, GetSecurityDescriptorDacl, GetTokenInformation,
        PROTECTED_DACL_SECURITY_INFORMATION, PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES,
        TOKEN_QUERY, TOKEN_USER, TokenUser,
    };
    use windows_sys::Win32::Storage::FileSystem::{
        CreateDirectoryW, CreateFileW, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, FILE_GENERIC_WRITE,
    };
    use windows_sys::Win32::System::Threading::{GetCurrentProcess, OpenProcessToken};

    const SYSTEM_SID: &str = "S-1-5-18";

    struct OwnedSecurityDescriptor {
        ptr: PSECURITY_DESCRIPTOR,
    }

    impl Drop for OwnedSecurityDescriptor {
        fn drop(&mut self) {
            if !self.ptr.is_null() {
                unsafe {
                    LocalFree(self.ptr as HLOCAL);
                }
            }
        }
    }

    impl OwnedSecurityDescriptor {
        fn from_sddl(sddl: &str) -> io::Result<Self> {
            let sddl_w = to_wide_null(sddl);
            let mut ptr: PSECURITY_DESCRIPTOR = ptr::null_mut();
            let ok = unsafe {
                ConvertStringSecurityDescriptorToSecurityDescriptorW(
                    sddl_w.as_ptr(),
                    SDDL_REVISION_1,
                    &mut ptr,
                    ptr::null_mut(),
                )
            };
            if ok == 0 || ptr.is_null() {
                return Err(io::Error::last_os_error());
            }
            Ok(Self { ptr })
        }

        fn as_security_attributes(&self) -> SECURITY_ATTRIBUTES {
            SECURITY_ATTRIBUTES {
                nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
                lpSecurityDescriptor: self.ptr,
                bInheritHandle: FALSE,
            }
        }

        fn apply_protected_dacl(&self, path: &Path) -> io::Result<()> {
            let mut present = FALSE;
            let mut defaulted = FALSE;
            let mut dacl: *mut ACL = ptr::null_mut();
            let ok = unsafe {
                GetSecurityDescriptorDacl(self.ptr, &mut present, &mut dacl, &mut defaulted)
            };
            if ok == 0 || present == FALSE || dacl.is_null() {
                return Err(io::Error::last_os_error());
            }

            let mut path_w = to_wide_null_os(path.as_os_str());
            let status = unsafe {
                SetNamedSecurityInfoW(
                    path_w.as_mut_ptr(),
                    SE_FILE_OBJECT,
                    DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION,
                    ptr::null_mut(),
                    ptr::null_mut(),
                    dacl,
                    ptr::null_mut(),
                )
            };
            if status != 0 {
                return Err(io::Error::from_raw_os_error(status as i32));
            }
            Ok(())
        }
    }

    pub(super) fn create_or_harden_keys_dir(keys_dir: &Path) -> io::Result<()> {
        let sd = build_dir_sd()?;
        let sa = sd.as_security_attributes();
        let dir_w = to_wide_null_os(keys_dir.as_os_str());
        let ok = unsafe { CreateDirectoryW(dir_w.as_ptr(), &sa) };
        if ok != 0 {
            return Ok(());
        }

        let err = unsafe { GetLastError() };
        if err == ERROR_ALREADY_EXISTS {
            if !keys_dir.is_dir() {
                return Err(io::Error::new(
                    io::ErrorKind::AlreadyExists,
                    "keys path exists and is not a directory",
                ));
            }
            return sd.apply_protected_dacl(keys_dir);
        }

        Err(io::Error::from_raw_os_error(err as i32))
    }

    pub(super) fn harden_keys_dir(keys_dir: &Path) -> io::Result<()> {
        let sd = build_dir_sd()?;
        sd.apply_protected_dacl(keys_dir)
    }

    pub(super) fn create_new_key_file(path: &Path, private: bool) -> io::Result<File> {
        let sd = build_file_sd(private)?;
        let sa = sd.as_security_attributes();
        let path_w = to_wide_null_os(path.as_os_str());
        let handle = unsafe {
            CreateFileW(
                path_w.as_ptr(),
                FILE_GENERIC_WRITE,
                0,
                &sa,
                CREATE_NEW,
                FILE_ATTRIBUTE_NORMAL,
                ptr::null_mut(),
            )
        };
        if handle == INVALID_HANDLE_VALUE {
            return Err(io::Error::last_os_error());
        }
        Ok(unsafe { File::from_raw_handle(handle as RawHandle) })
    }

    pub(super) fn harden_key_file(path: &Path, private: bool) -> io::Result<()> {
        let sd = build_file_sd(private)?;
        sd.apply_protected_dacl(path)
    }

    fn build_dir_sd() -> io::Result<OwnedSecurityDescriptor> {
        let user_sid = current_user_sid_string()?;
        let sddl = if user_sid == SYSTEM_SID {
            "D:P(A;OICI;FA;;;SY)".to_string()
        } else {
            format!("D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;{user_sid})")
        };
        OwnedSecurityDescriptor::from_sddl(&sddl)
    }

    fn build_file_sd(private: bool) -> io::Result<OwnedSecurityDescriptor> {
        let user_sid = current_user_sid_string()?;
        let sddl = match (private, user_sid == SYSTEM_SID) {
            (true, true) => "D:P(A;;FA;;;SY)".to_string(),
            (true, false) => format!("D:P(A;;FA;;;SY)(A;;FA;;;{user_sid})"),
            (false, true) => "D:P(A;;FA;;;SY)(A;;FR;;;AU)".to_string(),
            (false, false) => format!("D:P(A;;FA;;;SY)(A;;FA;;;{user_sid})(A;;FR;;;AU)"),
        };
        OwnedSecurityDescriptor::from_sddl(&sddl)
    }

    fn current_user_sid_string() -> io::Result<String> {
        let mut token: HANDLE = ptr::null_mut();
        let opened = unsafe { OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) };
        if opened == 0 {
            return Err(io::Error::last_os_error());
        }

        let sid_result = read_token_user_sid(token);
        unsafe {
            CloseHandle(token);
        }
        sid_result
    }

    fn read_token_user_sid(token: HANDLE) -> io::Result<String> {
        let mut needed: u32 = 0;
        unsafe {
            GetTokenInformation(token, TokenUser, ptr::null_mut(), 0, &mut needed);
        }
        if needed == 0 {
            return Err(io::Error::last_os_error());
        }

        let mut buf = vec![0u8; needed as usize];
        let ok = unsafe {
            GetTokenInformation(
                token,
                TokenUser,
                buf.as_mut_ptr() as *mut core::ffi::c_void,
                needed,
                &mut needed,
            )
        };
        if ok == 0 {
            return Err(io::Error::last_os_error());
        }

        let token_user = unsafe { &*(buf.as_ptr() as *const TOKEN_USER) };
        let mut sid_w: *mut u16 = ptr::null_mut();
        let converted = unsafe { ConvertSidToStringSidW(token_user.User.Sid, &mut sid_w) };
        if converted == 0 || sid_w.is_null() {
            return Err(io::Error::last_os_error());
        }

        let sid_str = unsafe {
            let mut len = 0usize;
            while *sid_w.add(len) != 0 {
                len += 1;
            }
            let slice = std::slice::from_raw_parts(sid_w, len);
            let s = String::from_utf16_lossy(slice);
            LocalFree(sid_w as HLOCAL);
            s
        };

        Ok(sid_str)
    }

    fn to_wide_null(s: &str) -> Vec<u16> {
        OsStr::new(s).encode_wide().chain(Some(0)).collect()
    }

    fn to_wide_null_os(s: &OsStr) -> Vec<u16> {
        s.encode_wide().chain(Some(0)).collect()
    }
}

fn read_key_32(path: &Path) -> Result<Zeroizing<[u8; 32]>, IdentityError> {
    let raw_text = Zeroizing::new(fs::read_to_string(path)?);
    let trimmed = raw_text.trim();
    let decoded = Zeroizing::new(URL_SAFE_NO_PAD.decode(trimmed).map_err(|source| {
        IdentityError::InvalidKeyEncoding {
            path: path.to_path_buf(),
            source,
        }
    })?);

    if decoded.len() != 32 {
        return Err(IdentityError::InvalidKeyLength {
            path: path.to_path_buf(),
            len: decoded.len(),
        });
    }

    let mut out = Zeroizing::new([0u8; 32]);
    out.copy_from_slice(&decoded);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use std::env;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use ed25519_dalek::{Signer, Verifier};

    use super::*;

    fn temp_home(label: &str) -> PathBuf {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let id = COUNTER.fetch_add(1, Ordering::Relaxed);
        env::temp_dir().join(format!(
            "flowloom-identity-{label}-{}-{id}",
            std::process::id()
        ))
    }

    #[test]
    fn generates_and_reloads_ed25519_and_x25519_keypairs() {
        let home = temp_home("gen");

        let first = DeviceIdentity::init_or_load(&home).unwrap();
        assert!(first.created);
        assert_eq!(first.identity.ed25519_public_key_b64().len(), 43);
        assert_eq!(first.identity.x25519_public_key_b64().len(), 43);

        let keys_dir = home.join(KEYS_DIR_NAME);
        for file in [
            ED25519_PRIV_FILE,
            ED25519_PUB_FILE,
            X25519_PRIV_FILE,
            X25519_PUB_FILE,
        ] {
            assert!(keys_dir.join(file).is_file(), "missing {file}");
        }

        #[cfg(unix)]
        {
            let dir_mode = fs::metadata(&keys_dir).unwrap().permissions().mode() & 0o777;
            assert_eq!(dir_mode, 0o700);
            for priv_file in [ED25519_PRIV_FILE, X25519_PRIV_FILE] {
                let mode = fs::metadata(keys_dir.join(priv_file))
                    .unwrap()
                    .permissions()
                    .mode()
                    & 0o777;
                assert_eq!(mode, 0o600);
            }
        }

        // 二次调用复用已有密钥，公钥完全一致。
        let second = DeviceIdentity::init_or_load(&home).unwrap();
        assert!(!second.created);
        assert_eq!(
            first.identity.ed25519_public_key_b64(),
            second.identity.ed25519_public_key_b64()
        );
        assert_eq!(
            first.identity.x25519_public_key_b64(),
            second.identity.x25519_public_key_b64()
        );

        // 验证生成的 Ed25519 密钥对可正常签名与验签。
        let msg = br#"{"challenge":"test"}"#;
        let sig = second.identity.ed25519_signing_key().sign(msg);
        let verifying = second.identity.ed25519_signing_key().verifying_key();
        verifying.verify(msg, &sig).unwrap();

        // 验证生成的 X25519 密钥对可正常完成 Diffie-Hellman 协商。
        let peer_secret = X25519StaticSecret::random_from_rng(OsRng);
        let peer_pub = X25519PublicKey::from(&peer_secret);
        let client_pub = X25519PublicKey::from(second.identity.x25519_secret());
        assert_eq!(
            second
                .identity
                .x25519_secret()
                .diffie_hellman(&peer_pub)
                .to_bytes(),
            peer_secret.diffie_hellman(&client_pub).to_bytes()
        );

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn rejects_partial_key_files_without_overwriting() {
        let home = temp_home("partial");
        let _ = DeviceIdentity::init_or_load(&home).unwrap();

        fs::remove_file(home.join(KEYS_DIR_NAME).join(X25519_PUB_FILE)).unwrap();
        let err = match DeviceIdentity::init_or_load(&home) {
            Ok(_) => panic!("expected PartialKeyFiles error"),
            Err(err) => err,
        };
        assert!(matches!(err, IdentityError::PartialKeyFiles { .. }));

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn rejects_mismatched_public_key() {
        let home = temp_home("mismatch");
        let _ = DeviceIdentity::init_or_load(&home).unwrap();

        let bogus_pub = URL_SAFE_NO_PAD.encode([7u8; 32]);
        fs::write(
            home.join(KEYS_DIR_NAME).join(ED25519_PUB_FILE),
            format!("{bogus_pub}\n"),
        )
        .unwrap();

        let err = match DeviceIdentity::init_or_load(&home) {
            Ok(_) => panic!("expected InvalidPublicKey error"),
            Err(err) => err,
        };
        assert!(matches!(
            err,
            IdentityError::InvalidPublicKey {
                kind: "Ed25519",
                ..
            }
        ));

        let _ = fs::remove_dir_all(&home);
    }
}
