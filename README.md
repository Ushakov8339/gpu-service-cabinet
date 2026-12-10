# GPU Service Cabinet — Кабинет сервисного центра видеокарт

Учебный Spring Boot-проект (Java 21): заявки на ремонт и обслуживание видеокарт.
Реализованы session-cookie аутентификация с формами, CSRF и session fixation (лаба 2),
service-to-service авторизация Keycloak + OAuth 2.0 Client Credentials + JWT (лаба 3),
вход через шлюз Gateway/BFF с Token Relay (лаба 5), сквозная корреляция `X-Request-ID`
и распределённая трассировка в Tempo (лаба 6), production-observability:
Prometheus, Grafana, Loki, Alertmanager (лаба 7).

## Быстрый запуск для демонстрации (с нуля)

Требования: JDK 21+, PowerShell 7 (для скриптов `verify-*`), Docker Desktop (Linux-контейнеры).
Команды выполняются из корня проекта. Терминалы 2–4 держите открытыми — в каждом живёт свой сервис.

```powershell
# Терминал 1 — инфраструктура: PostgreSQL (5433), Keycloak (8085), Redis (6379, сессии gateway),
# OTel Collector (4318), Tempo (3200), Grafana (3000), Prometheus (9090),
# Alertmanager (9093), Loki (3100), Alloy (чтение runtime-logs в Loki)
docker compose up -d

# Проверить готовность Keycloak (повторять, пока не вернётся issuer/token_endpoint/jwks_uri; первый старт ~1 мин)
Invoke-RestMethod http://localhost:8085/realms/gpu/.well-known/openid-configuration |
  Select-Object issuer, token_endpoint, jwks_uri

Invoke-WebRequest http://localhost:3200/ready    # Tempo (503 при старте допустим, повторить через 15-20 с)
Invoke-WebRequest http://localhost:3100/ready    # Loki

# Терминал 2 — кабинет заявок (порт 8080). Профиль по умолчанию = режим gateway/JWT (лабы 5-7)
.\mvnw.cmd -pl gpu-service spring-boot:run

# Терминал 3 — внутренний сервис смет (порт 8083)
.\mvnw.cmd -pl billing-service spring-boot:run

# Терминал 4 — шлюз BFF (порт 8088). Требует готовый Keycloak: тянет OIDC metadata при старте
.\mvnw.cmd -pl gateway-service spring-boot:run
```

Демонстрация лабы 5: откройте `http://localhost:8088`, войдите как `operator/operator`
или `client/client`. В DevTools токенов быть не должно (только cookie `SESSION` gateway);
кнопки страницы дергают `/bff/me` и `/api/requests` через Token Relay.

Режим лабы 2 (session-auth внутри gpu-service, без gateway):

```powershell
.\mvnw.cmd -pl gpu-service spring-boot:run "-Dspring-boot.run.profiles=session-auth"
# вход http://localhost:8080/login (client/client, operator/operator)
```

### Порты и URL

| Компонент | Адрес | Логин |
|-----------|-------|-------|
| Gateway (BFF), лаба 5 | `http://localhost:8088` | Keycloak: `client\|client`, `operator\|operator` |
| Кабинет gpu-service | `http://localhost:8080` | — (Bearer за gateway) |
| Сметы billing-service | `http://localhost:8083` | — (Bearer) |
| Метрики /actuator/prometheus | `127.0.0.1:9088` (gateway), `9080` (gpu), `9083` (billing) | — |
| Probes `/livez`, `/readyz` | на основных портах сервисов: 8088 (gateway), 8080 (gpu), 8083 (billing) | — |
| Keycloak | `http://localhost:8085` (админка `/admin`) | `admin` / `admin-dev-only` |
| PostgreSQL | `127.0.0.1:5433` (БД `gpu_service`) | `course` / `course-dev-only` |
| Redis | `127.0.0.1:6379` (namespace `gpu:gateway:sessions`) | — |
| Tempo | `http://localhost:3200` (API трейсов, Grafana source) | — |
| OTel Collector | `127.0.0.1:4318` (OTLP HTTP) | — |
| Prometheus | `http://localhost:9090` (`/targets`, `/alerts`, `/rules`) | — |
| Alertmanager | `http://localhost:9093` | — |
| Loki | `http://localhost:3100` (job `gpu-apps`) | — |
| Grafana | `http://localhost:3000` | `admin` / `admin-dev-only` |

