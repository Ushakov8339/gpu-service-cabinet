# Отчёт по лабораторной работе
## Вариант 2 — Личный кабинет редактора
### Предметная область: кабинет сервисного центра по ремонту и обслуживанию видеокарт

Проект: `gpu-service-cabinet`  
Стек: Java 21, Spring Boot 4.1.0, Spring Cloud 2025.1.2 (Gateway, Token Relay), Spring Security,
PostgreSQL 17.6, Redis, Flyway, Testcontainers, Keycloak 26.3.2, Micrometer / OpenTelemetry
(Tempo, Prometheus, Grafana, Loki, Alertmanager)  
Запуск тестов: `.\mvnw.cmd test` → **Tests run: 21, Failures: 0, Errors: 0, BUILD SUCCESS**
(gpu-service — 7, billing-service — 9, gateway-service — 5)

---

## Пункт 1. Чтение и изменение разделены между ролями READER и EDITOR

**Реализация.** Две роли, методная авторизация (`@EnableMethodSecurity` + `@PreAuthorize`):

| Метод | Путь | Аннотация | Доступ |
|-------|------|-----------|--------|
| GET | `/api/requests` | `hasAnyRole('READER','EDITOR')` | client, operator |
| GET | `/api/requests/{id}` | `hasAnyRole('READER','EDITOR')` | client, operator |
| POST | `/api/requests` | `hasRole('EDITOR')` | только operator |
| PATCH | `/api/requests/{id}` | `hasRole('EDITOR')` | только operator |

Код: `gpu-service/src/main/java/edu/rutmiit/enterprise/gpuservice/api/RepairController.java`

Пользователи (`SessionSecurityConfig.java`):
- `client/client` → `ROLE_READER` (только чтение заявок);
- `operator/operator` → `ROLE_READER`, `ROLE_EDITOR` (оператор — носитель роли EDITOR).

**Доказательство (из `SessionHttpTest`):**

| Запрос | Пользователь | Статус |
|--------|--------------|--------|
| GET `/api/requests` (после логина) | client (READER) | **200** |
| POST `/api/requests` | client (READER) | **403** |
| POST `/api/requests` | operator (EDITOR) | **201** |
| PATCH `/api/requests/{id}` | operator (EDITOR) | **200** |

---

## Пункт 2. Form login с BCrypt и защитой от session fixation

**Реализация** (`config/SessionSecurityConfig.java`, профиль `session-auth`):

1. **Form login** — `.formLogin(form -> form.defaultSuccessUrl("/api/requests", true))`;
   страница `/login` доступна анониму, после успеха — редирект на список заявок.
2. **BCrypt** — `BCryptPasswordEncoder` хеширует пароли при создании `UserDetailsService`:
   ```java
   User.withUsername("operator").password(encoder.encode("operator")).roles("READER", "EDITOR")
   ```
3. **Session fixation** — `.sessionManagement(session -> session
   .sessionFixation(fixation -> fixation.migrateSession())
   .maximumSessions(1))` + бин `HttpSessionEventPublisher`
   (старая сессия мигрирует на новую при логине; повторный логин вытесняет предыдущую сессию).

**Доказательства (из `SessionHttpTest` и `SessionSecurityConfigTest`):**

- Пароль в конфигурации **не** равен открытому виду: `assertThat(operator.getPassword()).isNotEqualTo("operator")`, `encoder.matches("operator", ...)` → **true**;
- Аноним: GET `/api/requests` → **302** → `Location: .../login`;
- Повторный логин того же пользователя: первая сессия получает `"session has been expired"`, вторая работает (**200**);
- Assertion из логина: `set-cookie` содержит `JSESSIONID=`, `HttpOnly`, `SameSite=Lax`.

---

## Пункт 3. CSRF token через отдельный endpoint + POST/PATCH cookie-to-header

**Реализация:**

1. **Отдельный endpoint** — `GET /csrf` (`api/CsrfController.java`):
   ```json
   {"headerName":"X-XSRF-TOKEN","parameterName":"_csrf","token":"..."}
   ```
2. **Cookie-to-header** — репозиторий `CookieCsrfTokenRepository.withHttpOnlyFalse()`:
   токен лежит в cookie `XSRF-TOKEN` (JS-readable) **и** в сессии; клиент читает cookie/endpoint
   и передаёт значение в заголовке `X-XSRF-TOKEN` изменяющего запроса.

**Пример (сценарий из `SessionHttpTest.Browser`):**

```text
1. POST /login  (форма, _csrf из HTML)     → 302, Set-Cookie: JSESSIONID, XSRF-TOKEN
2. GET  /csrf                              → 200, {"token":"..."}
3. POST /api/requests
     Cookie: JSESSIONID=...; XSRF-TOKEN=...
     X-XSRF-TOKEN: <token из GET /csrf>     → 201 Created
4. PATCH /api/requests/{id}
     X-XSRF-TOKEN: <token>                  → 200 OK, тело: status=IN_PROGRESS
```

**Статусы (из `SessionHttpTest.lessonRequestsEnforceAuthenticationCsrfRolesAndLogout`):**

| Запрос | Заголовок X-XSRF-TOKEN | Статус |
|--------|------------------------|--------|
| POST `/api/requests` | токен из `GET /csrf` | **201** |
| POST `/api/requests` | **отсутствует** | **403** |
| POST `/api/requests` | raw cookie `XSRF-TOKEN` (≠ значения в сессии) | **403** |
| PATCH `/api/requests/{id}` | токен из `GET /csrf` | **200** |

---

## Пункт 4. После logout прежний JSESSIONID не даёт доступа

**Реализация:** `.logout(logout -> logout.deleteCookies("JSESSIONID", "XSRF-TOKEN"))` —
при logout сервер инвалидирует сессию и удаляет обе cookie.

**Доказательство (из `SessionHttpTest`):**

