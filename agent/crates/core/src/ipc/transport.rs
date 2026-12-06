#[cfg(unix)]
use std::fs;
use std::io;
#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;
#[cfg(unix)]
use std::path::Path;
use std::pin::Pin;
use std::task::{Context, Poll};
#[cfg(windows)]
use std::time::Duration;

use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
#[cfg(windows)]
use tokio::net::windows::named_pipe::{
    ClientOptions, NamedPipeClient, NamedPipeServer, ServerOptions,
};
#[cfg(unix)]
use tokio::net::{UnixListener, UnixStream};

use crate::error::IpcError;
use crate::ipc::IpcAddr;

/// 跨平台本地 IPC 服务端监听器（对外不暴露平台 `cfg` 差异）。
pub struct IpcListener {
    addr: IpcAddr,
    inner: ListenerInner,
}

enum ListenerInner {
    #[cfg(unix)]
    Unix(UnixListener),
    #[cfg(windows)]
    NamedPipe {
        pipe_name: String,
        server: NamedPipeServer,
    },
}

impl IpcListener {
    /// 准备监听地址并绑定本地 IPC 通道；若已有存活实例占用则返回 [`IpcError::AlreadyInUse`]。
    pub async fn bind(addr: &IpcAddr) -> Result<Self, IpcError> {
        addr.prepare()?;

        match addr {
            #[cfg(unix)]
            IpcAddr::UnixSocket(path) => {
                cleanup_stale_unix_socket(path, addr).await?;
                let listener = UnixListener::bind(path)?;
                // 限制仅当前用户可读写连接该 socket 文件。
                fs::set_permissions(path, fs::Permissions::from_mode(0o600))?;
                Ok(Self {
                    addr: addr.clone(),
                    inner: ListenerInner::Unix(listener),
                })
            }
            #[cfg(windows)]
            IpcAddr::NamedPipe(pipe_name) => {
                // 使用 first_pipe_instance(true) 防止多实例同时绑定同一个命名管道。
                let server = ServerOptions::new()
                    .first_pipe_instance(true)
                    .create(pipe_name)
                    .map_err(|err| {
                        if err.kind() == io::ErrorKind::PermissionDenied
                            || err.kind() == io::ErrorKind::AddrInUse
                        {
                            IpcError::AlreadyInUse(addr.clone())
                        } else {
                            IpcError::Io(err)
                        }
                    })?;
                Ok(Self {
                    addr: addr.clone(),
                    inner: ListenerInner::NamedPipe {
                        pipe_name: pipe_name.clone(),
                        server,
                    },
                })
            }
            #[allow(unreachable_patterns)]
            _ => Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "unsupported IPC address for current platform",
            )
            .into()),
        }
    }

    /// 返回当前监听器绑定的 IPC 地址。
    pub fn addr(&self) -> &IpcAddr {
        &self.addr
    }

    /// 等待并接收下一个客户端连接。
    pub async fn accept(&mut self) -> Result<IpcStream, IpcError> {
        match &mut self.inner {
            #[cfg(unix)]
            ListenerInner::Unix(listener) => {
                let (stream, _) = listener.accept().await?;
                Ok(IpcStream(StreamInner::Unix(stream)))
            }
            #[cfg(windows)]
            ListenerInner::NamedPipe { pipe_name, server } => {
                server.connect().await?;
                // Windows 命名管道每次仅能服务一个连接，连接建立后需立即创建下一个监听实例接力。
                let next_server = ServerOptions::new().create(pipe_name)?;
                let connected = std::mem::replace(server, next_server);
                Ok(IpcStream(StreamInner::NamedPipeServer(connected)))
            }
        }
    }
}

#[cfg(unix)]
impl Drop for IpcListener {
    fn drop(&mut self) {
        // 正常退出或监听器销毁时清理 Unix socket 文件，避免留下僵死文件。
        if let IpcAddr::UnixSocket(path) = &self.addr {
            let _ = fs::remove_file(path);
        }
    }
}

