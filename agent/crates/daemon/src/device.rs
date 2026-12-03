use std::collections::HashSet;
use std::ffi::OsString;
use std::time::Instant;

use serde::Serialize;
use sha2::{Digest, Sha256};
use sysinfo::{
    CpuRefreshKind, Disks, MINIMUM_CPU_UPDATE_INTERVAL, MemoryRefreshKind, Networks,
    ProcessRefreshKind, ProcessesToUpdate, RefreshKind, System,
};

use crate::config::{ConfigError, format_tags_for_core};

const MAX_HOSTNAME_LENGTH: usize = 255;

/// 设备元信息快照，供注册确认与心跳指纹校验使用。
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct DeviceMetadata {
    pub(crate) hostname: Option<String>,
    pub(crate) tag: Option<String>,
    pub(crate) agent_version: &'static str,
    pub(crate) os: &'static str,
    pub(crate) arch: &'static str,
}

impl DeviceMetadata {
    /// 从当前操作系统环境与配置标签实时采集设备元数据。
    pub(crate) fn collect(tags: &[String]) -> Result<Self, ConfigError> {
        let joined_tag = format_tags_for_core(tags)?;
        Ok(Self {
            hostname: current_hostname(),
            tag: joined_tag,
            agent_version: env!("CARGO_PKG_VERSION"),
            os: std::env::consts::OS,
            arch: std::env::consts::ARCH,
        })
    }

    /// 基于设备组合信息（`hostname`、`tag`、`agentVersion`、`os`、`arch`）计算规范化 SHA-256 设备指纹。
    pub(crate) fn fingerprint(&self) -> String {
        let mut hasher = Sha256::new();
        let fields: [(&str, Option<&str>); 5] = [
            ("hostname", self.hostname.as_deref()),
            ("tag", self.tag.as_deref()),
            ("agentVersion", Some(self.agent_version)),
            ("os", Some(self.os)),
            ("arch", Some(self.arch)),
        ];
        for (name, value) in fields {
            hasher.update(name.as_bytes());
            hasher.update([0u8]);
            match value {
                None => {
                    hasher.update([0u8]);
                }
                Some(text) => {
                    let bytes = text.as_bytes();
                    let len = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
                    hasher.update([1u8]);
                    hasher.update(len.to_be_bytes());
                    hasher.update(bytes);
                }
            }
        }
        let digest = hasher.finalize();
        let mut out = String::with_capacity(digest.len() * 2);
        for byte in digest {
            use std::fmt::Write as _;
            let _ = write!(out, "{byte:02x}");
        }
        out
    }
}

/// 心跳上报的系统运行态快照（CPU 占用、内存、存储、进程数与网络流量）。
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemSnapshot {
    pub cpu_usage_percent: f64,
    pub memory_total_bytes: u64,
    pub memory_used_bytes: u64,
    pub disk_total_bytes: u64,
    pub disk_used_bytes: u64,
    pub process_count: usize,
    pub network_rx_bytes: u64,
    pub network_tx_bytes: u64,
    pub network_rx_rate_bps: u64,
    pub network_tx_rate_bps: u64,
}

/// 跨心跳周期复用的系统资源采样器，用于准确计算 CPU 占用与网络收发速率。
pub(crate) struct SystemMonitor {
    system: Option<System>,
    disks: Option<Disks>,
    networks: Option<Networks>,
    last_sample_at: Option<Instant>,
}

impl SystemMonitor {
    pub(crate) fn new() -> Self {
        let refresh = RefreshKind::nothing()
            .with_cpu(CpuRefreshKind::everything())
            .with_memory(MemoryRefreshKind::nothing().with_ram())
            .with_processes(ProcessRefreshKind::nothing());
        let system = System::new_with_specifics(refresh)
            .or_else(|_| System::new())
            .ok();
        let disks = Disks::new_with_refreshed_list()
            .or_else(|_| Disks::new())
            .ok();
        let networks = Networks::new_with_refreshed_list()
            .or_else(|_| Networks::new())
            .ok();

        Self {
            system,
            disks,
            networks,
            last_sample_at: Some(Instant::now()),
        }
    }

