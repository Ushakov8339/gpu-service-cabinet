param(
    [string]$GatewayUrl = 'http://localhost:8088'
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Нужен PowerShell 7.' }
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::UTF8

function Remove-SessionHeader($Session, [string]$Name) {
    if ($Session.Headers -is [System.Collections.IDictionary]) { $null = $Session.Headers.Remove($Name) }
}

$loginPage = Invoke-WebRequest -SessionVariable browser -Uri "$GatewayUrl/oauth2/authorization/keycloak"
$action = [Net.WebUtility]::HtmlDecode([regex]::Match($loginPage.Content,
    '<form id="kc-form-login"[^>]*action="([^"]+)"').Groups[1].Value)
if (-not $action) { throw 'Не найдена форма входа Keycloak.' }
$loginCookies = ($loginPage.Headers['Set-Cookie'] | ForEach-Object { ($_ -split ';')[0] }) -join '; '
$null = Invoke-WebRequest -WebSession $browser -Method Post -Uri $action `
    -Headers @{Cookie = $loginCookies} -ContentType 'application/x-www-form-urlencoded' `
    -Body @{username = 'operator'; password = 'operator'}
Remove-SessionHeader $browser 'Cookie'
$csrf = Invoke-RestMethod -WebSession $browser -Uri "$GatewayUrl/bff/csrf"

$key = [guid]::NewGuid().ToString()
$clientName = "Клиент идемпотентности $($key.Substring(0, 8))"
$body = @{
    clientName = $clientName; gpuModel = 'RTX 3080'
    issueDescription = 'Артефакты на экране'; priority = 'NORMAL'
} | ConvertTo-Json

function Invoke-Create([string]$Payload, [string]$IdempotencyKey) {
    $response = Invoke-WebRequest -WebSession $browser -Method Post `
        -Uri "$GatewayUrl/api/requests/idempotent" -ContentType 'application/json; charset=utf-8' `
        -Headers @{$csrf.headerName = $csrf.token; 'Idempotency-Key' = $IdempotencyKey} `
        -Body $Payload -SkipHttpErrorCheck
    $json = if ($response.RawContentStream) {
        [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray()) | ConvertFrom-Json
    } else { $null }
    [pscustomobject]@{
        Статус = [int]$response.StatusCode
        Replayed = ($response.Headers['Idempotency-Replayed'] -join '')
        Id = if ($response.StatusCode -eq 201) { $json.id } else { '' }
        Detail = if ($response.StatusCode -eq 201) { '' } else { $json.detail }
    }
}

$first = Invoke-Create $body $key
$second = Invoke-Create $body $key
$changedBody = @{
    clientName = "$clientName (другое тело)"; gpuModel = 'RTX 3080'
    issueDescription = 'Артефакты на экране'; priority = 'NORMAL'
} | ConvertTo-Json
$changed = Invoke-Create $changedBody $key

Remove-SessionHeader $browser $csrf.headerName
Remove-SessionHeader $browser 'Idempotency-Key'

$count = & docker compose -f (Join-Path (Split-Path $PSScriptRoot -Parent) 'compose.yaml') exec -T postgres `
    psql -U course -d gpu_service -t -A -c "select count(*) from repair_requests where client_name = '$clientName';"

[pscustomobject]@{
    Ключ = $key; Первый = $first.Статус; Повтор = $second.Статус
    Replayed = $second.Replayed; ТотЖеId = ($first.Id -eq $second.Id)
    ДругоеТело = $changed.Статус; ЗаявокВБД = [int]$count
} | Format-List
'Детали:'
@($first, $second, $changed) | Format-Table -AutoSize