#[cfg(unix)]
async fn cleanup_stale_unix_socket(path: &Path, addr: &IpcAddr) -> Result<(), IpcError> {
    if fs::symlink_metadata(path).is_err() {
        return Ok(());
    }

    // 尝试探测连接以区分“仍在运行的实例”和“进程崩溃遗留的僵死 socket”。
    match UnixStream::connect(path).await {
        Ok(_) => Err(IpcError::AlreadyInUse(addr.clone())),
        Err(err)
            if matches!(
                err.kind(),
                io::ErrorKind::ConnectionRefused | io::ErrorKind::NotFound
            ) =>
        {
            fs::remove_file(path)?;
            Ok(())
        }
        Err(err) => Err(IpcError::Io(err)),
    }
}

/// 跨平台异步 IPC 双向字节流，统一实现了 [`AsyncRead`] 与 [`AsyncWrite`]。
pub struct IpcStream(StreamInner);

enum StreamInner {
    #[cfg(unix)]
    Unix(UnixStream),
    #[cfg(windows)]
    NamedPipeServer(NamedPipeServer),
    #[cfg(windows)]
    NamedPipeClient(NamedPipeClient),
}

impl IpcStream {
    /// 作为客户端连接到指定本地 IPC 地址。
    pub async fn connect(addr: &IpcAddr) -> Result<Self, IpcError> {
        match addr {
            #[cfg(unix)]
            IpcAddr::UnixSocket(path) => {
                let stream = UnixStream::connect(path).await?;
                Ok(Self(StreamInner::Unix(stream)))
            }
            #[cfg(windows)]
            IpcAddr::NamedPipe(pipe_name) => {
                // 服务端切换下一个管道实例瞬间可能返回 ERROR_PIPE_BUSY (231)，短暂等待后重试。
                const ERROR_PIPE_BUSY: i32 = 231;
                const MAX_RETRIES: usize = 20;

                for attempt in 0..=MAX_RETRIES {
                    match ClientOptions::new().open(pipe_name) {
                        Ok(client) => return Ok(Self(StreamInner::NamedPipeClient(client))),
                        Err(err)
                            if err.raw_os_error() == Some(ERROR_PIPE_BUSY)
                                && attempt < MAX_RETRIES =>
                        {
                            tokio::time::sleep(Duration::from_millis(50)).await;
                        }
                        Err(err) => return Err(IpcError::Io(err)),
                    }
                }
                unreachable!()
            }
            #[allow(unreachable_patterns)]
            _ => Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "unsupported IPC address for current platform",
            )
            .into()),
        }
    }
}

impl AsyncRead for IpcStream {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        match &mut self.0 {
            #[cfg(unix)]
            StreamInner::Unix(stream) => Pin::new(stream).poll_read(cx, buf),
            #[cfg(windows)]
            StreamInner::NamedPipeServer(stream) => Pin::new(stream).poll_read(cx, buf),
            #[cfg(windows)]
            StreamInner::NamedPipeClient(stream) => Pin::new(stream).poll_read(cx, buf),
        }
    }
}

impl AsyncWrite for IpcStream {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        match &mut self.0 {
            #[cfg(unix)]
            StreamInner::Unix(stream) => Pin::new(stream).poll_write(cx, buf),
            #[cfg(windows)]
            StreamInner::NamedPipeServer(stream) => Pin::new(stream).poll_write(cx, buf),
            #[cfg(windows)]
            StreamInner::NamedPipeClient(stream) => Pin::new(stream).poll_write(cx, buf),
        }
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        match &mut self.0 {
            #[cfg(unix)]
            StreamInner::Unix(stream) => Pin::new(stream).poll_flush(cx),
            #[cfg(windows)]
            StreamInner::NamedPipeServer(stream) => Pin::new(stream).poll_flush(cx),
            #[cfg(windows)]
            StreamInner::NamedPipeClient(stream) => Pin::new(stream).poll_flush(cx),
        }
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        match &mut self.0 {
            #[cfg(unix)]
            StreamInner::Unix(stream) => Pin::new(stream).poll_shutdown(cx),
            #[cfg(windows)]
            StreamInner::NamedPipeServer(stream) => Pin::new(stream).poll_shutdown(cx),
            #[cfg(windows)]
            StreamInner::NamedPipeClient(stream) => Pin::new(stream).poll_shutdown(cx),
        }
    }
}

