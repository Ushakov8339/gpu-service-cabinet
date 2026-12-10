param([string]$Issuer = 'http://localhost:8085/realms/gpu')
$ErrorActionPreference = 'Stop'
$response = Invoke-RestMethod -Method Post -Uri "$Issuer/protocol/openid-connect/token" `
    -ContentType 'application/x-www-form-urlencoded' -Body @{
        grant_type = 'client_credentials'
        client_id = 'gpu-billing-client'
        client_secret = 'gpu-billing-secret'
    }
# Единственный вывод скрипта – токен; не печатайте его в общей консоли.
$response.access_token
