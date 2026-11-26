# DNS resolution failure

## Symptoms
- `UnknownHostException` or `Name or service not known` for internal or external hosts.
- Failures across many services at once, or intermittent failures under load.

## Likely causes
- DNS server or CoreDNS overloaded or down; a record deleted or changed; wrong search domain in a new config.

## Confirm
- `nslookup`/`dig` from an affected pod; CoreDNS error and latency metrics.

## Mitigate now
- Restore the record or scale DNS; roll back the config that changed host names.

## Permanent fix
- DNS caching, monitoring of DNS latency and errors, change review for records.
