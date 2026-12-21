    #[tokio::test]
    async fn private_dns_lab() {
        let apps = vec!["app.a".to_owned()];
        assert!(selected(Some(OUTLET),false,None,&apps));
        assert!(!selected(Some("Public"),true,Some("app.a"),&apps));
        assert!(!selected(None,false,Some("app.a"),&apps));
        assert!(!selected(None,true,None,&apps));
        let ask = |name: &str, node: usize| {
            let i = if selected(None,true,Some(name),&apps) { node } else { 0 };
            async move {
                let port = std::env::var(format!("LAB{i}")).unwrap_or_else(|_| "0".into()).parse().unwrap();
                if i == 0 {
                    let endpoint = ("127.0.0.1".parse::<IpAddr>().unwrap(),port).into();
                    let client = DnsClient::doh(endpoint,"1.1.1.1","/dns-query")
                        .with_tls_additional_roots(std::fs::read(std::env::var("ROOT_DER").unwrap()).unwrap());
                    let result = client.query("same.test",RecordType::A).await.ok()?.to_bytes().ok()?;
                    return result.last().copied();
                }
                let p = Arc::new(LoopProxy { port, seen: Default::default(), health: meow_common::ProxyHealth::new() });
                let wire = b"\x12\x34\x01\0\0\x01\0\0\0\0\0\0\x04same\x04test\0\0\x01\0\x01";
                DnsClient::private_wire(p, wire).await.map(|r| *r.last().unwrap())
            }
        };
        assert_eq!(tokio::join!(ask("app.a",1),ask("app.b",1)),(Some(11),Some(10)));
        assert_eq!(ask("app.a",1).await,Some(11));
        let port = std::env::var("LAB1").unwrap().parse().unwrap();
        for kind in [16u8,28,64,65] {
            let p = Arc::new(LoopProxy { port, seen: Default::default(), health: meow_common::ProxyHealth::new() });
            let mut q = *b"\x12\x34\x01\0\0\x01\0\0\0\0\0\0\x04same\x04test\0\0\x01\0\x01";
            q[24] = kind;
            let response = DnsClient::private_wire(p, &q).await.unwrap();
            assert_eq!(response[24],kind);
            assert_eq!(response[3] & 15,0);
        }
        let t = std::time::Instant::now();
        assert_eq!(ask("app.a",2).await,Some(12));
        println!("first B response {:?}",t.elapsed());
        for failure in [3,4] {
            assert_eq!(tokio::join!(ask("app.a",failure),ask("app.b",failure)),(None,Some(10)));
        }
    }