Единственный маршрут gateway — белый список `Path=/api/requests,/api/requests/**` →
`http://localhost:8080` с `TokenRelay=`. Служебные пути downstream (`/internal/**`) наружу не публикуются.
Если порт 8088 занят: `$env:SERVER_PORT='18088'` — этот redirect URI тоже зарегистрирован в realm.

### Пользователи

| Контекст | Логин | Пароль | Роль |
|----------|-------|--------|------|
| Keycloak, браузер через gateway (лаба 5) | `client` | `client` | `reader` — чтение заявок |
| Keycloak, браузер через gateway (лаба 5) | `operator` | `operator` | `reader` + `editor` |
| In-memory session-auth (лаба 2, профиль session-auth) | `client` | `client` | `READER` |
| In-memory session-auth (лаба 2) | `operator` | `operator` | `READER` + `EDITOR` |

Машинные клиенты realm `gpu` (Client Credentials):

| clientId | Секрет | Роль | Аудитория (aud) |
|----------|--------|------|-----------------|
| `gpu-billing-client` | `gpu-billing-secret` | `service` | `billing-service` |
| `gpu-ops-client` | `gpu-ops-secret` | `operator` | `billing-service` (управление diagnostic-mode) |
| `gpu-other-client` | `gpu-other-secret` | `service` | `other-api` (негативный тест) |
| `gpu-bff` | `gpu-bff-secret` | authorization code, браузер | `gpu-service` |

Секрет `gpu-bff` gateway берёт из `GPU_BFF_CLIENT_SECRET` (`.env.example`).

## API

Кабинет (gpu-service, режимы session-auth и JWT идентичны по правам):

| Метод | Путь | Роль | Описание |
|-------|------|------|----------|
| GET | `/api/requests` | READER / EDITOR | Список заявок |
| GET | `/api/requests/{id}` | READER / EDITOR | Заявка по id |
| POST | `/api/requests` | EDITOR | Создание заявки (201) |
| PATCH | `/api/requests/{id}` | EDITOR | Обновление статуса/описания/приоритета |
| GET | `/api/requests/{id}/estimate` | READER / EDITOR | Смета заявки (лаба 6; только в режиме gateway) |
| GET | `/csrf` | authenticated | CSRF token (только session-auth) |

В режиме session-auth изменяющие запросы требуют cookie + `X-XSRF-TOKEN`;
в режиме gateway CSRF-токен берётся из `GET http://localhost:8088/bff/csrf`.

Billing service (порт 8083, Bearer, realm `gpu`):

| Метод | Путь | Роль | Описание |
|-------|------|------|----------|
| GET | `/internal/repairs/{repairId}/estimate` | `service` | Смета на ремонт |
| GET | `/internal/tariffs` | `operator` | Тарифы сервисного центра |
| GET | `/internal/admin/info` | `operator` | Статус сервиса (лаба 7) |
| PUT/GET | `/internal/admin/failure-mode?mode=&seconds=` | `operator` | Diagnostic mode: NORMAL/SLOW/FAIL, TTL 1..120 с (лаба 7) |

Важная деталь: realm импортируется только при первом старте контейнера. После изменения
`infra/keycloak/gpu-realm.json` выполните `docker compose up -d --force-recreate keycloak`,
затем дождитесь 200 от `http://localhost:8085/realms/gpu/.well-known/openid-configuration`.

### Service-to-service: демонстрация m2m (лаба 3)

```powershell
.\scripts\demo-m2m.ps1
```