```text
1. operator логинится, запоминает cookie JSESSIONID = <oldId>
2. POST /logout (c X-XSRF-TOKEN)            → 302
3. GET  /api/requests (после logout)        → 302 → Location: .../login
4. Replay: GET /api/requests
     Cookie: JSESSIONID=<oldId>  (вручную, новым HttpClient)
                                 → 302 → Location: .../login
```

Старый `JSESSIONID` после logout **не открывает** `/api/requests` — сервер отвечает
редиректом на страницу входа (**302**), т.к. сессия уничтожена.

---

## Сводная таблица статусов ответов

| # | Сценарий | Ожидаемый статус | Подтверждено |
|---|----------|------------------|--------------|
| 1 | Аноним GET `/api/requests` | 302 → /login | ✓ тест |
| 2 | client (READER) GET `/api/requests` | 200 | ✓ тест |
| 3 | client (READER) POST `/api/requests` | **403** | ✓ тест |
| 4 | operator (EDITOR) POST `/api/requests` | **201** | ✓ тест |
| 5 | operator PATCH `/api/requests/{id}` (cookie-to-header) | **200** | ✓ тест |
| 6 | POST без заголовка `X-XSRF-TOKEN` | **403** | ✓ тест |
| 7 | POST с raw cookie-значением вместо токена | **403** | ✓ тест |
| 8 | logout → GET `/api/requests` | 302 → /login | ✓ тест |
| 9 | replay старого `JSESSIONID` после logout | **302** → /login | ✓ тест |
| 10 | второй логин вытесняет первую сессию | «session has been expired» | ✓ тест |

**Итог:** `.\mvnw.cmd test` → `Tests run: 4, Failures: 0, Errors: 0` — все 4 пункта Варианта 2 реализованы и подтверждены автоматическими тестами.

---

# Лабораторная работа 3 — OAuth 2.0 / OIDC / JWT (service-to-service)

Когда архитектура выходит за рамки монолита (SPA-клиенты, BFF, микросервисы, фоновые воркеры),
локальной таблицы пользователей недостаточно. Учётная запись управляется централизованно
(**Keycloak**), а независимые сервисы проверяют короткоживущий контекст авторизации по **JWT**,
не запрашивая и не храня пароль.

**Ключевые понятия:**
- **OAuth 2.0** — делегирование полномочий (авторизация); **OIDC** — аутентификация поверх OAuth (scope `openid`, ID token).
- **Access token** — для Resource Server (нашего API); **ID token** — только для клиента; Resource Server никогда не принимает ID token.
- **Client Credentials** — поток M2M: сервис сам аутентифицируется (`client_id` + `client_secret`) без пользователя. Password grant признан устаревшим и отключён в realm (`directAccessGrantsEnabled=false`).

**Правила валидации JWT на Resource Server** (одной подписи недостаточно):
1. подпись по открытым ключам из **JWKS** (алгоритм допустим);
2. `iss` — сверяется посимвольно с ожидаемым issuer (`localhost` ≠ `127.0.0.1`);
3. `aud` — проверяется наличие **своего** имени в списке аудиторий (не сравнение массива целиком);
4. `exp`/`nbf` — временные рамки с учётом clock skew;
5. наличие требуемых **ролей**/скоупов.

- Токен живёт **300 секунд** (`accessTokenLifespan`); передаётся только в заголовке `Authorization: Bearer` — никогда в URL и не в логах.
- Роли Keycloak лежат в клейме `realm_access.roles`; Spring конвертирует скоупы в `SCOPE_...`,
  а realm-роли — в `ROLE_...` через `JwtRoleConverter` (whitelist известных ролей, `Locale.ROOT`).
- Режим **STATELESS**: состояние аутентификации не сохраняется, каждый запрос несёт свой Bearer-токен. CSRF отключён осознанно: куки для аутентификации не используются (в `gpu-service` с сессиями CSRF остаётся).

---

## Пункт 5. Realm `gpu` и машинные клиенты (least privilege)

**Реализация** (`infra/keycloak/gpu-realm.json`, импорт Keycloak при первом старте контейнера;
для повторного импорта — `docker compose up -d --force-recreate keycloak`):

- `compose.yaml`: `quay.io/keycloak/keycloak:26.3.2`, `start-dev --import-realm --health-enabled=true`,
  `KC_HOSTNAME=http://localhost:8085` (фиксирует `iss` и защищает от расхождения localhost/127.0.0.1);
- `accessTokenLifespan: 300` — короткоживущие access-токены;
- все клиенты — **конфиденциальные машинные**: `publicClient=false`, `serviceAccountsEnabled=true`,
  `standardFlowEnabled=false`, `directAccessGrantsEnabled=false` (password grant выключен).

| clientId | Секрет | Роль сервисной учётки | Целевой API (aud) |
|----------|--------|----------------------|-------------------|
| `gpu-billing-client` | `gpu-billing-secret` | `service` | `billing-service` |
| `gpu-ops-client` | `gpu-ops-secret` | `operator` | `billing-service` |
| `gpu-other-client` | `gpu-other-secret` | `service` | `other-api` (негативный тест) |

Изоляция привилегий: `fullScopeAllowed=false`, `scopeMappings` выдаёт клиенту только его роль;
итоговая роль в токене = пересечение роли сервисной учётки и разрешённых клиенту скоупов.
Protocol-mapper `oidc-audience-mapper` прописывает `aud=billing-service` в access token
(`id.token.claim=false` — клейм не попадает в ID token).

## Пункт 6. Resource Server `billing-service` (порт 8083)

**Реализация:**

1. **pom.xml** — `spring-boot-starter-oauth2-resource-server` (фильтры Bearer + валидация JWT).
2. **application.yml**:
   ```yaml
   spring.security.oauth2.resourceserver.jwt:
     issuer-uri: http://localhost:8085/realms/gpu
     audiences: billing-service
   ```
   Spring сам загружает discovery-документ и JWKS по issuer-uri; `audiences` отсекает чужие токены.
