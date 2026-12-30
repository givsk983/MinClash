//! A resolver network has its own netId and cache. Never infer the caller from
//! a netd socket. Only the helper registers UIDs, and only after both binds.
use super::private_dns;
use meow_common::{TunnelMode, minclash_protection};
use meow_dns::{client::DnsClient, server};
use meow_tunnel::Tunnel;
use std::{io, net::Ipv4Addr, path::{Path,PathBuf}, process::Stdio, sync::Arc, time::Duration};
use tokio::{io::{AsyncBufReadExt, AsyncWriteExt, BufReader}, net::{TcpListener,UdpSocket}, sync::Semaphore};

fn policy(tunnel: &Tunnel) -> Option<String> {
    let resolver=tunnel.resolver();
    let apps=resolver.private_apps.as_ref()?;
    let mut names=Vec::new();
    if matches!(tunnel.mode(),TunnelMode::Rule) {
        for name in apps {
            if !name.is_empty() && name.bytes().all(|b| b.is_ascii_alphanumeric() || b"._".contains(&b)) {
                names.push(name.clone());
            }
        }
    }
    for (uid,target) in &minclash_protection::policy().apps {
        names.push(format!("{}{}",if target=="私人出口" {"+"} else {"-"},uid));
    }
    names.sort();
    Some(names.join(" "))
}

async fn query(tunnel:&Tunnel, wire:&[u8])->Option<Vec<u8>> {
    let resolver=tunnel.resolver();
    resolver.private_apps.as_ref()?;
    let reply=private_dns::answer(tunnel,private_dns::selected_node(tunnel),wire).await?;
    if !Arc::ptr_eq(&resolver,&tunnel.resolver()) {return None}
    DnsClient::system_reply(&reply)
}

async fn listen(tunnel:Tunnel,udp:UdpSocket,tcp:TcpListener)->io::Result<()> {
    let udp=Arc::new(udp);
    let permits=Arc::new(Semaphore::new(64));
    let connections=Arc::new(Semaphore::new(64));
    let mut buf=[0;4096];
    loop {
        tokio::select! {
            event=udp.recv_from(&mut buf)=>{
                let (n,src)=match event {
                    Err(e) if matches!(e.kind(),io::ErrorKind::Interrupted|io::ErrorKind::ConnectionReset|io::ErrorKind::ConnectionRefused)=>continue,
                    other=>other?,
                };
                if !src.ip().is_loopback() || n<12 {continue}
                let Ok(permit)=permits.clone().try_acquire_owned() else {continue};
                let (packet,tunnel,udp)=(buf[..n].to_vec(),tunnel.clone(),udp.clone());
                tokio::spawn(async move {
                    let _permit=permit;
                    if let Some(reply)=query(&tunnel,&packet).await {
                        let _=udp.send_to(&reply,src).await;
                    }
                });
            }
            event=tcp.accept()=>{
                let (mut stream,src)=match event {
                    Err(e) if matches!(e.kind(),io::ErrorKind::Interrupted|io::ErrorKind::ConnectionAborted|io::ErrorKind::ConnectionReset)=>continue,
                    other=>other?,
                };
                if !src.ip().is_loopback(){continue}
                let Ok(permit)=connections.clone().try_acquire_owned() else {continue};
                let permits=permits.clone();
                let tunnel=tunnel.clone();
                tokio::spawn(async move {
                    let _permit=permit;
                    let _=tokio::time::timeout(Duration::from_secs(12),async {
                        while let Ok(Some(packet))=server::read_dns_frame(&mut stream,4096).await {
                            let Ok(slot)=permits.try_acquire() else {break};
                            let Some(reply)=query(&tunnel,&packet).await else {break};
                            drop(slot);
                            if server::write_dns_frame(&mut stream,&reply).await.is_err(){break}
                        }
                    }).await;
                });
            }
        }
    }
}

fn status(dir:&Path,value:&str) {
    let tmp=dir.join("system-dns.tmp");
    if std::fs::write(&tmp,value).is_ok() {
        let _=std::fs::rename(tmp,dir.join("system-dns.state"));
    }
}

