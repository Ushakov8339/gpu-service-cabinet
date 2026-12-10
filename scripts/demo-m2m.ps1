# Демонстрация service-to-service (m2m) авторизации — лабораторная работа 3.
#
# Запуск (работает и в Windows PowerShell 5.1, и в PowerShell 7):
#   docker compose up -d keycloak                          # Keycloak на http://localhost:8085
#   .\mvnw.cmd -pl billing-service spring-boot:run         # billing-service на http://localhost:8083
#   .\scripts\demo-m2m.ps1
#
# Токены и секреты на экран не выводятся; фиксируются только метаданные и статусы.

$ErrorActionPreference = 'Stop'

$keycloak = 'http://localhost:8085/realms/gpu'
$billing  = 'http://localhost:8083'
$repairId = '11111111-1111-4111-8111-111111111111'
$estimate = "$billing/internal/repairs/$repairId/estimate"
$tariffs  = "$billing/internal/tariffs"

function Get-Token([string]$clientId, [string]$secret) {
    Invoke-RestMethod -Method Post `
        -Uri "$keycloak/protocol/openid-connect/token" `
        -ContentType 'application/x-www-form-urlencoded' `
        -Body @{ grant_type = 'client_credentials'; client_id = $clientId; client_secret = $secret }
}


function Get-HttpStatus([string]$uri, [hashtable]$headers = @{}) {
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri $uri -Headers $headers -ErrorAction Stop
        return [int]$response.StatusCode
    } catch {
        return [int]$_.Exception.Response.StatusCode
    }
}

function Show-Step([string]$text) {
    Write-Host "`n=== $text ===" -ForegroundColor Cyan
}

Show-Step '1. OpenID Discovery документ (realm gpu)'
Invoke-RestMethod "$keycloak/.well-known/openid-configuration" |
    Select-Object issuer, authorization_endpoint, token_endpoint, jwks_uri

Show-Step '2. Токен gpu-billing-client (Client Credentials)'
$billingResponse = Get-Token 'gpu-billing-client' 'gpu-billing-secret'
$billingResponse | Select-Object token_type, expires_in, scope
$accessToken = $billingResponse.access_token

Show-Step '3. Ручное декодирование payload (iss / aud / exp / azp / realm_access)'
$payload = $accessToken.Split('.')[1].Replace('-', '+').Replace('_', '/')
switch ($payload.Length % 4) { 2 { $payload += '==' } 3 { $payload += '=' } }
$claims = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($payload)) | ConvertFrom-Json
$claims | Select-Object iss, aud, exp, azp, realm_access

Show-Step '4. GET /internal/repairs/{id}/estimate с Bearer (ожидается 200)'
Invoke-RestMethod -Headers @{ Authorization = "Bearer $accessToken" } -Uri $estimate

Show-Step '5. Негативные сценарии'

Write-Host '5.1. Без токена (ожидается 401):'
Get-HttpStatus $estimate

Write-Host '5.2. gpu-ops-client (роль operator) на estimate (ожидается 403):'
$ops = Get-Token 'gpu-ops-client' 'gpu-ops-secret'
Get-HttpStatus $estimate @{ Authorization = "Bearer $($ops.access_token)" }

Write-Host '5.3. gpu-ops-client (роль operator) на tariffs (ожидается 200):'
Invoke-RestMethod -Headers @{ Authorization = "Bearer $($ops.access_token)" } -Uri $tariffs

Write-Host '5.4. gpu-billing-client (роль service) на tariffs (ожидается 403):'
Get-HttpStatus $tariffs @{ Authorization = "Bearer $accessToken" }

Write-Host '5.5. gpu-other-client (aud=other-api) на estimate (ожидается 401):'
$other = Get-Token 'gpu-other-client' 'gpu-other-secret'
Get-HttpStatus $estimate @{ Authorization = "Bearer $($other.access_token)" }

Write-Host "`nДемонстрация завершена." -ForegroundColor Green