3. **SecurityConfig** — STATELESS, CSRF off, конвертер ролей:
   ```java
   JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
   converter.setJwtGrantedAuthoritiesConverter(new JwtRoleConverter());
   http.authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
       .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
       .csrf(csrf -> csrf.disable())
       .oauth2ResourceServer(s -> s.jwt(jwt -> jwt.jwtAuthenticationConverter(converter)));
   ```
4. **JwtRoleConverter** — разбирает `realm_access.roles`, пропускает только известные роли
   (`Set.of("service","operator")` → `ROLE_SERVICE`/`ROLE_OPERATOR`), скоупы `SCOPE_...` сохраняются,
   неизвестные строки игнорируются (`Locale.ROOT` исключает влияние локали).
5. **BillingEstimateController** (`/internal`) — данные захардкожены (цель — изолированная проверка авторизации):
   ```java
   @GetMapping("/repairs/{repairId}/estimate") @PreAuthorize("hasRole('SERVICE')")
   → {repairId, parts:[{name,cost}...], laborCost, total}   // смета на ремонт

   @GetMapping("/tariffs") @PreAuthorize("hasRole('OPERATOR')")
   → {service:"billing-service", status:"ok", tariffs:{...}}
   ```

## Пункт 7. Доказательства

**Автоматически (`BillingJwtHttpTest`, 3 теста; Keycloak не нужен — тест поднимает
собственный JWKS-сервер и подписывает токены ключом Nimbus):**

| Токен | Запрос | Статус |
|-------|--------|--------|
| aud=billing-service, роль service | GET `/internal/repairs/{id}/estimate` | **200** |
| роль service → на операторский эндпоинт | GET `/internal/tariffs` | **403** |
| роль operator → на смету | GET `/internal/repairs/{id}/estimate` | **403** |
| роль operator | GET `/internal/tariffs` | **200** |
| без токена | — | **401** |
| мусорная строка вместо JWT | — | **401** |
| aud=`other-api` (gpu-other-client) | — | **401** (отсекается по aud, до проверки роли) |
| другой `iss` | — | **401** |
| истёкший (`exp` в прошлом) | — | **401** |
| `nbf` в будущем | — | **401** |
| подпись чужим ключом (impostor) | — | **401** |
| неизвестная роль `admin` | — | **403** |

Плюс: в ответах **отсутствует `set-cookie`** — сессии не создаются (STATELESS).

**Демонстрация (`scripts/demo-m2m.ps1` — роль фонового микросервиса):**

| Шаг | Действие | Результат |
|-----|----------|-----------|
| 1 | discovery-документ realm gpu | issuer, token_endpoint, jwks_uri |
| 2 | `client_credentials` от `gpu-billing-client` | `token_type=Bearer`, `expires_in=300` |
| 3 | decode payload | `iss=.../realms/gpu`, `aud=billing-service`, роль `service` в `realm_access` |
| 4 | GET estimate с Bearer | **200** + JSON сметы |
| 5.1 | без токена | **401** |
| 5.2–5.4 | ops-клиент: estimate **403**, tariffs **200**; billing-клиент: tariffs **403** | разграничение ролей |
| 5.5 | `gpu-other-client` (aud=other-api) | **401** |

## Сводная таблица (лаба 3)

| # | Сценарий | Ожидаемый статус | Подтверждено |
|---|----------|------------------|--------------|
| 1 | service-клиент → смета | 200 | ✓ тест + скрипт |
| 2 | service-клиент → тарифы | 403 | ✓ тест + скрипт |
| 3 | operator → смета | 403 | ✓ тест + скрипт |
| 4 | operator → тарифы | 200 | ✓ тест + скрипт |
| 5 | без токена | 401 | ✓ тест + скрипт |
| 6 | aud=other-api | 401 | ✓ тест + скрипт |
| 7 | чужой iss / истёкший / nbf / impostor-подпись | 401 | ✓ тест |
| 8 | неизвестная роль | 403 | ✓ тест |
| 9 | отсутствие set-cookie (STATELESS) | — | ✓ тест |

**Итог:** лаба 3 реализована отдельным модулем `billing-service` (по аналогии с эталоном
`recommendation-service`) и подтверждена автоматическими тестами (`BillingJwtHttpTest`,
в том числе с testcontainers-JWKS) и скриптом демонстрации `demo-m2m.ps1`.

---

# Лабораторная работа 5 — Gateway / BFF / Token Relay

Монолиты с веб-сессиями не переносятся на микросервисы напрямую: браузер — лишь один из
клиентов, а access-токен не должен попадать в браузер. Шаблон **BFF (Backend for Frontend)**
переносит разговор с Keycloak на серверный шлюз. Браузеру остаётся только cookie `SESSION`
шлюза; access/refresh токены живут в веб-сессии, которая хранится на сервере в **Redis**.
При проксировании API шлюз подставляет Bearer-токен в `Authorization` — это **Token Relay**.
Downstream перестаёт знать о браузерах: он принимает только явные Bearer-контексты.

**Ключевые понятия:**
- **Gateway** — единая точка входа (маршрутизация, аутентификация пользователя), Spring Cloud Gateway (WebFlux);
- **BFF** — бэкенд-для-фронтенда: все sensitive-данные (токены) — на серверной стороне;
- **Token Relay** — ретрансляция authorized client из сессии в исходящий запрос;
- **Redis + Spring Session** — сессии переживают рестарт шлюза, namespace `gpu:gateway:sessions` изолирует их от других приложений.

## Пункт 8. Gateway-модуль: OIDC-логин, BFF-эндпоинты, сессии в Redis

**Реализация** (новый модуль `gateway-service`, порт **8088**):

