# Expired or invalid TLS certificate

## Symptoms
- Clients fail with `SSLHandshakeException: PKIX path validation failed` or `certificate has expired`.
- All calls to one endpoint fail at the same moment, often at midnight UTC.

## Likely causes
- Certificate expired and auto-renewal failed; intermediate certificate missing; wrong certificate deployed.

## Confirm
- `openssl s_client -connect host:443` and check `notAfter`; certificate expiry metrics.

## Mitigate now
- Renew and deploy the certificate; roll back a recent certificate change.

## Permanent fix
- Automated renewal (cert-manager / ACME) and expiry alerts 30 and 7 days ahead.
