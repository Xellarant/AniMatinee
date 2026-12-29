# Cineverse playback investigation

## Result

Native playback is not currently reliable from the CloudStream/Kotlin HTTP
runtime. The public browser player can obtain an HLS response for both
publishers, but the play API rejects the same request when it is sent by
native clients.

The current Cineverse provider therefore remains a catalog preview with a
website playback handoff. No extractor or resolver was added from this spike.

## Reproduction

The comparison used one public free title from each publisher:

- RetroCrush: `DMR00001415`, *The Birth of Astro Boy*
- Midnight Pulp: `TFD00001092`, *Santa Claus Conquers the Martians*

An isolated headless Chromium session loaded each public watch page and
observed a `POST` to:

`/api/75a384057459ae8e69fb9a98a249b4f4`

Both browser requests returned HTTP `200` over HTTP/2 with an
`application/json` response.

The observed browser request used these header names:

`Accept`, `cauth`, `Content-Type`, `datatype`, `mp-tag`, `Referer`,
`sec-ch-ua`, `sec-ch-ua-mobile`, `sec-ch-ua-platform`, `type`, and
`User-Agent`.

`Referer` pointed to the publisher watch page. No `Cookie` or `Origin` header
was present in the captured set. The `sec-ch-*` values and user agent were
browser-generated client hints; `cauth`, `mp-tag`, `type`, and `datatype` were
also replayed exactly as observed, without exposing their values here.

The request body used `Content-Type: application/json` and was UTF-8 JSON with
top-level `EventType` and `Properties` fields. The properties included the
title or episode identifier, device metadata, session metadata, timestamps and
publisher-specific playback fields. Values were kept in memory and were not
printed or committed.

The browser reached the API directly: no redirect was observed before the
successful response. Native requests also reached the API and received the
authorization response directly, so this was not a redirect or a TLS
certificate failure. The capture did not include enough information to
identify the browser's negotiated TLS version, cipher suite, or connection
fingerprint.

The exact captured body and header values were replayed through a native
HTTP/1.1 request. Both publishers returned HTTP `401`. The same captured
request was also sent through .NET `HttpClient` using HTTP/2 and HTTP/1.1:

| Publisher | Browser | .NET HTTP/2 | .NET HTTP/1.1 |
| --- | --- | --- | --- |
| RetroCrush | `200 / h2` | `401 / 2.0` | `401 / 1.1` |
| Midnight Pulp | `200 / h2` | `401 / 2.0` | `401 / 1.1` |

The browser request did not expose a `Cookie` header. Adding browser client
hints and replaying the captured headers did not change the native result.
These observations rule out HTTP version, body shape, and the visible header
set as sufficient explanations. The remaining difference is probably a
connection or client fingerprint signal, such as TLS/HTTP2 behavior, although
the exact server-side signal is not exposed by the response. Reproducing that
signal with an OkHttp client would be brittle and could require bypassing a
server challenge or authentication control, so it is not suitable for a
native resolver.

## Playback after API access

The browser-side response is decryptable using the published client-side
routine. The sampled responses contained HTTPS HLS master playlists hosted on
the Cineverse CDN and subtitle or caption URLs. A bounded manifest request
returned HTTP `206` for each sample. Neither sample returned DRM metadata or
caused a license request.

If the play API becomes accessible to native clients, the implementation path
is straightforward:

1. Parse the watch page and its `__NEXT_DATA__`.
2. Build the published play request.
3. Decode the response.
4. Validate the returned HTTPS URL against the expected Cineverse CDN host and
   title path.
5. Emit an `ExtractorLink` of type `M3U8`.
6. Emit the returned subtitle and caption URLs.
7. Keep a separate branch for responses that advertise DRM metadata.

## Recommended fallback

The smallest reliable fallback is to keep playback on the publisher watch
page. A future CloudStream host feature could provide a WebView or Custom Tab
handoff so the publisher's own JavaScript and browser network stack perform
the play request. A Kotlin plugin cannot create that browser context through
`loadLinks` alone, so a native resolver should wait for either a supported
WebView integration point or a confirmed server-compatible HTTP client.