1. `pom.xml` — `spring-cloud-starter-gateway-server-webflux` + `oauth2-client` +
   `session-data-redis` + `data-redis-reactive`; в parent (`pom.xml`) добавлен
   BOM `spring-cloud-dependencies:2025.1.2` и модуль `gateway-service`;
2. `SecurityConfig` — `oauth2Login` + `oauth2Client` + `logout`;
   `ServerOAuth2AuthorizedClientRepository = WebSessionServerOAuth2AuthorizedClientRepository` —
   токены хранятся в веб-сессии (Redis), а не в браузере и не в памяти процесса;
3. `application.yml` — issuer `http://localhost:8085/realms/gpu`, registration `keycloak`:
   client `gpu-bff`, secret из `GPU_BFF_CLIENT_SECRET`, `authorization_code`,
   scope `openid,profile,email`; cookie `SESSION` — `HttpOnly`, `SameSite=Lax`;
   таймауты прокси: connect 500 мс, response 3 с;
4. `BffController` — `GET /bff/csrf` (отдаёт `CsrfToken` шлюза браузеру) и
   `GET /bff/me` (`preferred_username`, а не subject-UUID); `index.html` —
   вход по ссылке `/oauth2/authorization/keycloak` и кнопки «Текущий пользователь», «Заявки на ремонт».

## Пункт 9. Единственный маршрут — белый список + Token Relay

**Реализация** (`gateway-service/src/main/resources/application.yml`):

```yaml
spring.cloud.gateway.server.webflux.routes:
  - id: gpu
    uri: http://localhost:8080          # gpu-service
    predicates: [ Path=/api/requests,/api/requests/** ]
    filters: [ TokenRelay= ]
```

- **белый список**: наружу опубликованы только маршруты заявок; служебные пути downstream
  (`/internal/**`, `/actuator/**`) через шлюз не попадают — их нельзя вызвать с браузерной сессией;
- `TokenRelay=` восстанавливает authorized client из веб-сессии (Redis) и добавляет
  `Authorization: Bearer ...` при проксировании; без сессии шлюз не пропускает запрос дальше login-flow.

## Пункт 10. gpu-service в режиме Token Relay (JWT resource server) + realm `gpu-bff`

**Реализация:**

1. `gpu-service/config/OAuthSecurityConfig.java` (`@Profile("!session-auth")`, `@EnableMethodSecurity`) —
   STATELESS-цепочка: валидация JWT по issuer и `aud=gpu-service`, конвертер ролей,
   отключение сессий и CSRF (куки для аутентификации не используются);
   `permitAll` только для `/actuator/health/**`;
2. `gpu-service/config/JwtRoleConverter.java` — realm-роли `reader/editor/service/operator`
   → `ROLE_...` (whitelist, `Locale.ROOT`), скоупы → `SCOPE_...`;
3. realm `infra/keycloak/gpu-realm.json`:
   - конфиденциальный клиент `gpu-bff` (`standardFlowEnabled=true`, secret `gpu-bff-secret`,
     redirect `http://localhost:8088|18088/login/oauth2/code/keycloak`,
     protocol-mapper `aud-gpu` → `aud=gpu-service`);
   - realm-роли `reader`, `editor`; `scopeMappings`: `gpu-bff` выдаёт только `reader`+`editor`;
   - браузерные пользователи **`client`/`client`** (роль reader) и **`operator`/`operator`**
     (reader + editor) — имена совпадают с пользователями session-auth, сценарии лабы 2–5 согласованы;
4. `compose.yaml` — добавлен Redis 8.2 (сессии шлюза), порт 6379.

Разделение доступа то же, что в лабе 2, но теперь на JWT-контексте:
`GET /api/requests` — `reader`+`editor`; `POST`/`PATCH` — только `editor`.

## Пункт 11. Доказательства

**Автоматически (`gateway-service`, 2 теста):**

| Тест | Что подтверждает |
|------|------------------|
| `BffControllerTest.csrfEndpointReadsTokenFromWebExchangeAttribute` | `/bff/csrf` отдаёт header/parameter/token именно из атрибута exchange (CSRF шлюза), а не изобретает значение |
| `BffControllerTest.meReturnsReadableOidcUsernameInsteadOfSubjectId` | `/bff/me` возвращает `preferred_username` (`operator`), а не `sub`-UUID |

**Сводная таблица (лаба 5):**

| # | Сценарий | Ожидаемый статус/эффект | Подтверждено |
|---|----------|-------------------------|--------------|
| 1 | Прямой `GET http://localhost:8080/api/requests` без `Authorization` | **401** (JWT resource server) | ✓ конфигурация OAuthSecurityConfig + матрица лабы 3 |
| 2 | `GET http://localhost:8088/api/requests` до входа | **302** → форма Keycloak | → демо |
| 3 | Вход `operator/operator` через шлюз, `GET /api/requests` | **200**, JSON заявок | → демо (TokenRelay) |
| 4 | DevTools: LocalStorage/SessionStorage пусты; cookie — только `SESSION` gateway | access-токена в браузере нет | → демо (BFF) |
| 5 | `POST /api/requests` без CSRF-заголовка | **403** | → демо |
| 6 | `POST /api/requests` с `X-CSRF-TOKEN` из `GET /bff/csrf` | **201** | → демо |
| 7 | `client` (reader) через шлюз: POST | **403** (роли на JWT) | ✓ логика конвертера = лаба 2/3; → демо |
| 8 | Попытка `GET http://localhost:8088/internal/...` через шлюз | не маршрутизируется (нет route в белом списке) | ✓ application.yml |
| 9 | Рестарт gateway + повторный запрос с той же cookie `SESSION` | **200** (сессия в Redis) | → демо |

**Вывод:** браузер аутентифицирован Keycloak, но токены никогда не покидают серверный
периметр: они живут в веб-сессии Redis шлюза, а каждый проксированный запрос downstream
все равно проходит с собственным Bearer (Token Relay).

