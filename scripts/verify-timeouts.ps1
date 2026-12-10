param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [string]$ManagementUrl = 'http://127.0.0.1:9080',
    [int]$LatencyMs = 3000
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Нужен PowerShell 7.' }
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::UTF8

function Remove-SessionHeader($Session, [string]$Name) {
    if ($Session.Headers -is [System.Collections.IDictionary]) { $null = $Session.Headers.Remove($Name) }
}

# Тот же Authorization Code flow, что и в браузере: токены BFF не читаются.
$loginPage = Invoke-WebRequest -SessionVariable browser -Uri "$GatewayUrl/oauth2/authorization/keycloak"
$action = [Net.WebUtility]::HtmlDecode([regex]::Match($loginPage.Content,
    '<form id="kc-form-login"[^>]*action="([^"]+)"').Groups[1].Value)
if (-not $action) { throw 'Не найдена форма входа Keycloak. Проверьте запуск и realm.' }
$loginCookies = ($loginPage.Headers['Set-Cookie'] | ForEach-Object { ($_ -split ';')[0] }) -join '; '
$null = Invoke-WebRequest -WebSession $browser -Method Post -Uri $action `
    -Headers @{Cookie = $loginCookies} -ContentType 'application/x-www-form-urlencoded' `
    -Body @{username = 'operator'; password = 'operator'}
Remove-SessionHeader $browser 'Cookie'
$me = Invoke-RestMethod -WebSession $browser -Uri "$GatewayUrl/bff/me"
if ($me.name -ne 'operator') { throw 'Вход оператора не завершился.' }

$requests = @(Invoke-RestMethod -WebSession $browser -Uri "$GatewayUrl/api/requests")
if ($requests.Count -eq 0) {
    $csrf = Invoke-RestMethod -WebSession $browser -Uri "$GatewayUrl/bff/csrf"
    $body = @{
        clientName = 'Клиент тайм-аутов'; gpuModel = 'RTX 3080'
        issueDescription = 'Артефакты на экране'; priority = 'NORMAL'
    } | ConvertTo-Json
    $null = Invoke-WebRequest -WebSession $browser -Method Post -Uri "$GatewayUrl/api/requests" `
        -ContentType 'application/json; charset=utf-8' -Headers @{$csrf.headerName = $csrf.token} -Body $body
    Remove-SessionHeader $browser $csrf.headerName
    $requests = @(Invoke-RestMethod -WebSession $browser -Uri "$GatewayUrl/api/requests")
}
if ($requests.Count -eq 0) { throw 'Не удалось подготовить заявку для проверки.' }
$repairId = @($requests.id)[0]

function Invoke-Estimate([string]$Label) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $response = Invoke-WebRequest -WebSession $browser -Uri "$GatewayUrl/api/requests/$repairId/estimate" `
        -SkipHttpErrorCheck
    $watch.Stop()
    $json = if ($response.RawContentStream) {
        [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray()) | ConvertFrom-Json
    } else { $null }
    [pscustomobject]@{
        Сценарий = $Label; Статус = [int]$response.StatusCode
        Деградация = $json.degraded; Причина = $json.reason
        ВремяМс = $watch.ElapsedMilliseconds
    }
}

$normal = Invoke-Estimate 'Без сбоя'
$null = & "$PSScriptRoot/set-network-fault.ps1" -Action add -LatencyMs $LatencyMs
try {
    $degraded = Invoke-Estimate "Задержка $LatencyMs мс"
} finally {
    $null = & "$PSScriptRoot/set-network-fault.ps1" -Action remove
}
Start-Sleep -Milliseconds 500
$recovered = Invoke-Estimate 'После снятия задержки'

$metricsText = [Text.Encoding]::UTF8.GetString(
    (Invoke-WebRequest -Uri "$ManagementUrl/actuator/prometheus").RawContentStream.ToArray())
$metrics = @($metricsText -split "`n" | Where-Object {
        $_ -match '^gpu_billing_(attempts_total\{result="(success|timeout)"|retries_total|operations_total|results_total)' -and $_ -notmatch ' 0\.0$'
    })

$normal, $degraded, $recovered | Format-Table -AutoSize
'Метрики повторов gpu-service:'
$metrics