### Сквозная смета (лаба 6)

`GET /api/requests/{id}/estimate` через gateway → gpu-service убеждается, что заявка существует
(404 без вызова downstream), и вызывает billing-service через `RestClient` c
`client_credentials` (`gpu-billing-client`, aud `billing-service`, роль `service`).
Сквозная проверка: `.\scripts\verify-tracing.ps1`.

## Проверка

```powershell
.\mvnw.cmd test                      # 21 тест: gpu 7, billing 9, gateway 5 (Docker обязателен - Testcontainers)
.\scripts\smoke-health.ps1           # 14 URL: probes сервисов, prometheus endpoints, Tempo/Loki/Grafana/Alertmanager
.\scripts\verify-tracing.ps1         # Status=OK, HttpSpans=5 (лаба 6)
.\scripts\verify-observability.ps1   # дашборд, Loki, метрики, exemplars, алерт-эксперимент (лаба 7)
```

Правила Prometheus проверяются независимо на синтетических рядах (promtool):

```powershell
docker compose run --rm --no-deps --entrypoint promtool prometheus check config /etc/prometheus/prometheus.yml
docker compose run --rm --no-deps -w /etc/prometheus --entrypoint promtool prometheus test rules rules-test.yml
```

История проверок и таблицы статусов — в `report.md` (главы лаб 5, 6, 7).

Остановка: `docker compose down` (данные в named volumes), `docker compose down -v` — полный сброс.
Логи приложений при запуске через Maven Wrapper собираются в `runtime-logs/*.log` (ECS JSON,
поля `traceId`, `spanId`, `requestId`), их читает Alloy и отдаёт в Loki (`job=gpu-apps`).

## Структура

```
gpu-service-cabinet/
├── pom.xml                  # parent (spring-cloud BOM 2025.1.2; модули: gpu-service, billing-service, gateway-service)
├── compose.yaml             # 10 сервисов: postgres/keycloak/redis + otel-collector/tempo/grafana/prometheus/alertmanager/loki/alloy
├── .env.example             # DB_*, KC_*, GPU_*_CLIENT_SECRET
├── report.md                # отчёт: лабы 2, 3, 5, 6, 7
├── infra/
│   ├── keycloak/gpu-realm.json          # realm gpu: роли reader/editor/service/operator, клиентов 4
│   ├── otel/otel-collector.yaml         # OTLP 4318 -> Tempo 4317
│   ├── tempo/tempo.yaml                 # хранение трейсов (24h)
│   ├── prometheus/prometheus.yml        # scrape 3 management-портов + rule_files + alertmanager
│   ├── prometheus/alerts.yml            # recording gpu:* + alert GpuBillingHighErrorRatio/GpuScrapeTargetDown
│   ├── prometheus/rules-test.yml        # promtool-тесты правил
│   ├── alertmanager/alertmanager.yml    # локальный приём алертов
│   ├── loki/loki.yaml
│   ├── alloy/config.alloy              # runtime-logs -> Loki (job gpu-apps)
│   └── grafana/
│       ├── provisioning/datasources/gpu.yaml   # Prometheus/Tempo/Loki + cross-links (exemplars, trace-links)
│       ├── provisioning/dashboards/gpu.yaml
│       └── dashboards/golden-signals.json      # uid gpu-golden-signals, 10 панелей
├── scripts/                 # demo-m2m, smoke-health, generate-traffic, get-service-token,
│                            # set-diagnostic-mode, verify-tracing, verify-observability
├── gpu-service/             # кабинет заявок (2 режима аутентификации, метрики, трейсинг, логи)
│   └── src/main/java/.../gpuservice/{api,config,domain,repository,service}
├── billing-service/         # сметы, DiagnosticMode, BillingEstimateService
│   └── src/main/java/.../billing/{api,config,service}
└── gateway-service/         # WebFlux шлюз BFF, Redis-сессии, /bff/*, RequestIdWebFilter
    └── src/main/java/.../gateway
```