## Сценарий демонстрации (контрольные точки методички)

```text
1. docker compose up -d; дождаться готовности keycloak (openid-configuration)
2. Терминалы: gpu-service (8080), gateway (8088)
3. http://localhost:8088 → «Войти через Keycloak» → форма → operator/operator
4. DevTools → Application: Cookies: только SESSION (HttpOnly, SameSite=Lax);
   LocalStorage/SessionStorage пустые → токен не в браузере (BFF)
5. «Текущий пользователь» → {"name":"operator"}       (GET /bff/me)
6. «Заявки на ремонт» → 200, список заявок            (Token Relay)
7. client/client: те же шаги; POST → 403 (reader), GET → 200
8. В POST-скриптах: GET /bff/csrf → {"headerName":"X-CSRF-TOKEN",...}; POST c этим заголовком → 201
9. Прямой запрос http://localhost:8080/api/requests без Authorization → 401
10. Перезапуск gateway (Ctrl+C → spring-boot:run) → тот же cookie SESSION → всё ещё 200 (Redis)
11. Попытка http://localhost:8088/internal/... → 404 (белый список)
```

---

# Лабораторная работа 6 — Корреляция и распределённая трассировка

Один пользовательский сценарий обслуживают три сервиса (`gateway-service → gpu-service →
billing-service`). Нужны два взаимодополнительных инструмента:

1. **Корреляция `X-Request-ID`** — прикладной UUID запроса для поиска записи во всех логах.
   Шлюз принимает/генерирует его, **нормализует** (единственный валидный UUID сохраняется,
   всё прочее — новый UUID), печатает в ответ и передаёт downstream; каждый сервис кладёт
   значение в `MDC`, поэтому каждая строка лога этого запроса в любом сервисе несёт одинаковый `requestId`.
2. **Трассировка (W3C Trace Context)** — техническая: `traceparent` распространяется
   автоматически; Micrometer Tracing формирует спаны по стандарту OTel, экспорт OTLP →
   `http://localhost:4318/v1/traces` (OTel Collector, `batch`) → Tempo ( gRPC 4317).
   Шаблон лога печатает `trace_id`, `span_id`, `request_id`; файл лога — **ECS JSON**.

**Ключевые термины:**
- `trace_id` — общий идентификатор сквозной транзакции; `span_id` — один фрагмент работы; `parentSpanId` образует дерево;
- W3C `traceparent` пересылается между процессами в заголовке — приложение само ничего не изобретает;
- OTLP — protobuf-протокол экспорта; Collector живёт ради batch-буферизации, лимитов и будущих приёмников (sink);
- сэмплирование `probability: 1.0` — для учебного курса фиксируем трейс полностью;
- `context-propagation: auto` + `ContextRegistry` — MDC (`requestId`) переносится по реактивной цепочке WebFlux.

## Пункт 12. Корреляция X-Request-ID в трёх сервисах

**Реализация:**

1. `RequestIds` (`gpu-service`, `billing-service`, `gateway-service`) — константа `HEADER`,
   нормализация: один валидный 36-символьный UUID → lowercase; иначе новый UUID;
   чрезмерно длинные/дублированные/битые значения отбрасываются;
2. `RequestIdFilter` (servlet, `OncePerRequestFilter`, `@Order(HIGHEST_PRECEDENCE+10)`) —
   читает/заменяет header, пишет в ответ, кладёт `requestId` в `MDC`, восстанавливает MDC в `finally`;
3. `RequestIdWebFilter` (реактивный, gateway) — мутация запроса с единственным заголовком,
   запись значения в ответ (включая `beforeCommit`, чтобы ответ backend не задублировал header);
   контекст пишется в реактивную цепочку (`Mono.deferContextual` + `contextWrite`);
4. приложение gateway: `spring.reactor.context-propagation: auto` и `ContextRegistry.registerThreadLocalAccessor("requestId", ...)` —
   MDC восстанавливается на реактивных переключениях потоков;
5. логи: `logging.pattern.correlation = "[app,trace_id=…,span_id=…,request_id=…]"`;
   файлы (ECS JSON): `logging.structured.format.file: ecs` →
   `runtime-logs/{gateway,gpu,billing}-service.log` с полями `traceId`, `spanId`, `requestId`.

## Пункт 13. Трассировка: OTLP → Collector → Tempo; логи ↔ трейсы связка

**Реализация:**

1. во все три сервиса добавлены `spring-boot-starter-opentelemetry` и `management.otlp.metrics.export.enabled=false`
   (метрики отдельно — лаба 7); `management.tracing.propagation.type: w3c`,
   `sampling.probability: 1.0`, OTLP endpoint `http://localhost:4318/v1/traces`;
2. инфраструктура (`compose.yaml` + `infra/`):
   - `otel-collector` (0.132.0, `4318`) — `memory_limiter` + `batch` → `tempo:4317`;
   - `tempo` (2.8.2, HTTP `3200`, OTLP gRPC `4317`, хранение 24 ч);
   - `grafana` (12.1.0) с provisioning: datasource **Tempo** (uid `tempo`),
     `tracesToLogsV2 → Loki` (кнопка «Логи этого трейса» в UI);
3. permitAll `/actuator/health/**` — health-проверки без токенов.

## Пункт 14. Сквозная цепочка сметы: gateway → gpu-service → billing-service

Аналог RecommendationClient из эталона, в домене «смета на ремонт GPU»:

1. `gpu-service/config/HttpClientConfig.java` (`@Profile("!session-auth")`) —
   `RestClient billingRestClient`: JDK HttpClient (connect 500 мс / read 2 с),
   интерцептор OAuth2 (`OAuth2ClientHttpRequestInterceptor`) добавляет client_credentials-токен
   (`clientRegistrationId("billing")` → клиент `gpu-billing-client`, aud `billing-service`) +
   интерцептор корреляции: `MDC["requestId"] → X-Request-ID` заголовок downstream;