    /// 采集一次系统运行态快照（CPU 占用、内存、存储、进程数与网络流量）。
    pub(crate) fn collect(&mut self) -> SystemSnapshot {
        if let Some(prev) = self.last_sample_at {
            let elapsed = prev.elapsed();
            if elapsed < MINIMUM_CPU_UPDATE_INTERVAL {
                std::thread::sleep(MINIMUM_CPU_UPDATE_INTERVAL - elapsed);
            }
        }

        if let Some(system) = self.system.as_mut() {
            system.refresh_cpu_usage();
            system.refresh_memory_specifics(MemoryRefreshKind::nothing().with_ram());
            system.refresh_processes_specifics(
                ProcessesToUpdate::All,
                true,
                ProcessRefreshKind::nothing(),
            );
        }
        if let Some(disks) = self.disks.as_mut() {
            disks.refresh(true);
        }
        if let Some(networks) = self.networks.as_mut() {
            networks.refresh(true);
        }

        let now = Instant::now();
        let elapsed_secs = self
            .last_sample_at
            .map(|prev| now.duration_since(prev).as_secs_f64())
            .filter(|&secs| secs > 0.0);
        self.last_sample_at = Some(now);

        let (cpu_usage_percent, memory_total_bytes, memory_used_bytes, process_count) =
            match self.system.as_ref() {
                Some(system) => {
                    let raw_cpu = f64::from(system.global_cpu_usage());
                    let cpu = if raw_cpu.is_finite() {
                        (raw_cpu.clamp(0.0, 100.0) * 100.0).round() / 100.0
                    } else {
                        0.0
                    };
                    (
                        cpu,
                        system.total_memory(),
                        system.used_memory(),
                        system.processes().len(),
                    )
                }
                None => (0.0, 0, 0, 0),
            };

        let (disk_total_bytes, disk_used_bytes) = self
            .disks
            .as_ref()
            .map(aggregate_disks)
            .unwrap_or((0, 0));

        let (network_rx_bytes, network_tx_bytes, rx_delta, tx_delta) = self
            .networks
            .as_ref()
            .map(aggregate_networks)
            .unwrap_or((0, 0, 0, 0));
        let network_rx_rate_bps = elapsed_secs
            .map(|secs| ((rx_delta as f64) / secs).round().max(0.0) as u64)
            .unwrap_or(0);
        let network_tx_rate_bps = elapsed_secs
            .map(|secs| ((tx_delta as f64) / secs).round().max(0.0) as u64)
            .unwrap_or(0);

        SystemSnapshot {
            cpu_usage_percent,
            memory_total_bytes,
            memory_used_bytes,
            disk_total_bytes,
            disk_used_bytes,
            process_count,
            network_rx_bytes,
            network_tx_bytes,
            network_rx_rate_bps,
            network_tx_rate_bps,
        }
    }
}

fn aggregate_disks(disks: &Disks) -> (u64, u64) {
    let has_rw_disk = disks.iter()
        .any(|disk| disk.total_space() > 0 && !disk.is_read_only());

    let mut seen_names: HashSet<OsString> = HashSet::new();
    let mut total = 0u64;
    let mut used = 0u64;

    for disk in disks.iter() {
        if disk.total_space() == 0 {
            continue;
        }
        if has_rw_disk && disk.is_read_only() {
            continue;
        }
        if !seen_names.insert(disk.name().to_os_string()) {
            continue;
        }
        let disk_total = disk.total_space();
        let disk_avail = disk.available_space().min(disk_total);
        total = total.saturating_add(disk_total);
        used = used.saturating_add(disk_total - disk_avail);
    }

    (total, used)
}

fn aggregate_networks(networks: &Networks) -> (u64, u64, u64, u64) {
    let has_non_loopback = networks
        .iter()
        .any(|(name, _)| !is_loopback_interface(&name.to_string_lossy()));

    let mut total_rx = 0u64;
    let mut total_tx = 0u64;
    let mut delta_rx = 0u64;
    let mut delta_tx = 0u64;

    for (name, data) in networks.iter() {
        if has_non_loopback && is_loopback_interface(&name.to_string_lossy()) {
            continue;
        }
        total_rx = total_rx.saturating_add(data.total_received());
        total_tx = total_tx.saturating_add(data.total_transmitted());
        delta_rx = delta_rx.saturating_add(data.received());
        delta_tx = delta_tx.saturating_add(data.transmitted());
    }

    (total_rx, total_tx, delta_rx, delta_tx)
}

fn is_loopback_interface(name: &str) -> bool {
    name == "lo" || name == "lo0" || name.starts_with("lo") && name[2..].chars().all(|c| c.is_ascii_digit())
}

fn current_hostname() -> Option<String> {
    #[cfg(unix)]
    {
        unsafe extern "C" {
            fn gethostname(name: *mut std::ffi::c_char, len: usize) -> std::ffi::c_int;
        }
        let mut buf = [0u8; 256];
        // SAFETY: `buf` 是长度为 256 的可写缓冲区，指针在调用期间有效。
        let rc = unsafe { gethostname(buf.as_mut_ptr().cast::<std::ffi::c_char>(), buf.len()) };
        if rc == 0 {
            let text = match std::ffi::CStr::from_bytes_until_nul(&buf) {
                Ok(cstr) => cstr.to_string_lossy().into_owned(),
                Err(_) => String::from_utf8_lossy(&buf).into_owned(),
            };
            if let Some(hostname) = sanitize_metadata_text(&text, MAX_HOSTNAME_LENGTH) {
                return Some(hostname);
            }
        }
    }

    #[cfg(windows)]
    if let Ok(name) = std::env::var("COMPUTERNAME")
        && let Some(hostname) = sanitize_metadata_text(&name, MAX_HOSTNAME_LENGTH)
    {
        return Some(hostname);
    }

    if let Ok(name) = std::env::var("HOSTNAME")
        && let Some(hostname) = sanitize_metadata_text(&name, MAX_HOSTNAME_LENGTH)
    {
        return Some(hostname);
    }

    None
}

fn sanitize_metadata_text(raw: &str, max_chars: usize) -> Option<String> {
    let cleaned: String = raw
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(max_chars)
        .collect();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned)
    }
}
