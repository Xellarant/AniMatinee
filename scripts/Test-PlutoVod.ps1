#requires -Version 5.1
# SPDX-License-Identifier: GPL-3.0-or-later
<#
.SYNOPSIS
Checks the public Pluto TV US guest VOD flow on the current connection.
.DESCRIPTION
Writes a redacted JSON report. It samples at most one movie, one episode and
one variant per HLS master. It never requests video segments or encryption keys.
The request paths and guest bootstrap fields are taken from Bnyro/GermanProviders,
PlutoTV/src/main/kotlin/com/bnyro/PlutoTV.kt, revision
2589f45f9cace1e01ac53d82a825a1a8d400b070 (GPL-3.0-or-later).
.EXAMPLE
.\scripts\Test-PlutoVod.ps1 -ReportPath .\build\pluto-vod-report.json
#>
[CmdletBinding()]
param([string]$ReportPath = (Join-Path $PSScriptRoot '../build/pluto-vod-report.json'))

function Invoke-PlutoGet {
    param([uri]$Uri, [string]$Token, [int]$MaxBytes)
    $config = 'url = "' + $Uri.AbsoluteUri + '"'
    if ($Token) {
        if (!(Test-PlutoAddress $Uri) -or $Token -cnotmatch '^[A-Za-z0-9._~+/=-]{1,16384}$') {
            throw 'Invalid credential destination or format'
        }
        $config += [Environment]::NewLine + 'header = "Authorization: Bearer ' + $Token + '"'
    }
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = (Get-Command curl.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $start.Arguments = '--disable --silent --globoff --proto =https --connect-timeout 8 --max-time 25 --max-filesize ' +
        $MaxBytes + ' --config - --write-out "\nANIMATINEE-CURL:%{http_code}\n%{redirect_url}"'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    $process = [Diagnostics.Process]::Start($start)
    try {
        $null = $process.StandardError.ReadToEndAsync()
        $process.StandardInput.WriteLine($config)
        $process.StandardInput.Close()
        # Also bound reads on older curl versions when Content-Length is absent.
        $result = New-Object Text.StringBuilder
        $buffer = New-Object char[] 8192
        while (($read = $process.StandardOutput.Read($buffer, 0, $buffer.Length)) -gt 0) {
            if (($result.Length + $read) -gt ($MaxBytes + 8192)) {
                return [pscustomobject]@{ Status = 0; ExitCode = 63; Body = ''; Redirect = '' }
            }
            $null = $result.Append($buffer, 0, $read)
        }
        $process.WaitForExit()
        $text = $result.ToString()
        $trailer = [regex]::Match($text, '\nANIMATINEE-CURL:(\d{3})\n([^\r\n]*)\z')
        if (!$trailer.Success) { throw 'Missing curl status' }
        [pscustomobject]@{
            Status = [int]$trailer.Groups[1].Value; ExitCode = $process.ExitCode
            Body = $text.Substring(0, $trailer.Index); Redirect = $trailer.Groups[2].Value
        }
    } finally {
        if (!$process.HasExited) { $process.Kill() }
        $process.Dispose()
    }
}

function Test-WebAddress([uri]$Uri) {
    $Uri -and $Uri.IsAbsoluteUri -and $Uri.Scheme -eq 'https' -and $Uri.IsDefaultPort -and
        !$Uri.UserInfo -and !$Uri.Fragment -and $Uri.HostNameType -eq [UriHostNameType]::Dns -and
        $Uri.DnsSafeHost -match '^[a-z0-9.-]+\.[a-z]{2,}$' -and
        $Uri.DnsSafeHost -notmatch '\.(localhost|local|internal|home|lan)$'
}

function Test-PlutoAddress([uri]$Uri) {
    (Test-WebAddress $Uri) -and $Uri.DnsSafeHost -match '(^|\.)pluto\.tv$'
}

function Stop-PlutoProbe([string]$Reason) {
    $report.reason = $Reason
    throw 'Probe stopped'
}

function Get-SafeShape($Value) {
    if ($null -eq $Value) { return 'null' }
    if ($Value -is [array]) { return 'array' }
    if ($Value -isnot [pscustomobject]) { return 'scalar' }
    $allowed = @('session','servers','sessionToken','isSuspicious','refreshInSec','countryCode',
        'vod','search','stitcher','categories','items','data','totalCategories','totalPages',
        'id','_id','type','name','genre','slug','seriesID','seasons','episodes','number','season',
        'stitched','path','rating','featuredImage','description','originalContentDuration',
        'error','errors','message','code','status','statusCode')
    $keys = @($Value.PSObject.Properties.Name)
    $known = @($allowed | Where-Object { $keys -ccontains $_ })
    [ordered]@{ fields = $known; otherFieldCount = $keys.Count - $known.Count }
}

function Get-JsonStep([string]$Name, [uri]$Uri, [string]$Token, [string]$RootType = 'object') {
    if (!(Test-PlutoAddress $Uri)) { Stop-PlutoProbe "Untrusted address at $Name" }
    $step = [ordered]@{ step = $Name }
    $report.steps.Add($step)
    $reply = Invoke-PlutoGet -Uri $Uri -Token $Token -MaxBytes 25165824
    $step.http = $reply.Status
    $step.curlExit = $reply.ExitCode
    if ($reply.ExitCode) { Stop-PlutoProbe "Transport or response size limit at $Name" }
    if ($reply.Status -lt 200 -or $reply.Status -ge 300) {
        $errorBody = $reply.Body.TrimStart()
        if ($errorBody.StartsWith('{')) {
            try { $step.shape = Get-SafeShape (ConvertFrom-Json -InputObject $errorBody -ErrorAction Stop) }
            catch { $step.shape = 'unrecognized JSON' }
        } elseif ($errorBody.StartsWith('<')) { $step.shape = 'markup' }
        Stop-PlutoProbe "HTTP response stopped the probe at $Name"
    }
    $body = $reply.Body.TrimStart()
    $expected = if ($RootType -eq 'array') { '[' } else { '{' }
    if (!$body.StartsWith($expected)) {
        $step.shape = if ($body.StartsWith('<')) { 'markup' } elseif ($body.StartsWith('[')) { 'array' }
            elseif ($body.StartsWith('{')) { 'object' } else { 'other' }
        Stop-PlutoProbe "Unexpected response shape at $Name"
    }
    try { $data = ConvertFrom-Json -InputObject $body -ErrorAction Stop }
    catch { Stop-PlutoProbe "JSON could not be read at $Name" }
    $step.shape = if ($RootType -eq 'array') { 'array' } else { Get-SafeShape $data }
    return [pscustomobject]@{ Data = $data; Step = $step }
}

function Get-ServerBase($Value, [string]$Name) {
    $uri = $null
    if (![uri]::TryCreate([string]$Value, [UriKind]::Absolute, [ref]$uri) -or
        !(Test-PlutoAddress $uri) -or $uri.Query) { Stop-PlutoProbe "Missing or untrusted $Name server" }
    return $uri.AbsoluteUri.TrimEnd('/')
}

function Test-ItemId($Value) { $Value -is [string] -and $Value -cmatch '^[A-Za-z0-9_-]{1,128}$' }

function Test-PlaylistSample([string]$Name, $Stitched, [string]$Stitcher, [string]$Token) {
    $step = [ordered]@{ step = $Name; stitchedShape = Get-SafeShape $Stitched; requests = (New-Object Collections.ArrayList) }
    $report.steps.Add($step)
    if ($null -eq $Stitched) { $step.sample = 'no stitched data'; return }
    if ($Stitched.type -and $Stitched.type -ne 'hls') {
        $step.sample = if ($Stitched.type -in @('dash','mpd')) { 'DASH advertised' } else { 'unsupported format' }
        return
    }
    if ($Stitched.path -isnot [string] -or $Stitched.path -notmatch '^/(?!/)' -or $Stitched.path -match '[\\\s#]') {
        $step.sample = 'unexpected stitched path'; return
    }
    $uri = [uri]($Stitcher + '/v2' + $Stitched.path)
    if ($uri.AbsolutePath -match '\.(ts|m4s|mp4|aac|mp3|vtt|key|bin)$') {
        $step.sample = 'stitched path identifies a media or key resource'; return
    }
    $allowToken = $true
    $child = $false
    $redirects = 0
    while (Test-WebAddress $uri) {
        $credential = if ($allowToken) { $Token } else { '' }
        $reply = Invoke-PlutoGet -Uri $uri -Token $credential -MaxBytes 1048576
        $request = [ordered]@{ http = $reply.Status; curlExit = $reply.ExitCode }
        $null = $step.requests.Add($request)
        if ($reply.ExitCode) { $step.sample = 'transport or size limit'; return }
        if ($reply.Status -in @(301,302,303,307,308)) {
            $redirects++
            if ($redirects -gt 2 -or !$reply.Redirect) { $step.sample = 'redirect limit or missing destination'; return }
            $next = $null
            if (![uri]::TryCreate($uri, [string]$reply.Redirect, [ref]$next) -or !(Test-WebAddress $next)) {
                $step.sample = 'unsupported redirect destination'; return
            }
            if ($next.AbsolutePath -match '\.(ts|m4s|mp4|aac|mp3|vtt|key|bin)$') {
                $step.sample = 'redirect identifies a media or key resource'; return
            }
            $allowToken = $allowToken -and $next.Authority -eq $uri.Authority
            $uri = $next
            continue
        }
        if ($reply.Status -lt 200 -or $reply.Status -ge 300) {
            $step.sample = 'manifest request rejected'
            Stop-PlutoProbe "Manifest request rejected at $Name"
        }
        $lines = @($reply.Body.Trim() -split '\r?\n' | ForEach-Object { $_.Trim() })
        if (!$lines.Count -or $lines[0] -cne '#EXTM3U') {
            $step.sample = 'response is not HLS'
            Stop-PlutoProbe "Unexpected manifest at $Name"
        }
        $request.hls = if ($lines -cmatch '^#EXT-X-STREAM-INF:') { 'master' }
            elseif ($lines -cmatch '^#EXTINF:') { 'media' } else { 'other playlist' }
        foreach ($line in $lines) {
            if ($line -cmatch '^#EXT-X-(SESSION-)?KEY:(.*)$') {
                $attrs = $Matches[2]
                if ($attrs.Trim() -ceq 'METHOD=NONE' -and !$line.StartsWith('#EXT-X-SESSION-KEY:')) { continue }
                $step.sample = if ($attrs -cmatch '(?:^|,)\s*METHOD=AES-128(?:,|$)') { 'AES-128 signaled' }
                    elseif ($attrs -cmatch 'SAMPLE-AES|KEYFORMAT=') { 'sample encryption or DRM signaled' }
                    else { 'key tag with unknown method' }
                return
            }
        }
        $variant = -1
        for ($i = 0; $i -lt $lines.Count; $i++) {
            if ($lines[$i].StartsWith('#EXT-X-STREAM-INF:')) { $variant = $i; break }
        }
        if ($variant -lt 0) {
            $entries = $lines -cmatch '^#EXTINF:'
            $uris = $lines | Where-Object { $_ -and !$_.StartsWith('#') }
            $step.sample = if ($entries -and $uris) { 'sampled media playlist: no encryption tag observed' }
                else { 'HLS without a recognizable media sample' }
            return
        }
        if ($child) { $step.sample = 'nested master beyond sample limit'; return }
        $target = $lines | Select-Object -Skip ($variant + 1) | Where-Object { $_ } | Select-Object -First 1
        $next = $null
        if (!$target -or $target.StartsWith('#') -or ![uri]::TryCreate($uri, $target, [ref]$next) -or
            !(Test-WebAddress $next) -or $next.AbsolutePath -notmatch '\.m3u8$') {
            $step.sample = 'master observed; child playlist not identified'; return
        }
        $allowToken = $allowToken -and $next.Authority -eq $uri.Authority
        $uri = $next
        $child = $true
    }
    $step.sample = 'unsupported playlist address'
}

function Get-PlutoVodReport {
    $ErrorActionPreference = 'Stop'
    Set-StrictMode -Off
    $report = [ordered]@{
        source = 'Pluto TV US guest VOD'
        checkedUtc = [datetime]::UtcNow.ToString('o')
        searchQuery = 'Yu-Gi-Oh!'
        outcome = 'stopped'
        reason = 'Probe could not complete locally'
        steps = [Collections.Generic.List[object]]::new()
    }
    try {
        $bootUrl = 'https://boot.pluto.tv/v4/start?appName=web&appVersion=9.22.0&deviceVersion=142.0.0' +
            '&deviceModel=web&deviceMake=firefox&clientID=' + [guid]::NewGuid().ToString() + '&clientModelNumber=1.0.0'
        $boot = Get-JsonStep 'guest-start' $bootUrl ''
        $boot.Step.sessionShape = Get-SafeShape $boot.Data.session
        $boot.Step.serverShape = Get-SafeShape $boot.Data.servers
        if ($boot.Data.isSuspicious -isnot [bool]) { Stop-PlutoProbe 'Unexpected guest-start response' }
        if ($boot.Data.isSuspicious) { Stop-PlutoProbe 'Service marked the guest session as suspicious' }
        if (!$boot.Data.session.countryCode) { Stop-PlutoProbe 'No assigned country in guest response' }
        if ($boot.Data.session.countryCode -ne 'US') { Stop-PlutoProbe 'Guest session was assigned outside the US' }
        $boot.Step.assignedCountry = 'US'
        $token = $boot.Data.sessionToken
        if ($token -isnot [string] -or $token -cnotmatch '^[A-Za-z0-9._~+/=-]{1,16384}$') {
            Stop-PlutoProbe 'No usable guest credential'
        }
        $vod = Get-ServerBase $boot.Data.servers.vod 'VOD'
        $search = Get-ServerBase $boot.Data.servers.search 'search'
        $stitcher = Get-ServerBase $boot.Data.servers.stitcher 'stitcher'

        $catalog = Get-JsonStep 'vod-categories' "$vod/v4/vod/categories?includeItems=true" $token
        if ($catalog.Data.categories -isnot [array]) { Stop-PlutoProbe 'Expected a categories array' }
        $shelves = $catalog.Data.categories
        $catalog.Step.categoryCount = $shelves.Count
        $catalog.Step.categoryShape = Get-SafeShape ($shelves | Select-Object -First 1)
        $animeItems = [Collections.Generic.List[object]]::new()
        $allItems = [Collections.Generic.List[object]]::new()
        $animeShelves = 0
        foreach ($shelf in $shelves) {
            if ($shelf.items -isnot [array]) { Stop-PlutoProbe 'Expected items arrays inside categories' }
            $anime = $shelf.name -match '\banime\b'
            if ($anime) { $animeShelves++ }
            foreach ($item in $shelf.items) {
                $allItems.Add($item)
                if ($anime) { $animeItems.Add($item) }
            }
        }
        $catalog.Step.animeShelves = $animeShelves
        $catalog.Step.animeShelfItems = $animeItems.Count
        $catalog.Step.catalogItemShape = Get-SafeShape ($allItems | Select-Object -First 1)

        $query = [uri]::EscapeDataString('Yu-Gi-Oh!')
        $hits = Get-JsonStep 'search' "$search/v1/search?q=$query&limit=100" $token
        if ($hits.Data.data -isnot [array]) { Stop-PlutoProbe 'Expected a search data array' }
        $hits.Step.resultCount = $hits.Data.data.Count
        $hits.Step.hitShape = Get-SafeShape ($hits.Data.data | Select-Object -First 1)
        $hits.Step.matchingTitles = @($hits.Data.data | Where-Object { $_.name -match 'Yu\W*Gi\W*Oh' }).Count
        $ids = [Collections.Generic.List[string]]::new()
        foreach ($hit in $hits.Data.data) {
            if ($hit.type -notin @('channel','timeline') -and (Test-ItemId $hit.id) -and !$ids.Contains($hit.id)) {
                $ids.Add($hit.id)
            }
            if ($ids.Count -ge 12) { break }
        }
        if ($hits.Data.data.Count -and !($hits.Data.data | Where-Object { Test-ItemId $_.id } | Select-Object -First 1)) {
            Stop-PlutoProbe 'Search hits did not contain usable item identifiers'
        }
        # Prefer the anime shelf; a general VOD title can still verify the movie protocol.
        $examples = @{}
        foreach ($type in @('movie','series')) {
            $choice = $animeItems | Where-Object { $_.type -eq $type -and (Test-ItemId $_._id) } | Select-Object -First 1
            $from = 'anime shelf'
            if (!$choice) {
                $choice = $allItems | Where-Object { $_.type -eq $type -and (Test-ItemId $_._id) } | Select-Object -First 1
                $from = 'general VOD shelf'
            }
            if ($choice) {
                $examples[$type] = [pscustomobject]@{ Item = $choice; From = $from }
                if (!$ids.Contains($choice._id)) { $ids.Add($choice._id) }
            }
        }
        if (!$ids.Count) { Stop-PlutoProbe 'No usable VOD item identifiers in the sampled catalog or search' }

        $encodedIds = [uri]::EscapeDataString(($ids -join ','))
        $detail = Get-JsonStep 'vod-items' "$vod/v4/vod/items?ids=$encodedIds" $token 'array'
        $items = @($detail.Data | Where-Object { $null -ne $_ })
        $detail.Step.requestedIds = $ids.Count
        $detail.Step.returnedItems = $items.Count
        $detail.Step.itemShape = Get-SafeShape ($items | Select-Object -First 1)
        if (!$items.Count) { Stop-PlutoProbe 'VOD item lookup returned no entries' }
        if (!($items | Where-Object { (Test-ItemId $_._id) -and $_.type } | Select-Object -First 1)) {
            Stop-PlutoProbe 'Expected typed VOD items with identifiers'
        }
        foreach ($type in @('movie','series')) {
            $match = $items | Where-Object { $_.type -eq $type -and (Test-ItemId $_._id) -and
                $_.name -match 'Yu\W*Gi\W*Oh' } | Select-Object -First 1
            if ($match) { $examples[$type] = [pscustomobject]@{ Item = $match; From = 'matching VOD item' }; continue }
            if ($examples[$type]) {
                $id = $examples[$type].Item._id
                $fresh = $items | Where-Object { $_._id -eq $id -and $_.type -eq $type } | Select-Object -First 1
                if ($fresh) { $examples[$type].Item = $fresh }
            } else {
                $choice = $items | Where-Object { $_.type -eq $type -and (Test-ItemId $_._id) } | Select-Object -First 1
                if ($choice) { $examples[$type] = [pscustomobject]@{ Item = $choice; From = 'VOD item lookup' } }
            }
        }
        if (!$examples.Count) { Stop-PlutoProbe 'No movie or series in the observed VOD item types' }
        $detail.Step.filmSelection = if ($examples.movie) { $examples.movie.From } else { 'no film in sample' }
        $detail.Step.seriesSelection = if ($examples.series) { $examples.series.From } else { 'no series in sample' }
        $episode = $null
        if ($examples.series) {
            $seriesId = $examples.series.Item._id
            $seasons = Get-JsonStep 'series-seasons' "$vod/v4/vod/series/$seriesId/seasons" $token
            if ($seasons.Data.seasons -isnot [array]) { Stop-PlutoProbe 'Expected a seasons array' }
            $seasons.Step.seasonCount = $seasons.Data.seasons.Count
            $seasons.Step.seasonShape = Get-SafeShape ($seasons.Data.seasons | Select-Object -First 1)
            $episodeCount = 0
            foreach ($season in $seasons.Data.seasons) {
                if ($season.episodes -isnot [array]) { Stop-PlutoProbe 'Expected episodes arrays inside seasons' }
                $episodeCount += $season.episodes.Count
                if (!$episode -and $season.episodes.Count) { $episode = $season.episodes[0] }
            }
            $seasons.Step.episodeCount = $episodeCount
            $seasons.Step.episodeShape = Get-SafeShape $episode
        }
        if ($examples.movie) { Test-PlaylistSample 'film-hls' $examples.movie.Item.stitched $stitcher $token }
        if ($episode) { Test-PlaylistSample 'episode-hls' $episode.stitched $stitcher $token }
        $report.outcome = 'completed'
        $report.reason = 'Catalog and available playlist samples checked; playback was not tested'
    } catch {
        # Never print exceptions from curl, URI/JSON parsing, or APIs: they can include raw values.
    }
    return [pscustomobject]$report
}

if ($MyInvocation.InvocationName -ne '.') {
    $json = Get-PlutoVodReport | ConvertTo-Json -Depth 10
    $json
    try {
        $path = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($ReportPath)
        $null = [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path))
        [IO.File]::WriteAllText($path, $json, [Text.UTF8Encoding]::new($false))
    } catch {
        Write-Error 'Could not save the redacted report. The same JSON was printed above.'
    }
}