2. `gpu-service/application.yml` — `spring.security.oauth2.client.registration.billing`
   (client_credentials) + `app.billing.base-url`;
3. `EstimateClient` → `GET /internal/repairs/{repairId}/estimate` billing-service
   (роль `service` уже в токене m2m);
4. `EstimateController` (`@Profile("!session-auth")`) — `GET /api/requests/{id}/estimate`,
   `@PreAuthorize("hasAnyRole('READER','EDITOR')")`: сначала `requests.findById(id)`
   (404 **без** вызова downstream), затем вызов billing (Bearer + `X-Request-ID` +
   `traceparent` автоматически).

**Важно для устного ответа (интерцептор ≠ трассировка):** автоматическая подстановка
Bearer-токена — это Spring Security `OAuth2ClientHttpRequestInterceptor` (аутентификация);
распространение `traceparent` — это instrumentation Micrometer Observation внутри RestClient
(обсервация). Это независимые механизмы; оба добавляются к одному исходящему запросу.

## Пункт 15. Доказательства

**Автоматически (gpu 3 теста, gateway 3, billing 2):**

| Тест | Что подтверждает |
|------|------------------|
| `RequestIdsTest` (×2 в трёх модулях) | валидный UUID сохраняется (в т.ч. lowercase-нормализация); битые/дублированные/исключения → новый UUID |
| `RequestIdFilterTest` | MDC выставляется до цепочки и восстанавливается после исключения; ответ содержит header |
| `RequestIdWebFilterTest` | дублированный header заменяется одним UUID; upstream-ответ не дублирует его; он же в reactor context |

**Сквозная верификация `scripts/verify-tracing.ps1` (PowerShell 7):**
скрипт выполняет тот же authorization code flow, что браузер (`operator/operator`),
фиксирует заголовки и проверяет цепочку:

| Шаг | Проверка |
|-----|----------|
| 1 | `GET /bff/me` → `operator`; authorization-code flow прошёл |
| 2 | `GET /api/requests/{id}/estimate` с ручным `traceparent` (`00-<traceId>-00f067aa0ba902b7-01`) и заранее заданным `X-Request-ID` → **200** |
| 3 | ответ содержит **ровно один** `X-Request-ID`, равный отправленному, и корректную смету |
| 4 | `X-Request-ID: 1-1-1-1-1` на `/bff/me` заменён на UUID в ответе |
| 5 | `GET /api/requests/<несуществующий>/estimate` → **404**; в логах billing **нет** этого requestId (downstream не вызывался) |
| 6 | через ≤30 с Tempo отдаёт трейс: 3 сервиса (`gateway-service`, `gpu-service`, `billing-service`), **5 HTTP spans** |
| 7 | parent-child цепочка: gateway-server → gateway-client → gpu-server → gpu-client → billing-server; parent первой = `00f067aa0ba902b7` (из traceparent руками); span-id уникальны; traceId во всех — один |
| 8 | в `runtime-logs/*.log` каждого из трёх сервисов есть ECS JSON записи с тем же `requestId` и `traceId` |

**Ожидаемый вывод скрипта:**

```text
Status     : OK
RequestId  : <uuid>
TraceId    : <32 hex>
HttpSpans  : 5
Services   : billing-service, gateway-service, gpu-service
```

## Сценарий демонстрации (контрольные точки методички)

```text
1. Стенд: gateway, gpu, billing, otel-collector, tempo, grafana + Loki (см. лаба 7).
2. curl-демо:
   curl -H "X-Request-ID: <uuid>" http://localhost:8088/api/requests/{id}/estimate
   → 200; header X-Request-ID в ответе равен отправленному (смотри curl -i).
3. Loki/Grafana Explore: {job="gpu-apps",service="billing-service"} | requestId="<uuid>"
   → записи с тем же requestId; так же для gpu-service и gateway-service → одна корреляция на 3 сервиса.
4. Tempo: открыть трейс по `traceId` (из лога или exemplar):
   waterfall: 5 HTTP spans, parent-child, длительности; кнопка «Logs for this span» → Loki.
5. curl повторно с битым X-Request-ID → в ответе свежий UUID (нормализация).
6. 404 несуществующей заявки → в Tempo нет downstream span billing (по данному requestId),
   мораль: «сначала проверь свои данные, потом ходи по сети».
```

---

# Лабораторная работа 7 — Production observability: метрики, дашборд, логи, алерты

Наблюдаемость строится на трёх источниках, которые связаны между собой:
**метрики** (Prometheus) → что сломалось; **логи** (Loki) → где и с каким окружением;
**трейсы** (Tempo) → как проследить конкретный запрос. Всё это управляется схемой
**SLI/SLO** и правилами **алертинга**.

**Ключевые понятия:**
- **Golden signals**: Latency, Traffic, Errors, Saturation — минимальный четырёхпанельный набор для production-наблюдаемости;
- **SLI** — измеряемая доля «хороших» запросов; **SLO** — целевой процент SLI за окно; **error budget** = 1 − SLO;
- **Management-порт** — метрики, health и probes на отдельном порту: бизнес-API и служебное API разделены;
- **Alertmanager** — доставка/маршрутизация алертов ( здесь — локально, без внешних каналов);
- **Fault injection** (`DiagnosticMode`) — управляемый отказ для проверки алёрта, а не «сломать руками».

## Пункт 16. Метрики: management-порты, histograms, прикладные и SLI/SLO

**Реализация (все три сервиса):**

1. зависимость `micrometer-registry-prometheus`; `management.server.port`:
   **9088** (gateway), **9080** (gpu), **9083** (billing), адрес `127.0.0.1` (только localhost);
   expose: `health,prometheus`; probes enabled + `add-additional-paths` → `/livez`, `/readyz`;
   readiness-группы: gpu — `readinessState,db`; gateway — `readinessState,redis`;