async fn session(tunnel:&Tunnel, dir:&Path, helper:&Path)->io::Result<()> {
    use std::io::Read;
    let mut bytes=[0;5];
    std::fs::File::open("/dev/urandom")?.read_exact(&mut bytes)?;
    let ip=Ipv4Addr::new(127,bytes[0].max(1),bytes[1],bytes[2].max(1));
    // A bind even on 127.x:53 conflicts with tethering's wildcard dnsmasq.
    // Reserve both sockets before asking the helper to publish the mapping.
    let port=49152 | u16::from_be_bytes([bytes[3],bytes[4]]);
    let udp=UdpSocket::bind((ip,port)).await?;
    let tcp=TcpListener::bind((ip,port)).await?;
    let mut child=tokio::process::Command::new("/system/bin/sh")
        .arg(helper).arg("--resolver-network").arg(ip.to_string()).arg(dir).arg(port.to_string())
        .env_remove("LD_LIBRARY_PATH").stdin(Stdio::piped()).stdout(Stdio::piped()).spawn()?;
    let mut input=child.stdin.take().unwrap();
    let mut output=BufReader::new(child.stdout.take().unwrap()).lines();
    let mut last=None;
    let mut revision=None;
    let worker=listen(tunnel.clone(),udp,tcp);
    tokio::pin!(worker);
    let result=loop {
        tokio::select! {
            r=&mut worker=>break r,
            line=output.next_line()=>match line {
                Ok(Some(value)) if value.starts_with("ready ") || value.starts_with("error ")=>status(dir,&value),
                Ok(Some(_))=>{},
                _=>break Err(io::Error::other("resolver helper stopped")),
            },
            _=tokio::time::sleep(Duration::from_millis(250))=>{
                let Some(current)=policy(tunnel) else {break Ok(())};
                let packages=std::fs::metadata("/data/system/packages.list").ok().and_then(|m|m.modified().ok());
                if last.as_ref()!=Some(&current) || revision!=packages {
                    if let Err(e)=input.write_all(format!("{current}\n").as_bytes()).await {break Err(e)}
                    last=Some(current);
                    revision=packages;
                }
            }
        }
    };
    drop(input);
    if tokio::time::timeout(Duration::from_secs(5),child.wait()).await.is_err() {
        let _=child.start_kill();
        let _=tokio::time::timeout(Duration::from_secs(1),child.wait()).await;
    }
    result
}

pub fn start(tunnel:Tunnel) {
    // The private resolver serves apps on the phone. Only the local core owns it.
    if meow_common::minclash_instance::current().share {return;}
    let Some(dir)=std::env::var_os("MINCLASH_DNS_DIR").map(PathBuf::from) else {return};
    let Some(helper)=std::env::var_os("MINCLASH_DNS_HELPER").map(PathBuf::from) else {return};
    tokio::spawn(async move {
        let mut off=false;
        loop {
            if tunnel.resolver().private_apps.is_some() {
                off=false;
                status(&dir,"starting");
                if session(&tunnel,&dir,&helper).await.is_err() {
                    status(&dir,"error helper");
                    tokio::time::sleep(Duration::from_secs(3)).await;
                }
            } else {
                if !off {
                    status(&dir,"off");
                    // A killed helper can leave a journal even when the next
                    // profile has no private resolver network.
                    if dir.join("system-dns.nat").exists() {
                        let mut cleanup=tokio::process::Command::new("/system/bin/sh");
                        cleanup.arg(&helper).arg("--resolver-network").arg("--cleanup").arg(&dir)
                            .env_remove("LD_LIBRARY_PATH").stdin(Stdio::null()).kill_on_drop(true);
                        if !matches!(tokio::time::timeout(Duration::from_secs(10),cleanup.status()).await,
                                     Ok(Ok(exit)) if exit.success()) {
                            status(&dir,"error cleanup");
                            tokio::time::sleep(Duration::from_secs(3)).await;
                            continue;
                        }
                    }
                    off=true;
                }
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
        }
    });
}
