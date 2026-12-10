param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [string]$RabbitUrl = 'http://localhost:15672',
    [string]$ComposeFile = (Join-Path (Split-Path $PSScriptRoot -Parent) 'compose.yaml')
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Нужен PowerShell 7.' }
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::UTF8

function Remove-SessionHeader($Session, [string]$Name) {
    if ($Session.Headers -is [System.Collections.IDictionary]) { $null = $Session.Headers.Remove($Name) }
}
function Invoke-Sql([string]$Container, [string]$User, [string]$Database, [string]$Sql) {
    $output = & docker compose -f $ComposeFile exec -T $Container psql -U $User -d $Database -t -A -c $Sql
    if ($null -eq $output) { return '' }
    ($output -join "`n").Trim()
}
function Wait-Until([scriptblock]$Condition, [int]$TimeoutSeconds, [string]$Failure) {
    for ($attempt = 0; $attempt -lt $TimeoutSeconds; $attempt++) {
        try {
            if (& $Condition) { return }
        } catch {
            # Брокер и management API поднимаются не мгновенно: 500/503 на прогреве - норма.
        }
        Start-Sleep -Seconds 1
    }
    throw $Failure
}
$rabbitAuth = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes('course:course-dev-only'))
function Invoke-Rabbit([string]$Method, [string]$Path, $Body) {
    $parameters = @{Method = $Method; Uri = "$RabbitUrl$Path"; Headers = @{Authorization = $rabbitAuth}}
    if ($Body) {
        $parameters.ContentType = 'application/json'
        $parameters.Body = ($Body | ConvertTo-Json -Depth 6 -Compress)
    }
    Invoke-RestMethod @parameters
}

# Сессия оператора через BFF: браузерные токены в скрипт не попадают.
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

function New-RepairRequest([string]$ClientName) {
    $body = @{
        clientName = $ClientName; gpuModel = 'RTX 4090'
        issueDescription = 'Не включается подсветка'; priority = 'HIGH'
    } | ConvertTo-Json
    $response = Invoke-WebRequest -WebSession $browser -Method Post -Uri "$GatewayUrl/api/requests" `
        -ContentType 'application/json; charset=utf-8' -Headers @{$csrf.headerName = $csrf.token} -Body $body `
        -SkipHttpErrorCheck
    if ($response.StatusCode -ne 201) { throw "Создание заявки: $($response.StatusCode)" }
    [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray()) | ConvertFrom-Json
}

# Сценарий 1: брокер остановлен, заявка создается, событие ждет в Outbox.
& docker compose -f $ComposeFile stop rabbitmq | Out-Null
$clientDown = "Клиент без брокера $([guid]::NewGuid().ToString('N').Substring(0, 6))"
$repairDown = New-RepairRequest $clientDown
Start-Sleep -Seconds 4
$pending = Invoke-Sql 'postgres' 'course' 'gpu_service' `
    "select attempt_count || '|' || (published_at is null) from outbox_events where payload like '%$($repairDown.id)%';"
$auditDown = Invoke-Sql 'audit-postgres' 'audit' 'audit_service' `
    "select count(*) from audit_entries where subject = 'repair/$($repairDown.id)';"
"Брокер остановлен: заявка создана, outbox=$pending, записей аудита=$auditDown"

# Сценарий 2: брокер поднят, Outbox доставляет автоматически.
& docker compose -f $ComposeFile start rabbitmq | Out-Null
Wait-Until { (Invoke-Rabbit 'GET' '/api/overview').rabbitmq_version } 60 'RabbitMQ не поднялся'
Wait-Until {
    (Invoke-Sql 'postgres' 'course' 'gpu_service' `
        "select published_at is not null from outbox_events where payload like '%$($repairDown.id)%';") -eq 't'
} 40 'Событие не опубликовано после старта брокера'
$auditUp = Invoke-Sql 'audit-postgres' 'audit' 'audit_service' `
    "select count(*) from audit_entries where subject = 'repair/$($repairDown.id)';"
"Брокер поднят: событие опубликовано, записей аудита=$auditUp"

# Сценарий 3: повторная публикация того же eventId не создает второй эффект.
$eventId = Invoke-Sql 'postgres' 'course' 'gpu_service' `
    "select event_type || '|' || payload from outbox_events where payload like '%$($repairDown.id)%';"
$eventType, $payload = $eventId -split '\|', 2
$eventUuid = ($payload | ConvertFrom-Json).eventId
$null = Invoke-Rabbit 'POST' '/api/exchanges/%2F/gpu.events.v1/publish' @{
    properties = @{}; routing_key = $eventType; payload = $payload; payload_encoding = 'string'
}
Start-Sleep -Seconds 3
$auditDuplicate = Invoke-Sql 'audit-postgres' 'audit' 'audit_service' `
    "select count(*) from audit_entries where subject = 'repair/$($repairDown.id)';"
$inboxDuplicate = Invoke-Sql 'audit-postgres' 'audit' 'audit_service' `
    "select count(*) from processed_messages where event_id = '$eventUuid';"
"Повторная публикация: записей аудита=$auditDuplicate, inbox=$inboxDuplicate"

# Сценарий 4: некорректное сообщение уходит в DLQ после исчерпания повторов.
$null = Invoke-Rabbit 'POST' '/api/exchanges/%2F/gpu.events.v1/publish' @{
    properties = @{}; routing_key = 'repair.request.created.v1'; payload = '{not-a-json'; payload_encoding = 'string'
}
Wait-Until {
    $dlq = (Invoke-Rabbit 'GET' '/api/queues/%2F/gpu.audit.dlq.v1').messages
    $dlq -and [int]$dlq -ge 1
} 30 'Сообщение не попало в DLQ'
$dlqDepth = (Invoke-Rabbit 'GET' '/api/queues/%2F/gpu.audit.dlq.v1').messages
"Битое сообщение в DLQ: depth=$dlqDepth"

[pscustomobject]@{
    Заявка = $repairDown.id
    OutboxПриОстановке = $pending
    АудитПриОстановке = $auditDown
    АудитПослеСтарта = $auditUp
    АудитПослеДубликата = $auditDuplicate
    InboxДубликата = $inboxDuplicate
    ГлубинаDLQ = $dlqDepth
} | Format-List
