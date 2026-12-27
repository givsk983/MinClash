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
            let Ok(_permit) = EXTRA.try_acquire() else { return first.await };
            // Skip potentially stalled pool slots, without changing the
            // configured upstream, outbound, TLS validation or DNS question.
            let fresh = async {
                #[cfg(feature = "doh-h2")]
                let generation = self.tls_pool.generation();
                let mut stream = self.tls_dial_handshake().await?;
                #[cfg(feature = "doh-h2")]
                if matches!(self.transport, Transport::Doh { .. })
                    && stream.ssl().selected_alpn_protocol() == Some(b"h2")
                {
                    let conn = self.doh_h2_connect(stream, generation).await?;
                    return self.doh_h2_exchange(&conn, wire, expected).await;
                }
                self.tls_message_exchange(&mut stream, wire, expected).await.map(|v| v.0)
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
