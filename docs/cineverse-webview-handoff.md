# Cineverse WebView handoff

The Cineverse play API returns `401` to the native CloudStream HTTP runtime
while the same public watch page succeeds in Chromium. The difference is a
browser client or connection signal that is not exposed by the request and
should not be approximated with header spoofing. The provider therefore keeps
native link extraction disabled.

The plugin now marks both Cineverse providers with `usesWebView = true` and
stores a validated, credential-free publisher watch URL in every new movie or
episode `data` value. The URL is restricted to the matching publisher host,
HTTPS, the `/watch/{id}/{slug}` route, and the public `vod_type=` query. No
cookies, tokens, signed media URLs, or encrypted responses are handed to the
host.

CloudStream 4.8's pinned `MainAPI` has no plugin-side WebView playback
callback or WebView `ExtractorLinkType`. Its `usesWebView` property is only a
provider availability flag. Completing playback requires a small host change:

1. Before calling `loadLinks`, detect a provider that opts into a Cineverse
   WebView handoff.
2. Read the movie or episode `data` value and verify the same origin and route
   constraints used by the plugin.
3. Open that URL in the existing embedded `WebviewFragment`.
4. Keep native `loadLinks` handling for providers that return media links.

Until that host action exists, the plugin reports a clear error from
`loadLinks` rather than publishing a website URL as a fake video link. The
existing publisher JavaScript then remains responsible for the play API,
decryption, HLS selection, captions, and any future DRM flow.
