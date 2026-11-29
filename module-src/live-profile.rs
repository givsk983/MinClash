use std::env;
use std::ffi::{OsStr, c_int};
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufRead, Read, Write};
use std::os::fd::AsRawFd;
use std::os::unix::fs::{FileTypeExt, OpenOptionsExt};
use std::os::unix::net::UnixStream;
use std::path::{Path, PathBuf};
use std::process::{Command, ExitCode};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

const PROFILE_LIMIT: usize = 2 * 1024 * 1024;
const CONTROLLER_TIMEOUT: Duration = Duration::from_secs(8);
// Android's sys/file.h values. Using flock keeps this lock interoperable with the Shell applets.
const LOCK_EX: c_int = 2;
const LOCK_NB: c_int = 4;

unsafe extern "C" {
    fn flock(fd: c_int, operation: c_int) -> c_int;
}

#[derive(Clone, Copy)]
enum Failure {
    Input,
    Busy,
    Module,
    State,
    Profile,
    Rejected,
    Uncertain,
}

impl Failure {
    fn marker(self) -> &'static str {
        match self {
            Self::Input => "MINCLASH_LIVE_UNCHANGED",
            Self::Busy => "MINCLASH_LIVE_UNCHANGED_BUSY",
            Self::Module => "MINCLASH_LIVE_UNCHANGED_MODULE",
            Self::State => "MINCLASH_LIVE_UNCHANGED_STATE",
            Self::Profile => "MINCLASH_LIVE_UNCHANGED_PROFILE",
            Self::Rejected => "MINCLASH_LIVE_UNCHANGED_REJECTED",
            Self::Uncertain => "MINCLASH_LIVE_UNCERTAIN",
        }
    }
}

impl From<io::Error> for Failure {
    fn from(_: io::Error) -> Self {
        Self::Input
    }
}

fn invalid_data() -> io::Error {
    io::ErrorKind::InvalidData.into()
}

fn read_header(input: &mut impl BufRead, limit: usize) -> io::Result<String> {
    let mut line = String::new();
    input.take((limit + 1) as u64).read_line(&mut line)?;
    let value = line.strip_suffix('\n').ok_or_else(invalid_data)?;
    Ok(value.to_owned())
}

fn read_size(input: &mut impl BufRead) -> io::Result<usize> {
    let value = read_header(input, 7)?;
    value.parse::<usize>().ok().filter(|size| {
        (1..=PROFILE_LIMIT).contains(size) && value.bytes().all(|byte| byte.is_ascii_digit())
    }).ok_or_else(invalid_data)
}

fn is_hex(value: &str, length: usize) -> bool {
    value.len() == length && value.bytes().all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
}

struct Packet {
    saved: Vec<u8>,
    runtime: String,
    expected: String,
    token: Option<String>,
}

impl Packet {
    fn read(mut input: impl BufRead) -> io::Result<Self> {
        let saved_size = read_size(&mut input)?;
        let runtime_size = read_size(&mut input)?;
        let guard = read_header(&mut input, 64 + 1 + 32)?;
        let (expected, token) = match guard.split_once(':') {
            Some((digest, token)) if is_hex(token, 32) => (digest, Some(token.to_owned())),
            Some(_) => return Err(invalid_data()),
            None => (guard.as_str(), None),
        };
        if !is_hex(expected, 64) {
            return Err(invalid_data());
        }
        let mut saved = vec![0; saved_size];
        let mut runtime = vec![0; runtime_size];
        input.read_exact(&mut saved)?;
        input.read_exact(&mut runtime)?;
        if !input.fill_buf()?.is_empty() {
            return Err(invalid_data());
        }
        Ok(Self {
            saved,
            runtime: String::from_utf8(runtime).map_err(|_| invalid_data())?,
            expected: expected.to_owned(),
            token,
        })
    }
}

