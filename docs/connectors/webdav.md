# webdav connector

WebDAV servers (RFC 4918), such as Apache `mod_dav`, Nextcloud and ownCloud. They can be archived from and archived to.

| | |
| --- | --- |
| Id | `webdav` |
| Presets | `webdav` (any server), `nextcloud`, `owncloud` |
| Kind | `REMOTE_FS`; archive source and target, without cold tiers |
| Stubs | `NONE`: archiving copies files and leaves the originals |
| Location | A folder below the WebDAV URL, such as `/archive`, or `/` for all of it. It is created on the first write. |
| Endpoint | Required: the WebDAV URL. `https`, except on this machine. |

The presets use the same protocol and differ only in name. Typical URLs:

| Server | WebDAV URL |
| --- | --- |
| Nextcloud | `https://cloud.example.com/remote.php/dav/files/<user name>`; **Files settings** shows it under **WebDAV** |
| ownCloud | `https://cloud.example.com/remote.php/dav/files/<user name>` |
| Apache | The address of the folder with `Dav On`, such as `https://files.example.com/dav` |

On Apache, also set `DirectoryIndex disabled` for that folder. Otherwise Apache answers for the index page of a folder
that has one, with HTTP 405, and the connector cannot list it.

If the server is installed in a subfolder, that comes first: `https://example.com/nextcloud/remote.php/dav/files/alice`.

## Credentials

| Kind | Fields |
| --- | --- |
| `basic` | `username`, `password` (secret): HTTP Basic authentication. |

- Passwords are sent with every request, so the URL must be `https`. Plain `http` is only accepted for `localhost`,
  `127.0.0.1` and `::1`.
- **Digest authentication is not supported**, nor are client certificates, bearer tokens and public share links. A
  server that only offers Digest answers with HTTP 401, which is reported as `CREDENTIALS`.
- For Nextcloud, create an app password under **Personal settings > Security**. It is needed with two-factor
  authentication, can be revoked on its own, and is faster, since Nextcloud checks normal passwords slowly each time.

## Settings

`max-retries` (default 6), `connect-timeout` (30s) and `request-timeout` (10m), as `KOONJ_CONNECTOR_WEBDAV_<SETTING>`.
An upload has to finish within `request-timeout`, so raise it for large files on slow links.

## Listings

Folders are listed one level at a time (`PROPFIND` with `Depth: 1`), because many servers refuse `Depth: infinity`.

- Addresses in listings are only used for the names they contain. A listing with an address on another host or outside
  the requested folder fails.
- Listings with a DTD are refused, so XML entities and external files are never read.
- A listing fails, rather than leaving entries out, when the server reports an error for an entry, no size for a file,
  or a name that is not UTF-8. Names with a backslash, which connectors cannot address, are skipped with a warning.
- WebDAV does not report symbolic links or access times. Links look like the files and folders they point to, so avoid
  links that lead back to a folder above them: a scan would list its files again and again.

Redirects are not followed, so credentials and file contents stay with the configured host. If the server redirects, use
the final URL as the endpoint. The one exception is a redirect that only adds a trailing slash to a folder, as Apache
sends: the connector repeats the request at the configured host.

## Transfers

Uploads are staged first, then sent to a file under `.koonj-transfer/` in the connection's folder, checked for size, and
moved over the target. Scans hide that folder. Servers differ in how they replace a file: RFC 4918 deletes the old one
before the move, so readers can briefly find no file, and a server that fails between the two steps loses the old file.

WebDAV has no request that deletes or replaces only files, so the connector looks first, and refuses folders. Do not let
other programs turn a file into a folder of the same name at that moment: the server would delete it with its contents.

`MOVE` names its target with a full URL. Behind a proxy that ends TLS, `mod_dav` can answer with HTTP 502, because the
URL starts with `https` and the request reached it over `http`. Have the proxy keep the `Host` header and rewrite the
`Destination` header, for example with `RequestHeader edit Destination ^https: http: early` in Apache.

Proxies and servers can also limit upload sizes; a refused upload fails with HTTP 413 and leaves nothing behind. Files
are sent in one request: Nextcloud's chunked upload is not used.

`providerChecksums` is empty. Nextcloud can return checksums, but they are ones that clients sent, which it stores
without checking.

## Testing

`WebDavConformanceTest` runs the TCK in every build against an in-memory server (`FakeWebDav`).
`WebDavLiveConformanceTest` runs it against a real server when `WEBDAV_TEST_ENDPOINT`, `WEBDAV_TEST_PATH`,
`WEBDAV_TEST_USER` and `WEBDAV_TEST_PASSWORD` are set. Use an empty, disposable folder.
