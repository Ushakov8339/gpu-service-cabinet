param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [string]$ManagementUrl = 'http://127.0.0.1:9080',
    [string]$BillingUrl = 'http://localhost:8083',
    [int]$Burst = 12
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Нужен PowerShell 7.' }
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::UTF8

function Remove-SessionHeader($Session, [string]$Name) {
    if ($Session.Headers -is [System.Collections.IDictionary]) { $null = $Session.Headers.Remove($Name) }
}
function Get-Metrics {
    $text = [Text.Encoding]::UTF8.GetString(
        (Invoke-WebRequest -Uri "$ManagementUrl/actuator/prometheus").RawContentStream.ToArray())
    @($text -split "`n" | Where-Object { $_ -match '^gpu_billing_' })
}
function Get-Metric([string]$Pattern) {
    (Get-Metrics) | Where-Object { $_ -match $Pattern } | Select-Object -First 1
}
function Set-DiagnosticMode([string]$Mode, [int]$Seconds = 90) {
    $token = Invoke-RestMethod -Method Post -Uri 'http://localhost:8085/realms/gpu/protocol/openid-connect/token' `
        -ContentType 'application/x-www-form-urlencoded' -Body @{
            grant_type = 'client_credentials'; client_id = 'gpu-ops-client'; client_secret = 'gpu-ops-secret'
        }
    Invoke-RestMethod -Method Put -Headers @{Authorization = "Bearer $($token.access_token)"} `
        -Uri "$BillingUrl/internal/admin/failure-mode?mode=$Mode&seconds=$Seconds"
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
$requests = Invoke-RestMethod -WebSession $browser -Uri "$GatewayUrl/api/requests"
$repairId = @($requests.id)[0]
if (-not $repairId) { throw 'Нет заявки для проверки сметы.' }
$cookieHeader = ($browser.Cookies.GetCookies([uri]$GatewayUrl) |
        ForEach-Object { "$($_.Name)=$($_.Value)" }) -join '; '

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
        Деградация = $json.degraded; Причина = $json.reason; ВремяМс = $watch.ElapsedMilliseconds
    }
}

$baseline = Invoke-Estimate 'Штатный вызов'
"Состояние выключателя: $(Get-Metric '^gpu_billing_breaker_state\{state="closed"\}')"

$null = Set-DiagnosticMode 'FAIL'
$failures = @(1..6 | ForEach-Object { Invoke-Estimate "FAIL, вызов $_" })
$failures | Format-Table -AutoSize
"Состояние выключателя после FAIL: $(Get-Metric '^gpu_billing_breaker_state\{state="open"\}')"

$independent = Invoke-WebRequest -WebSession $browser -Uri "$GatewayUrl/api/requests" -SkipHttpErrorCheck
"Независимый маршрут /api/requests во время аварии: $($independent.StatusCode)"

$null = Set-DiagnosticMode 'NORMAL'
Start-Sleep -Seconds 11
$recoveryProbe = @(1..3 | ForEach-Object { Invoke-Estimate "Восстановление, вызов $_" })
$recoveryProbe | Format-Table -AutoSize
"Состояние выключателя после восстановления: $(Get-Metric '^gpu_billing_breaker_state\{state="closed"\}')"

$null = Set-DiagnosticMode 'SLOW'
$burstResults = @($null) * 0
$burstResults = @(1..$Burst | ForEach-Object -Parallel {
        $response = Invoke-WebRequest -Uri "$using:GatewayUrl/api/requests/$using:repairId/estimate" `
            -Headers @{Cookie = $using:cookieHeader} -SkipHttpErrorCheck
        $json = if ($response.RawContentStream) {
            [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray()) | ConvertFrom-Json
        } else { $null }
        [pscustomobject]@{Статус = [int]$response.StatusCode; Деградация = $json.degraded; Причина = $json.reason}
    } -ThrottleLimit $Burst)
$null = Set-DiagnosticMode 'NORMAL'
$burstResults | Group-Object Причина | Select-Object Name, Count | Format-Table -AutoSize
"Свободных слотов bulkhead в конце: $(Get-Metric '^gpu_billing_bulkhead_available')"
'Итоговые метрики:'
Get-Metrics | Where-Object { $_ -match '^(gpu_billing_results_total|gpu_billing_breaker_transitions_total|gpu_billing_retries_total)' }
