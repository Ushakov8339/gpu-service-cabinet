param(
    [string]$ToxiproxyUrl = 'http://localhost:8474',
    [string]$Proxy = 'billing',
    [ValidateSet('add', 'remove', 'status')]
    [string]$Action = 'status',
    [int]$LatencyMs = 3000
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Нужен PowerShell 7.' }

switch ($Action) {
    'add' {
        $body = @{
            name = 'latency'; type = 'latency'; stream = 'downstream'
            attributes = @{ latency = $LatencyMs }
        } | ConvertTo-Json -Depth 4
        $toxic = Invoke-RestMethod -Method Post -Uri "$ToxiproxyUrl/proxies/$Proxy/toxics" `
            -UserAgent 'gpu-service-cabinet' -ContentType 'application/json' -Body $body
        [pscustomobject]@{Proxy = $Proxy; Toxic = $toxic.name; LatencyMs = $LatencyMs; State = 'включена'}
    }
    'remove' {
        $null = Invoke-RestMethod -Method Delete -Uri "$ToxiproxyUrl/proxies/$Proxy/toxics/latency" `
            -UserAgent 'gpu-service-cabinet' -SkipHttpErrorCheck
        [pscustomobject]@{Proxy = $Proxy; Toxic = 'latency'; State = 'снята'}
    }
    'status' {
        $proxyInfo = Invoke-RestMethod -Uri "$ToxiproxyUrl/proxies/$Proxy" -UserAgent 'gpu-service-cabinet'
        [pscustomobject]@{
            Proxy = $Proxy; Enabled = $proxyInfo.enabled; Listen = $proxyInfo.listen
            Upstream = $proxyInfo.upstream; Toxics = (@($proxyInfo.toxics).name -join ', ')
        }
    }
}