2. распределения: `http.server.requests` — percentile-histogram + SLO-бакеты
   `100ms,300ms,500ms,1s,2s` (min 1 мс, max 3 с);
3. прикладные метрики (`billing-service/service/BillingEstimateService.java`):
   - `billing.estimates{result=success|failure}` — счётчик расчётов смет;
   - `billing.processing{result}` — таймер расчёта (SLO 500 мс и 1 с, percentile histogram);
   - `billing.active` — gauge «сколько расчётов выполняются прямо сейчас»;
4. **SLI/SLO маршрута сметы:**
   
   > **SLI** = доля обращений `GET /internal/repairs/{repairId}/estimate` со статусом **200**
   > и длительностью **не более 500 мс**.
   > **SLO** = **99,5 %** за 7 дней → error budget **0,5 %** (≈ 50 минут деградации в неделю).
   
   PromQL (recording rule, окно для дашборда 5 минут):
   ```
   gpu:billing_good_ratio:rate5m =
     rate(http_server_requests_seconds_bucket{job="billing-service",status="200",le="0.5"}[5m])
     / rate(http_server_requests_seconds_count{..., status=~"2..|5.."}[5m])
   ```

## Пункт 17. Grafana: дашборд Golden Signals и логи (Loki + Alloy)

**Реализация:**

1. `infra/grafana/provisioning/datasources/gpu.yaml` — три datasources с cross-links:
   Prometheus (`exemplarTraceIdDestinations → Tempo`), Tempo (`tracesToLogsV2 → Loki`),
   Loki (`derivedFields` по `"traceId"` → Tempo);
2. `infra/grafana/dashboards/golden-signals.json` (uid **`gpu-golden-signals`**, 10 панелей):
   | # | Панель | Сигнал |
   |---|--------|--------|
   | 1 | rate запросов `/api/requests*`, `/internal/repairs/*` | Traffic |
   | 2 | `gpu:billing_error_ratio:rate1m` (доля 5xx) | Errors |
   | 3 | p50/p95 latency смет (histogram_quantile) | Latency |
   | 4 | занятость JVM heap | Saturation |
   | 5 | `billing.estimates_total{result}` | Errors (app-level) |
   | 6 | `billing_active` | Saturation (app-level) |
   | 7 | **SLI stat**: `gpu:billing_good_ratio:rate5m`, threshold 0.995 (зелёный ≥) | SLO |
   | 8 | `up{job=~...}` — доступность targets | Scrape |
   | 9 | **Runbook** (панель-текст): что делать при сигнале | Ops |
   | 10 | Логи ошибок: `{job="gpu-apps",service="billing-service"} | json | outcome="failure"` | Errors (logs) |
3. сбор логов: `logging.structured.format.file: ecs` → файлы `runtime-logs/*.log`;
   `infra/alloy/config.alloy` читает их и пушит в Loki (`job=gpu-apps`,
   лейбл `service=gateway/gpu/billing`); `infra/loki/loki.yaml` — хранение 24 ч,
   `allow_structured_metadata: true` (для `| json`).

## Пункт 18. Алерты: правила, DiagnosticMode, жизненный цикл

**Реализация:**

1. `infra/prometheus/alerts.yml` — recording-правила (prefix **`gpu:`**):
   `gpu:billing_requests:rate1m`, `gpu:billing_errors:rate1m`, `gpu:billing_error_ratio:rate1m`,
   `gpu:billing_requests:increase1m`, `gpu:billing_good_ratio:rate5m`;
   алерты:
   - **`GpuBillingHighErrorRatio`**: `gpu:billing_error_ratio:rate1m > 0.2`
     **и** `gpu:billing_requests:increase1m >= 10`, `for: 20s`
     (устойчивая доля 5xx, а не один залипший запрос); лейблы `severity=warning, team=gpu`,
     аннотации `dashboard_url`/`runbook_url` на панели дашборда;
   - **`GpuScrapeTargetDown`**: `up{job=~"gateway-service|gpu-service|billing-service"} == 0`, `for: 30s`;
2. `infra/prometheus/prometheus.yml` — scrape трёх management-портов через
   `host.docker.internal` (контейнер → хост), interval 5s, `exemplar-storage`;
   alerting → `alertmanager:9093`;
3. `infra/alertmanager/alertmanager.yml` — маршрут `local-only`
   (`group_by [alertname, job]`, `group_wait 5s`, `repeat_interval 4h`); внешних каналов нет;
4. **DiagnosticMode** (`billing-service/service/DiagnosticMode.java`) — fault injection
   с самоистечением: режим `NORMAL` / `SLOW` (задержка 750 мс — ломает SLO 500 мс, но не
   таймаут клиента 2 с) / `FAIL` (немедленный 503), TTL 1..120 с;
   админ-API (роль operator, клиент `gpu-ops-client`):
   `GET /internal/admin/info`, `PUT/GET /internal/admin/failure-mode`;
5. вместо ручного «сломать руками» — управляемый режим: сценарий
   `set-diagnostic-mode.ps1 -Mode FAIL -Seconds 120`.

**Жизненный цикл алерта в демо:** `pending` → `firing` за ~20 с (условие + `for`),
после восстановления (`NORMAL`) алерт гаснет ~ через минуту, когда 5xx уходят
из скользящего минутного окна.

**Правила проверяются юнит-подходом** `promtool test rules`
(`infra/prometheus/rules-test.yml`, 5 сценариев): здоровые ряды → нет алерта;
отсутствие трафика → нет алерта (`increase1m == 0`); слишком мало запросов → нет алерта;
80 % 5xx при ≥10 req/min → pending (15 c) → firing (1 мин, с аннотациями и метками) →
погашенный после восстановления (на 3-й минуте алёрта больше нет); отдельный сценарий SLI
`good-sli-counts-only-fast-success` даёт ровно **0.6** (6 из 10: «хорошими» считаются
только ответы 200 не дольше 500 мс из всех ответов маршрута).