fn lock_actions(data: &Path) -> Result<File, Failure> {
    let lock = OpenOptions::new().write(true).create(true).truncate(false).mode(0o600)
        .open(data.join("action.lock"))?;
    // Rust's standard file locking is unsupported on Android. The live File owns the
    // descriptor until this function returns an error or the caller drops the lock.
    let deadline = Instant::now() + Duration::from_secs(3);
    loop {
        // SAFETY: lock owns an open descriptor and flock takes only integer arguments.
        if unsafe { flock(lock.as_raw_fd(), LOCK_EX | LOCK_NB) } == 0 {
            return Ok(lock);
        }
        let error = io::Error::last_os_error();
        match error.kind() {
            io::ErrorKind::WouldBlock if Instant::now() < deadline => thread::sleep(Duration::from_millis(200)),
            io::ErrorKind::Interrupted if Instant::now() < deadline => continue,
            io::ErrorKind::WouldBlock | io::ErrorKind::Interrupted => return Err(Failure::Busy),
            _ => return Err(error.into()),
        }
    }
}

fn unlink(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        result => result,
    }
}

struct StagedFile(PathBuf);

impl StagedFile {
    // Only called under action.lock. A restarted writer can safely reclaim its private staging
    // file because Mihomo receives YAML over the socket and never reads this path.
    fn write(path: PathBuf, bytes: &[u8]) -> io::Result<Self> {
        unlink(&path)?;
        let mut file = OpenOptions::new().write(true).create_new(true).mode(0o600).open(&path)?;
        let staged = Self(path);
        file.write_all(bytes)?;
        file.sync_all()?;
        Ok(staged)
    }

    fn rename_to(&self, path: &Path, directory: &File) -> io::Result<()> {
        fs::rename(&self.0, path)?;
        directory.sync_all()
    }
}

impl Drop for StagedFile {
    fn drop(&mut self) {
        let _ = unlink(&self.0);
    }
}

fn core_session(data: &Path) -> Result<String, Failure> {
    let state = fs::read_to_string(data.join("state")).map_err(|_| Failure::State)?;
    let session = fs::read_to_string(data.join("core.pid")).map_err(|_| Failure::State)?;
    if state.trim_end() != "running" || session.trim_end().is_empty() {
        return Err(Failure::State);
    }
    Ok(session)
}

fn reload_body(yaml: &str) -> Vec<u8> {
    let mut body = Vec::with_capacity(yaml.len() + 14);
    body.extend_from_slice(b"{\"payload\":\"");
    for byte in yaml.bytes() {
        match byte {
            b'"' => body.extend_from_slice(b"\\\""),
            b'\\' => body.extend_from_slice(b"\\\\"),
            b'\n' => body.extend_from_slice(b"\\n"),
            b'\r' => body.extend_from_slice(b"\\r"),
            b'\t' => body.extend_from_slice(b"\\t"),
            0..=31 => {
                const HEX: &[u8] = b"0123456789abcdef";
                body.extend_from_slice(b"\\u00");
                body.push(HEX[(byte >> 4) as usize]);
                body.push(HEX[(byte & 15) as usize]);
            }
            _ => body.push(byte),
        }
    }
    body.extend_from_slice(b"\"}");
    body
}

fn time_left(deadline: Instant) -> io::Result<Duration> {
    deadline.checked_duration_since(Instant::now()).filter(|left| !left.is_zero())
        .ok_or_else(|| io::ErrorKind::TimedOut.into())
}

fn connect_controller(path: PathBuf) -> Result<UnixStream, Failure> {
    // A full AF_UNIX accept queue can block connect. This one-shot command exits on timeout,
    // releasing action.lock even if the controller has stopped accepting connections.
    let (send, receive) = mpsc::channel();
    thread::Builder::new().spawn(move || {
        let _ = send.send(UnixStream::connect(path));
    })?;
    receive.recv_timeout(CONTROLLER_TIMEOUT).map_err(|_| Failure::State)?
        .map_err(|_| Failure::State)
}

