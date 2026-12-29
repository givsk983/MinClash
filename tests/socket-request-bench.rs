//! Android ARM64 only. Invoked in a disposable namespace by real-core-check.
use std::io::{Read, Write, BufRead, BufReader};
use std::os::fd::OwnedFd;
use std::os::unix::net::{UnixListener, UnixStream};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

const GET: &[u8] = b"GET /version HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n";
const COUNT: usize = 30;

fn cpu_us() -> i64 {
    // Linux arm64 getrusage(RUSAGE_CHILDREN), timeval { long sec, usec }.
    // Only completed children of this test driver are counted, never meow.
    unsafe extern "C" { fn getrusage(who: i32, usage: *mut i64) -> i32; }
    let mut usage = [0i64; 32];
    assert_eq!(unsafe { getrusage(-1, usage.as_mut_ptr()) }, 0);
    (usage[0]+usage[2])*1_000_000 + usage[1]+usage[3]
}

fn request(helper: &str, path: &str) {
    let mut c = Command::new(helper).arg(path).stdin(Stdio::piped()).stdout(Stdio::piped()).spawn().unwrap();
    c.stdin.take().unwrap().write_all(GET).unwrap();
    let result = c.wait_with_output().unwrap();
    assert!(result.status.success());
    assert!(result.stdout.starts_with(b"HTTP/1.1 200 ") || result.stdout.starts_with(b"HTTP/1.0 200 "));
}

fn resident(path: &str, pid: &str, count: usize, paced: bool) {
    let (mut client, server) = UnixStream::pair().unwrap();
    client.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
    let mut worker = Command::new("./live-profile").args(["--supervisor","resident"])
        .stdin(Stdio::from(OwnedFd::from(server))).spawn().unwrap();
    let mut input = BufReader::new(client.try_clone().unwrap());
    writeln!(client,"begin {pid} 0 0 minclash0 20882 {path} fixture").unwrap();
    let mut line = String::new();
    loop {
        line.clear();
        assert!(input.read_line(&mut line).unwrap()>0);
        if matches!(line.trim(),"end" | "ip") { break; }
        assert_ne!(line.trim(),"gone");
    }
    for _ in 0..count {
        writeln!(client,"controller").unwrap();
        line.clear();
        input.read_line(&mut line).unwrap();
        assert_eq!(line.trim(),"ok");
        if paced { std::thread::sleep(Duration::from_millis(100)); }
    }
    drop(input);
    drop(client);
    assert!(worker.wait().unwrap().success());
}

fn transfer(path: &str, listener: &UnixListener, size: usize, early: bool) {
    let mut child = Command::new("./bin/socket-request").arg(path).stdin(Stdio::piped())
        .stdout(Stdio::piped()).spawn().unwrap();
    let (mut peer, _) = listener.accept().unwrap();
    let mut stdin = child.stdin.take().unwrap();
    let payload: Vec<u8> = (0..131075).map(|n| n as u8).collect();
    let server = std::thread::spawn(move || {
        if !early {
            let mut received = vec![0; payload.len()];
            peer.read_exact(&mut received).unwrap();
            assert_eq!(received,payload);
            peer.set_nonblocking(true).unwrap();
            assert_eq!(peer.read(&mut [0]).unwrap_err().kind(),std::io::ErrorKind::WouldBlock);
            peer.set_nonblocking(false).unwrap();
        }
        let bytes: Vec<u8> = (0..size).map(|i| i as u8).collect();
        peer.write_all(&bytes).unwrap();
    });
    if !early {
        stdin.write_all(&(0..131075).map(|n| n as u8).collect::<Vec<_>>()).unwrap();
        drop(stdin);
    }
    let result = child.wait_with_output().unwrap();
    server.join().unwrap();
    assert_eq!(result.status.success(),size<=16*1024*1024);
    if result.status.success() { assert!(result.stdout.iter().copied().eq((0..size).map(|i| i as u8))); }
}

fn main() {
    let dir = std::env::args().nth(1).unwrap();
    assert!(dir.starts_with("/data/local/tmp/minclash-supervisor."));
    let pid = std::env::args().nth(2).unwrap();
    if std::env::args().nth(3).as_deref() == Some("paced") {
        let start = Instant::now();
        let before = cpu_us();
        resident(&dir, &pid, 35, true);
        println!("PROBES count=35 elapsed_us={} helper_cpu_us={}", start.elapsed().as_micros(), cpu_us()-before);
        return;
    }
    let path = format!("{dir}/control.sock");
    let mock = format!("{dir}/relay.sock");
    let listener = UnixListener::bind(&mock).unwrap();
    transfer(&mock,&listener,8193,true);
    transfer(&mock,&listener,16*1024*1024,false);
    transfer(&mock,&listener,16*1024*1024+1,false);
    println!("PASS: early response, binary input, no half-close, exact 16 MiB and overflow.");
    let run = |which: &str, n| match which {
        "resident" => resident(&dir,&pid,n,false),
        helper => for _ in 0..n { request(helper,&path); },
    };
    let names = ["./baseline","./bin/socket-request","resident"];
    for name in names { run(name,1); }
    for round in 0..6 {
        for i in 0..3 {
            let name = names[(i+round)%3];
            let cpu = cpu_us();
            let start = Instant::now();
            run(name,COUNT);
            println!("BENCH {round} {name} {COUNT} {} {}",start.elapsed().as_micros(),cpu_us()-cpu);
        }
    }
}
