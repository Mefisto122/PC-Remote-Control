# Configures the built-in relay on this PC once the ISP provides a public IP.
# Usage (PowerShell as Administrator):  powershell -ExecutionPolicy Bypass -File setup-relay.ps1
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$projRoot = Split-Path -Parent $here
$releaseDir = Join-Path $projRoot 'release'
$cfgDir = Join-Path $env:APPDATA 'PCRemote'
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null
$cfgFile = Join-Path $cfgDir 'config.json'

function Test-PublicIPv4([string]$ip) {
    $addr = $null
    if (-not [System.Net.IPAddress]::TryParse($ip, [ref]$addr)) { return $false }
    if ($addr.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) { return $false }
    $b = $addr.GetAddressBytes()
    if ($b[0] -eq 10) { return $false }
    if ($b[0] -eq 127) { return $false }
    if ($b[0] -eq 172 -and $b[1] -ge 16 -and $b[1] -le 31) { return $false }
    if ($b[0] -eq 192 -and $b[1] -eq 168) { return $false }
    if ($b[0] -eq 169 -and $b[1] -eq 254) { return $false }
    if ($b[0] -eq 100 -and $b[1] -ge 64 -and $b[1] -le 127) { return $false }
    return $true
}

function Get-RandomBytes([int]$count) {
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $bytes = New-Object byte[] $count
    $rng.GetBytes($bytes)
    $rng.Dispose()
    return $bytes
}

# 1. Local LAN IPv4 (adapter that has a real default gateway)
$lan = Get-NetIPConfiguration | Where-Object {
    $_.IPv4DefaultGateway -and $_.IPv4DefaultGateway.NextHop -ne '0.0.0.0' -and
    (Get-NetAdapter -InterfaceIndex $_.InterfaceIndex -ErrorAction SilentlyContinue).Status -eq 'Up'
} | Select-Object -First 1
if (-not $lan) { throw 'Active network adapter with a gateway was not found.' }
$localIp = $lan.IPv4Address.IPAddress
$gateway = $lan.IPv4DefaultGateway.NextHop
Write-Host "Local IP: $localIp, gateway: $gateway"