fn reload(mut socket: UnixStream, body: &[u8]) -> io::Result<u16> {
    let deadline = Instant::now() + CONTROLLER_TIMEOUT;
    let header = format!("PUT /configs HTTP/1.0\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
    for mut bytes in [header.as_bytes(), body] {
        while !bytes.is_empty() {
            socket.set_write_timeout(Some(time_left(deadline)?))?;
            match socket.write(bytes) {
                Ok(0) => return Err(io::ErrorKind::WriteZero.into()),
                Ok(written) => bytes = &bytes[written..],
                Err(error) if error.kind() == io::ErrorKind::Interrupted => (),
                Err(error) => return Err(error),
            }
        }
    }

    let mut reply = [0; 8192];
    let mut received = 0;
    while received < reply.len() {
        socket.set_read_timeout(Some(time_left(deadline)?))?;
        match socket.read(&mut reply[received..]) {
            Ok(0) => break,
            Ok(count) => received += count,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error),
        }
        let bytes = &reply[..received];
        if bytes.windows(4).any(|window| window == b"\r\n\r\n") {
            let line = bytes.split(|byte| *byte == b'\n').next().ok_or_else(invalid_data)?;
            let line = line.strip_suffix(b"\r").ok_or_else(invalid_data)?;
            let mut fields = line.splitn(3, |byte| *byte == b' ');
            if !matches!(fields.next(), Some(b"HTTP/1.0" | b"HTTP/1.1")) {
                return Err(invalid_data());
            }
            let status = fields.next().filter(|code| code.len() == 3).ok_or_else(invalid_data)?;
            return std::str::from_utf8(status).ok().and_then(|code| code.parse().ok())
                .ok_or_else(invalid_data);
        }
    }
    Err(invalid_data())
}

fn apply(module: &Path, data: &Path, busybox: &OsStr, input: impl BufRead) -> Result<(), Failure> {
    let packet = Packet::read(input)?;
    let _lock = lock_actions(data)?;
    if module.join("disable").try_exists()? || module.join("remove").try_exists()? {
        return Err(Failure::Module);
    }
    let session = core_session(data)?;
    let socket_path = data.join("control.sock");
    if !fs::metadata(&socket_path).map_err(|_| Failure::State)?.file_type().is_socket() {
        return Err(Failure::State);
    }

    if let Some(token) = &packet.token {
        let authorization = fs::read_to_string(data.join("routing-apply.token"))?;
        if authorization.trim_end_matches('\n') != token {
            return Err(Failure::Input);
        }
    }
    let profile = data.join("config.yaml");
    let digest = Command::new(busybox).arg("sha256sum").arg(&profile).output()?;
    if !digest.status.success() {
        return Err(Failure::Input);
    }
    if digest.stdout.split(|b| *b == b' ').next() != Some(packet.expected.as_bytes()) {
        return Err(Failure::Profile);
    }

    let directory = File::open(data)?;
    let saved = StagedFile::write(data.join(".live-profile.new"), &packet.saved)?;
    let body = reload_body(&packet.runtime);
    let socket = connect_controller(socket_path)?;
    if core_session(data)? != session {
        return Err(Failure::State);
    }
    let pending_path = data.join("routing-live.pending");
    if let Some(token) = &packet.token {
        StagedFile::write(data.join(".routing-live.new"), format!("{token}\n").as_bytes())?
            .rename_to(&pending_path, &directory)?;
    }

    // The marker is durable before any request bytes are sent. A lost reply, an interrupted
    // writer, or a failed commit can then be reconciled by the existing App recovery code.
    match reload(socket, &body).map_err(|_| Failure::Uncertain)? {
        204 => (),
        // Mihomo returns 400 for decoding and parsing errors before calling ApplyConfig.
        400 => {
            if packet.token.is_some() {
                unlink(&pending_path).and_then(|()| directory.sync_all())
                    .map_err(|_| Failure::Uncertain)?;
            }
            return Err(Failure::Rejected);
        }
        _ => return Err(Failure::Uncertain),
    }
    if !matches!(core_session(data), Ok(current) if current == session) {
        return Err(Failure::Uncertain);
    }
    saved.rename_to(&profile, &directory).map_err(|_| Failure::Uncertain)
}

fn main() -> ExitCode {
    let args: Vec<_> = env::args_os().skip(1).collect();
    let result = match args.as_slice() {
        [flag] if flag == "--protocol" => {
            println!("1");
            return ExitCode::SUCCESS;
        }
        [module, data, busybox] => apply(Path::new(module), Path::new(data), busybox, io::stdin().lock()),
        _ => Err(Failure::Input),
    };
    if let Err(failure) = result {
        println!("{}", failure.marker());
        return ExitCode::FAILURE;
    }
    ExitCode::SUCCESS
}