## Пункт 19. Доказательства

**Автоматически (billing, 4 новых теста к лабе 3):**

| Тест | Что подтверждает |
|------|------------------|
| `DiagnosticModeTest.modeExpiresAndCanBeResetWithoutSleeping` | TTL 2 с сам сбрасывает FAIL; `change(NORMAL)` возвращает режим без ожидания |
| `DiagnosticModeTest.rejectsUnboundedDiagnosticDuration` | TTL ограничен 1..120 с (0 и 121 → `ResponseStatusException`) |
| `BillingEstimateServiceTest` | счётчики только с разрешёнными тегами (`result ∈ success|failure`), таймер failure засчитан, gauge `billing.active` возвращается в 0 после всех путей, включая исключение |
| `BillingJwtHttpTest.diagnosticModeRequiresOperatorAndDoesNotGrantBusinessAccess` | управленческий функционал (SLO-режим) есть **не** выдаёт бизнес-доступ: service-клиент PUT → **403**, operator PUT → **200**, потом service GET сметы → **503** (работает), operator → смета **403** (роль не расширилась) |

**promtool (конфигурация и правила):**

```powershell
docker compose run --rm --no-deps --entrypoint promtool prometheus check config /etc/prometheus/prometheus.yml
docker compose run --rm --no-deps -w /etc/prometheus --entrypoint promtool prometheus test rules rules-test.yml
```
→ все 5 сценариев правил проходят.

**Сквозная верификация `scripts/verify-observability.ps1` (PowerShell 7):**

| Шаг | Проверка |
|-----|----------|
| 1 | `smoke-health` — 14 URL (probes 6, prometheus 3, Prometheus/Alertmanager/Loki/Tempo/Grafana) = 200 |
| 2 | Prometheus `api/v1/targets` — ровно 3 target, все `up` |
| 3 | `verify-tracing` — Status OK, HttpSpans = 5 (лаба 6 как предусловие) |
| 4 | Loki: трёхсервисные ECS JSON записи по requestId+traceId |
| 5 | Grafana: datasources `prometheus|tempo|loki` health OK; Tempo через proxy `/ready`; дашборд `gpu-golden-signals` загружен (≥9 панелей) |
| 6 | метрики присутствуют: histogram billing-маршрута, `billing_estimates_total`, `billing_processing_seconds_count`, `billing_active` |
| 7 | exemplars по маршруту сметы есть, `trace_id` из exemplar находится в Tempo |
| 8 | experiment: NORMAL → SLOW (traffic) → FAIL → пауза: состояние алерта становится `firing` ≤45 c; Alertmanager получил `GpuBillingHighErrorRatio`; `finally` вернул NORMAL; алерт погас ≤ 90 с — **«503 → firing → Alertmanager → NORMAL → resolved»** |

**Ожидаемый вывод скрипта:**

```text
Status          : OK
Targets         : 3
Dashboard       : GPU Golden Signals
JsonLogServices : billing-service, gateway-service, gpu-service
TraceId         : <32 hex>
HttpSpans       : 5
Exemplar        : OK
ExemplarTraceId : <32 hex / base64>
FaultExperiment : 503 -> firing -> Alertmanager -> NORMAL -> resolved
```

## Сценарий демонстрации (контрольные точки методички)

```text
1. docker compose ps; smoke-health.ps1 → все 200; Prometheus /targets → 3 UP.
2. Grafana http://localhost:3000 → dashboards → GPU Golden Signals:
   10 панелей, refresh 5s; панель SLI (7) в зелёной зоне (≥99.5%).
3. Логи: Explore/панель 10: {job="gpu-apps",service="billing-service"} | json | outcome="failure"
   → пусто (штатно); после эксперимента → есть записи с requestId/traceId.
4. Пробег 'generate-traffic.ps1 -Count 30': панели 1–5 обновляются; exemplars
   будут видны на панели 3 (точки exemplar) → клик → трейс в Tempo → спан → логи в Loki.
5. Эксперимент faults:
   set-diagnostic-mode.ps1 -Mode SLOW -Seconds 20  → панель 3: p95 растёт выше 500 мс,
      панель 7 SLI может упасть ниже 99.5 %, а алёрт по 5xx не срабатывает (5xx нет!) —
      наглядное разделение: SLI/SLO ловит деградацию латентности, алёрт — ошибки.
   set-diagnostic-mode.ps1 -Mode FAIL -Seconds 120 → панель 2 ползёт вверх;
      Prometheus /alerts: GpuBillingHighErrorRatio pending → firing (≤20 с + for);
      Alertmanager (9093) получил alert (группы по [alertname, job]).
   set-diagnostic-mode.ps1 -Mode NORMAL → алёрт гаснет, когда 5xx уходят из окна (~1 мин).
6. Prometheus /rules: recording-rules gpu:* вычисляются; promtool test rules — юнит-проверка правил.
7. Runbook (панель 9): целевые действия при сигнале: смотреть targets → правильный
   diagnostic-mode → вернуть NORMAL → трейсы/логи через trace_id.
```

**Итог:** лаба 7 реализована конфигурациями и приложенным кодом: management-порты (9080/9083/9088),
Prometheus с правилами SLI/SLO и двумя алертами, Grafana (10-панельный дашборд, подборки
Panels 1–10 и Runbook), Loki + Alloy (job `gpu-apps`), Alertmanager; поведение подтверждено
юнит-тестами (`DiagnosticModeTest`, `BillingEstimateServiceTest`, JWT-матрицей),
`promtool test rules` (5 сценариев) и скриптом `verify-observability.ps1`.
