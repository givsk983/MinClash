    async fn tls_exchange_pooled(
        &self,
        wire: &[u8],
        expected: &ExpectedResponse,
    ) -> Result<Message, ClientError> {
        // The caller already bounds the whole lookup, including both attempts.
        static EXTRA: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(8);
        let run = async {
            let first = self.minclash_pooled_attempt(wire, expected);
            tokio::pin!(first);
            tokio::select! {
                biased;
                result = &mut first => return result,
                _ = tokio::time::sleep(Duration::from_millis(550)) => {}
            }
            let Ok(permit) = EXTRA.try_acquire() else { return first.await };
            // Skip potentially stalled pool slots, without changing the
            // configured upstream, outbound, TLS validation or DNS question.
            let fresh = async {
                // Only a running extra attempt occupies a slot.
                let _permit = permit;
                let generation = self.tls_pool.generation();
                let mut stream = self.tls_dial_handshake().await?;
                #[cfg(feature = "doh-h2")]
                if matches!(self.transport, Transport::Doh { .. })
                    && stream.ssl().selected_alpn_protocol() == Some(b"h2")
                {
                    let conn = self.doh_h2_connect(stream, generation).await?;
                    let answer = self.doh_h2_exchange(&conn, wire, expected).await?;
                    // The extra dial proved a working path while the shared
                    // conn stalled. Hand it to later queries so they skip the
                    // 550 ms wait. A live dial publishes its own conn; queries
                    // in flight keep their reference to the old one.
                    if !self.tls_pool_disabled {
                        let mut slot = self.doh_h2.lock();
                        let current = self.tls_pool.generation();
                        let dialing = matches!(&*slot,
                            DohH2Slot::Dialing(active, pending)
                                if *active == current && pending.has_changed().is_ok());
                        if conn.generation == current && !dialing {
                            *slot = DohH2Slot::Ready(Arc::clone(&conn));
                        }
                    }
                    return Ok(answer);
                }
                let start = Instant::now();
                let (response, reusable) = self.tls_message_exchange(&mut stream, wire, expected).await?;
                if reusable && !self.tls_pool_disabled {
                    self.tls_pool.push(PoolEntry {
                        element: PooledTls { stream, est_rtt: start.elapsed() },
                        generation,
                    }).await;
                }
                Ok(response)
            };
            tokio::pin!(fresh);
            tokio::select! {
                result = &mut first => match result {
                    Err(ClientError::Io(_)) | Err(ClientError::Timeout(_)) => fresh.await,
                    other => other,
                },
                result = &mut fresh => match result {
                    Ok(answer) => Ok(answer),
                    Err(_) => first.await,
                },
            }
        };
        run.await
    }