#[cfg(test)]
mod tests {
    #[cfg(unix)]
    use std::env;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    use super::*;

    fn test_addr(name: &str) -> (IpcAddr, Option<std::path::PathBuf>) {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let id = COUNTER.fetch_add(1, Ordering::Relaxed);
        let pid = std::process::id();

        #[cfg(unix)]
        {
            let dir = env::temp_dir().join(format!("flowloom-ipc-{pid}-{id}"));
            let sock = dir.join(format!("{name}.sock"));
            (IpcAddr::UnixSocket(sock), Some(dir))
        }

        #[cfg(windows)]
        {
            let pipe = format!(r"\\.\pipe\flowloom-test-{pid}-{id}-{name}");
            (IpcAddr::NamedPipe(pipe), None)
        }
    }

    #[tokio::test]
    async fn listener_and_client_exchange_bytes() {
        let (addr, cleanup_dir) = test_addr("echo");
        let mut listener = IpcListener::bind(&addr).await.unwrap();

        let server = tokio::spawn(async move {
            let mut conn = listener.accept().await.unwrap();
            let mut buf = [0u8; 4];
            conn.read_exact(&mut buf).await.unwrap();
            assert_eq!(&buf, b"ping");
            conn.write_all(b"pong").await.unwrap();
            conn.flush().await.unwrap();
        });

        let mut client = IpcStream::connect(&addr).await.unwrap();
        client.write_all(b"ping").await.unwrap();
        client.flush().await.unwrap();

        let mut reply = [0u8; 4];
        client.read_exact(&mut reply).await.unwrap();
        assert_eq!(&reply, b"pong");

        server.await.unwrap();
        if let Some(dir) = cleanup_dir {
            let _ = std::fs::remove_dir_all(dir);
        }
    }

    #[tokio::test]
    async fn listener_accepts_multiple_sequential_clients() {
        let (addr, cleanup_dir) = test_addr("multi");
        let mut listener = IpcListener::bind(&addr).await.unwrap();

        let server = tokio::spawn(async move {
            for expected in [b"msg1", b"msg2"] {
                let mut conn = listener.accept().await.unwrap();
                let mut buf = [0u8; 4];
                conn.read_exact(&mut buf).await.unwrap();
                assert_eq!(&buf, expected);
                conn.write_all(b"ack!").await.unwrap();
            }
        });

        for payload in [b"msg1", b"msg2"] {
            let mut client = IpcStream::connect(&addr).await.unwrap();
            client.write_all(payload).await.unwrap();
            let mut ack = [0u8; 4];
            client.read_exact(&mut ack).await.unwrap();
            assert_eq!(&ack, b"ack!");
        }

        server.await.unwrap();
        if let Some(dir) = cleanup_dir {
            let _ = std::fs::remove_dir_all(dir);
        }
    }

    #[tokio::test]
    async fn rejects_binding_when_another_listener_is_active() {
        let (addr, cleanup_dir) = test_addr("inuse");
        let _listener = IpcListener::bind(&addr).await.unwrap();

        let err = match IpcListener::bind(&addr).await {
            Ok(_) => panic!("expected binding active address to fail"),
            Err(err) => err,
        };
        assert!(matches!(err, IpcError::AlreadyInUse(_)));

        if let Some(dir) = cleanup_dir {
            let _ = std::fs::remove_dir_all(dir);
        }
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn cleans_up_stale_socket_and_removes_file_on_drop() {
        let (addr, cleanup_dir) = test_addr("stale");
        addr.prepare().unwrap();

        let IpcAddr::UnixSocket(ref path) = addr else {
            unreachable!();
        };

        // 模拟异常崩溃后遗留在磁盘上的僵死 socket 文件。
        {
            let _std_listener = std::os::unix::net::UnixListener::bind(path).unwrap();
        }
        assert!(path.exists());

        let listener = IpcListener::bind(&addr).await.unwrap();
        assert!(path.exists());
        let mode = fs::metadata(path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);

        drop(listener);
        assert!(!path.exists());

        if let Some(dir) = cleanup_dir {
            let _ = std::fs::remove_dir_all(dir);
        }
    }
}
