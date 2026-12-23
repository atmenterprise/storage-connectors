# hdfs connector

Apache Hadoop HDFS, through the WebHDFS REST API that the NameNode, HttpFS and Apache Knox serve, and HPE Ezmeral Data
Fabric (formerly MapR) through HttpFS. It can be archived from and archived to.

| | |
| --- | --- |
| Id | `hdfs` |
| Presets | `webhdfs` (the NameNode, such as `http://namenode:9870`), `httpfs` (a gateway, such as `http://gateway:14000`), `knox` (such as `https://knox:8443/gateway/default`), `ezmeral` (HPE Ezmeral Data Fabric through its HttpFS service, such as `https://node:14000`) |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | An absolute HDFS path, such as `/archive/team-a` |
| Endpoint | Required: the WebHDFS, HttpFS or Knox URL, without `/webhdfs/v1`. `https` for clusters with TLS (swebhdfs). |

The connector talks REST rather than embedding the Hadoop client, which would add about 50 MB and a JVM-wide login
state (`UserGroupInformation`) to every host. The presets differ only in name; they use the same protocol.

## Credentials

| Kind or mode | Fields |
| --- | --- |
| `simple` | `userName`. For clusters without Kerberos, which trust the name given. |
| `kerberos-keytab` | `principal`, `keytab` (secret, base64): SPNEGO with a keytab. |
| `kerberos-ticket-cache` | None. SPNEGO with the host user's ticket cache (`kinit`). |
| `delegation-token` | `token` (secret): an HDFS delegation token the host obtains and renews. |
| `basic` | `username`, `password` (secret): for Knox, HttpFS on Ezmeral, or gateways behind a proxy. Only over `https`. |

Kerberos uses the host JVM's Kerberos configuration (`/etc/krb5.conf`, or `-Djava.security.krb5.conf`) for the realm
and KDCs, and asks for a ticket for `HTTP/<endpoint host>`. Each connection logs in with its own JAAS configuration,
so connections with different principals coexist and nothing JVM-wide is changed. A keytab is written to a private
`rw-------` file for as long as the connection is open, because the Kerberos login module reads keytabs from files,
and the connector logs in again before the ticket-granting ticket expires.

## DataNodes

The NameNode redirects reads and writes to DataNodes. The connector follows these redirects itself: it checks each
DataNode host with the host's allow-list (`ConnectorContext.checkHost`), and sends credentials
only to the configured endpoint. The NameNode puts what DataNodes need (the user name or a delegation token) into
the redirect. Hosts that cannot reach the DataNodes should use HttpFS or Knox, which carry the data themselves.

With NameNode high availability, point the connection at HttpFS, Knox or the active NameNode: a standby NameNode
answers with `StandbyException`, which surfaces as `ACCESS_DENIED`.

## HPE Ezmeral Data Fabric

Ezmeral has no NameNode, so the `ezmeral` preset needs the HttpFS service (the `mapr-httpfs` package) on a cluster node.
Enter that node's URL, such as `https://node:14000`, and a path in the cluster's file system. Secure clusters accept a
user name and password by default, so use `basic`; clusters that set up Kerberos for HttpFS can use the Kerberos kinds.
MapR tickets (`maprsasl`) are not supported. The host JVM must trust the certificate that HttpFS presents.

The preset is tested against a fake that behaves like HttpFS, not against a real Ezmeral cluster.

## Settings

`max-retries` (default 6), `connect-timeout` (30s) and `request-timeout` (10m), as `KOONJ_CONNECTOR_HDFS_<SETTING>`.

## Transfers

Uploads are staged first, then written to a file under `.koonj-transfer/` in the connection's directory, checked
for size, and renamed over the target with `renameoptions=OVERWRITE`, which HDFS applies atomically. Servers that
ignore rename options, such as HttpFS, get the old file moved aside first and put back if the rename fails.
Directories are listed with `LISTSTATUS_BATCH` in pages, falling back to `LISTSTATUS` where it is missing. Symbolic
links are reported as `SYMLINK` entries and not followed.

Scans report access times, which the NameNode updates at most once per `dfs.namenode.accesstime.precision` (an hour by
default). Clusters that set it to `0` do not record them, so none are reported.

HDFS keeps a composite checksum (MD5 of MD5s of CRC32Cs per block) that depends on the block size and has no
`ProviderChecksum` algorithm, so `providerChecksums` is empty.

## Testing

`HdfsConformanceTest` runs the TCK in every build against an in-memory NameNode and DataNode (`FakeWebHdfs`).
`HdfsLiveConformanceTest` runs it against a real cluster when `HDFS_TEST_ENDPOINT`, `HDFS_TEST_PATH` and
`HDFS_TEST_USER` are set.