# 2. Discover UPnP IGD and its WANIPConnection service
$udp = New-Object System.Net.Sockets.UdpClient
$udp.Client.ReceiveTimeout = 2500
$msg = "M-SEARCH * HTTP/1.1`r`nHOST: 239.255.255.250:1900`r`nMAN: `"ssdp:discover`"`r`nMX: 2`r`nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1`r`n`r`n"
$bytes = [Text.Encoding]::ASCII.GetBytes($msg)
$udp.Send($bytes, $bytes.Length, '239.255.255.250', 1900) | Out-Null
$location = $null
$end = (Get-Date).AddSeconds(3)
while ((Get-Date) -lt $end) {
    try {
        $ep = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Any, 0)
        $data = $udp.Receive([ref]$ep)
        $txt = [Text.Encoding]::ASCII.GetString($data)
        $loc = ($txt -split "`r`n" | Where-Object { $_ -match '^LOCATION:' } | Select-Object -First 1)
        if ($loc) { $location = ($loc -replace '^LOCATION:\s*', '').Trim(); break }
    } catch { break }
}
$udp.Close()
if (-not $location) { throw 'Router did not answer UPnP. Add TCP 9443 port forwarding manually in the router admin page.' }
Write-Host "UPnP router: $location"

$root = Invoke-WebRequest -Uri $location -TimeoutSec 10 -UseBasicParsing
$xml = [xml]$root.Content
$base = $xml.root.URLBase
if (-not $base) { $uri = [Uri]$location; $base = "$($uri.Scheme)://$($uri.Authority)" }
$nodes = $xml.SelectNodes("//*[local-name()='service']")
$svc = $nodes | Where-Object { $_.serviceType -match 'WANIPConnection|WANPPPConnection' } | Select-Object -First 1
if (-not $svc) { throw 'WANIPConnection service not found on the router.' }
$svcType = $svc.serviceType
$ctrl = if ($svc.controlURL -match '^http') { $svc.controlURL } else { $base.TrimEnd('/') + '/' + $svc.controlURL.TrimStart('/') }

function Soap([string]$action, [string]$inner) {
    $body = '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:' + $action + ' xmlns:u="' + $svcType + '">' + $inner + '</u:' + $action + '></s:Body></s:Envelope>'
    $req = [System.Net.HttpWebRequest]::Create($ctrl)
    $req.Method = 'POST'
    $req.ContentType = 'text/xml; charset="utf-8"'
    $req.Headers.Add('SOAPAction', '"' + $svcType + '#' + $action + '"')
    $req.Timeout = 15000
    $payload = [Text.Encoding]::UTF8.GetBytes($body)
    $req.ContentLength = $payload.Length
    $stream = $req.GetRequestStream()
    $stream.Write($payload, 0, $payload.Length)
    $stream.Close()
    $resp = $req.GetResponse()
    $reader = New-Object IO.StreamReader($resp.GetResponseStream())
    $content = $reader.ReadToEnd()
    $reader.Close()
    $resp.Close()
    return $content
}

# 3. External IP must be public
$ext = [regex]::Match((Soap 'GetExternalIPAddress' ''), '<NewExternalIPAddress>([^<]+)<').Groups[1].Value
Write-Host "Router external IP: $ext"
if (-not (Test-PublicIPv4 $ext)) {
    Write-Host ''
    Write-Host 'FAILED: the router has no public IPv4 (CGNAT / private address).'
    Write-Host 'Ask your ISP for a public ("white") IP service and run this script again.'
    exit 1
}

# 4. Port mapping TCP 9443 -> this PC
$null = Soap 'AddPortMapping' "<NewRemoteHost></NewRemoteHost><NewExternalPort>9443</NewExternalPort><NewProtocol>TCP</NewProtocol><NewInternalPort>9443</NewInternalPort><NewInternalClient>$localIp</NewInternalClient><NewEnabled>1</NewEnabled><NewPortMappingDescription>PCRemote Relay</NewPortMappingDescription><NewLeaseDuration>0</NewLeaseDuration>"
Write-Host 'Router port mapping TCP 9443 added.'

# 5. Windows firewall rule
$rule = Get-NetFirewallRule -DisplayName 'PC Remote Control Relay 9443' -ErrorAction SilentlyContinue
if (-not $rule) {
    New-NetFirewallRule -DisplayName 'PC Remote Control Relay 9443' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 9443 -Profile Private | Out-Null
    Write-Host 'Firewall rule added.'
}

# 6. Config: room and secret
$cfg = @{}
if (Test-Path -LiteralPath $cfgFile) {
    try {
        $obj = Get-Content -LiteralPath $cfgFile -Raw -Encoding UTF8 | ConvertFrom-Json
        $obj.PSObject.Properties | ForEach-Object { $cfg[$_.Name] = $_.Value }
    } catch { $cfg = @{} }
}
if (-not $cfg['relay_room']) {
    $cfg['relay_room'] = ([BitConverter]::ToString((Get-RandomBytes 4)) -replace '-', '').ToUpper()
}
if (-not $cfg['relay_secret']) {
    $cfg['relay_secret'] = [Convert]::ToBase64String((Get-RandomBytes 18)).Replace('+', '-').Replace('/', '_').TrimEnd('=')
}
$cfg['relay_host'] = $ext
$cfg['relay_port'] = 9443
$cfg['relay_local_host'] = '127.0.0.1'
$cfg | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgFile -Encoding UTF8
Write-Host "Config saved: $cfgFile"

# 7. Autostart shortcuts (relay + server)
$startup = [Environment]::GetFolderPath('Startup')
$ws = New-Object -ComObject WScript.Shell
function New-Shortcut([string]$name, [string]$exe) {
    if (-not (Test-Path -LiteralPath $exe)) { return }
    $lnk = $ws.CreateShortcut((Join-Path $startup $name))
    $lnk.TargetPath = $exe
    $lnk.WorkingDirectory = Split-Path -Parent $exe
    $lnk.WindowStyle = 7
    $lnk.Save()
}
$relayExe = Join-Path $releaseDir 'PCRemoteRelay.exe'
$serverExe = Join-Path $releaseDir 'PCRemoteServer.exe'
New-Shortcut 'PC Remote Control Relay.lnk' $relayExe
New-Shortcut 'PC Remote Control Server.lnk' $serverExe

# 8. Start relay and server
Get-Process -Name PCRemoteRelay, PCRemoteServer -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 800
if (-not (Test-Path -LiteralPath $relayExe)) { throw "Not found: $relayExe" }
Start-Process -FilePath $relayExe -ArgumentList '--port', '9443', '--cert', (Join-Path $cfgDir 'relay-cert.pem'), '--key', (Join-Path $cfgDir 'relay-key.pem') -WindowStyle Minimized
Start-Sleep -Seconds 2
if (-not (Test-Path -LiteralPath $serverExe)) { throw "Not found: $serverExe" }
Start-Process -FilePath $serverExe -WindowStyle Minimized
Start-Sleep -Seconds 6
Write-Host ''
Write-Host '=== DONE ==='
Get-Content -LiteralPath (Join-Path $cfgDir 'server-info.txt') -Encoding UTF8
