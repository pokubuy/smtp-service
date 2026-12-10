# SMTP-уведомления Pokubuy.org

Сервис на Java 25 и Spring Boot 4 получает события из Kafka, сохраняет задания в PostgreSQL и отправляет письма через SMTP-релей. В профиле `mock` соседние сервисы представлены HTTP-генератором событий, а Mailpit принимает письма локально.

## Локальный запуск

```powershell
docker compose up --build -d
```

Когда сервис запустится, отправьте событие регистрации из PowerShell.

```powershell
$eventId = [guid]::NewGuid().ToString()
$event = @{
    eventId = $eventId
    type = 'ACCOUNT_REGISTERED'
    recipient = 'buyer@example.test'
    actionUrl = 'https://account.pokubuy.test/verify?token=demo-token'
}
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/mock/events' `
    -ContentType 'application/json' -Body ($event | ConvertTo-Json)
Invoke-RestMethod -Uri "http://localhost:8080/mock/events/$eventId"
```

Письмо появится в [Mailpit](http://localhost:8025). Адрес в письме демонстрационный. Состояние `SMTP_ACCEPTED` означает, что SMTP-релей принял письмо. Повтор того же события вернёт `queued: false`. Для остановки стенда выполните `docker compose down`.

## Общий стенд с gateway и backend

Разместите репозитории `gateway` и `smtp-service` рядом. Из папки `gateway` выполните:

```powershell
git submodule update --init
docker compose -f docker-compose.int.yaml up --build -d
```

Для другого расположения репозитория задайте `SMTP_SERVICE_CONTEXT`. В общем стенде `backend` передаёт письма из своего outbox на внутренний порт `smtp-service:2525` с SMTP-аутентификацией. SMTP-сервис сохраняет письмо в своей очереди до подтверждения приёма и использует исходный `X-Pokubuy-Notification-Id` для устранения дублей. Письмо сохраняет тему, текст и получателя. В качестве SMTP-релея на стенде используется [Mailpit](http://localhost:8025). [Дашборд SMTP](http://localhost:3000/d/pokubuy-notifications) показывает такие письма под типом `BACKEND_MAIL`.

Канал включается профилем `backend-relay`. Compose передаёт обоим сервисам общий `SMTP_RELAY_PASSWORD` для пользователя `backend` и согласованный адрес отправителя через `SMTP_RELAY_FROM`. Входящий порт доступен в сети Compose. Для независимых источников писем, использующих одну очередь, задайте разные `SMTP_RELAY_SOURCE`. Уведомления из Kafka по-прежнему поступают из топика `notifications.email.v1`.

Чтобы проверить передачу письма от backend, дождитесь строки `Migrations completed` в журнале `user-service` при первом запуске. Зарегистрируйте покупателя через gateway и создайте обращение в поддержку. В Mailpit должно появиться письмо «Новое обращение в поддержку». Для приветственных писем при регистрации требуется издатель события `ACCOUNT_CREATED`.

## Проверка с настоящим user-service

Из корня проекта запустите Keycloak, user-service, Kafka, очередь и Mailpit.

```powershell
docker compose -f user-service/docker-compose.int.yaml -f user-service/docker-compose.notifications.yaml up --build -d
```

Файлы используют локальные порты 8081 для gRPC, 8083 для метрик уведомлений и 8025 для Mailpit. Если уже запущен отдельный демостенд SMTP, остановите его через `docker compose down` перед запуском интеграционного стенда.

Дождитесь запуска user-service. С зарегистрированным в PATH `grpcurl` создайте тестового покупателя прямо через gRPC.

```powershell
$suffix = [guid]::NewGuid().ToString('N').Substring(0, 8)
$account = @{
    username = "maildemo$suffix"
    email = "maildemo$suffix@example.test"
    password = 'DemoPassword-42!'
    roles = @('USER_ROLE_CLIENT')
} | ConvertTo-Json -Compress
$account | grpcurl -plaintext -import-path user-service/api/src/main/proto -proto user-service.proto -d '@' localhost:8081 UserService/CreateUser
```

В [Mailpit](http://localhost:8025) появится письмо **«Добро пожаловать в Pokubuy»**. Тот же сценарий запускают существующие маршруты gateway `POST /users/clients` и `POST /users/sellers`, если gateway подключён к user-service этого стенда. Для остановки стенда выполните `docker compose -f user-service/docker-compose.int.yaml -f user-service/docker-compose.notifications.yaml down`.

Для отдельного развёртывания user-service включите `NOTIFICATIONS_PUBLISH_ACCOUNT_CREATED=true` и передайте обеим службам одинаковые `KAFKA_BOOTSTRAP_SERVERS` и `NOTIFICATION_KAFKA_TOPIC`. Kafka принимает событие после создания аккаунта и назначения ролей. Постоянный сбой публикации фиксируется в журнале user-service, регистрация при этом завершается. За одноразовые ссылки отвечает сервис аккаунтов. Текущая регистрация в Keycloak сразу помечает email подтверждённым, поэтому её событие запускает приветственное письмо.

## Мониторинг SMTP в Grafana

Обе команды запуска из этого README поднимают Prometheus и Grafana. Остановите один стенд перед запуском другого, поскольку они используют общие локальные порты.

1. Откройте [дашборд SMTP-уведомлений](http://localhost:3000/d/pokubuy-notifications). Для первого входа используйте `admin` и `pokubuy-local`. Для новой установки пароль можно задать переменной `GRAFANA_ADMIN_PASSWORD`.
2. Отправьте событие через `POST /mock/events` в отдельном стенде или зарегистрируйте покупателя в интеграционном. Подождите несколько обновлений дашборда. Для проверки дублей в отдельном стенде повторите запрос с тем же `eventId`.
3. Проверьте очередь, её возраст, приём писем релеем по типам событий, задержку p95, повторы, отказы SMTP и асинхронные bounce. Если нужно проверить сбор, откройте [Targets в Prometheus](http://localhost:9091/targets). Цель `notifications` должна быть `UP`.

Prometheus опрашивает `/actuator/prometheus` каждые 5 секунд и хранит историю 7 дней. График целевого времени показывает долю писем, принятых релеем за 60 секунд для подтверждения и за 300 секунд для остальных писем. Для оценки доставки в почтовый ящик нужны данные SMTP-провайдера.

## Контракт события

Рабочий профиль читает JSON из топика `notifications.email.v1`. Тот же JSON принимает `POST /mock/events` в локальном профиле.

| Поле | Правило |
| --- | --- |
| `eventId` | UUID, уникальный для каждого письма. При повторной публикации сохраняйте UUID. Для нескольких получателей публикуйте отдельные события. |
| `type` | Один из типов ниже. |
| `recipient` | Один email получателя. Роли и настройки уведомлений учитывает издатель события. |
| `reference` | Номер заказа, обращения, операции или услуги. Обязателен для событий этих категорий. |
| `status` | Обязателен для `ORDER_STATUS_CHANGED`, `SUPPORT_STATUS_CHANGED` и `LISTING_MODERATED`. |
| `actionUrl` | Обязателен для `ACCOUNT_REGISTERED` и `PASSWORD_RESET`. Допускается HTTPS-ссылка на настроенный хост аккаунтов. Сервис аккаунтов выдаёт и погашает одноразовый токен. Срок подтверждения email составляет 24 часа. |
| `details` | Необязательное краткое пояснение для получателя. |

| Источник | Типы |
| --- | --- |
| Аккаунты | `ACCOUNT_CREATED`, `ACCOUNT_REGISTERED`, `ACCOUNT_CONFIRMED`, `PASSWORD_RESET` |
| Заказы и чат | `ORDER_PAID`, `ORDER_MESSAGE`, `ORDER_FULFILLED`, `ORDER_CONFIRMED`, `ORDER_CANCELLED`, `ORDER_DISPUTED`, `ORDER_REFUNDED`, `ORDER_STATUS_CHANGED` |
| Поддержка | `SUPPORT_MESSAGE`, `SUPPORT_STATUS_CHANGED` |
| Финансы | `WALLET_CREDITED`, `WALLET_WITHDRAWN`, `WALLET_REFUNDED` |
| Модерация | `LISTING_MODERATED` |

Для остальных переходов заказа, включая частичный возврат, используйте `ORDER_STATUS_CHANGED` с новым статусом. Для одного перехода издатель выбирает специализированное событие или общее. При поступлении сообщения в чате или поддержке издатель создаёт событие для каждого получателя.

## Повторы и bounce

- При временном отказе SMTP или сбое связи выполняется до пяти повторов через 1, 2, 4, 8 и 16 секунд. После исчерпания попыток состояние меняется на `FAILED`. Окончательный отказ SMTP с кодом 5xx завершает задание сразу.
- В очередь сохраняется зашифрованное содержимое письма (AES-256-GCM). После завершения сохраняются UUID, состояние, счётчик и время работы. При падении обработчика его задание возвращается в обработку после истечения 90-секундной аренды. Если релей принял письмо перед разрывом соединения или остановкой обработчика, возможна повторная отправка с тем же `Message-ID`.
- Для окончательных возвратов после приёма письма SMTP-провайдер или адаптер DSN вызывает `POST /internal/smtp/bounces` с заголовком `Authorization: Bearer <SMTP_BOUNCE_TOKEN>`. Тело содержит исходный `Message-ID` вместе с угловыми скобками и код SMTP 5xx. Повторный вызов возвращает 204.

```json
{
  "messageId": "<7e30c3d2-1547-4590-ad5b-5eaf2e7827a5@pokubuy.test>",
  "smtpCode": 550
}
```

## Настройка рабочего окружения

- Передайте `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`. Для PostgreSQL используйте `sslmode=verify-full` с доверенным сертификатом. Flyway применит миграцию очереди при старте.
- Передайте `KAFKA_BOOTSTRAP_SERVERS` и при необходимости `NOTIFICATION_KAFKA_TOPIC`. Создайте основной топик и топик с суффиксом `.DLT` для некорректных событий. Настройте TLS и права чтения основного и записи в DLT. Ограничьте доступ к обоим топикам и срок хранения, поскольку события содержат адреса и могут содержать одноразовые ссылки.
- Передайте `SMTP_HOST`, `SMTP_PORT` (по умолчанию 587), `SMTP_USER`, `SMTP_PASSWORD`, `SMTP_FROM`. При необходимости укажите `SMTP_ENVELOPE_FROM` для возвратов. SMTP использует обязательный STARTTLS с TLS 1.2 или 1.3 и проверкой сертификата.
- Настройте SPF в DNS домена обратного адреса, подпись DKIM у релея и DMARC для домена заголовка From с выравниванием SPF или DKIM. Направьте окончательные возвраты релея в обработчик bounce через HTTPS.
- Передайте `NOTIFICATION_ACCOUNT_HOST`, секрет `NOTIFICATION_ENCRYPTION_KEY` (32 случайных байта в Base64) и `SMTP_BOUNCE_TOKEN` (случайный секрет длиной от 32 символов). Одно и то же значение ключа шифрования нужно всем экземплярам, которые обрабатывают общую очередь.

Метрики и healthcheck доступны на порту 8081. Гистограмма `notifications_smtp_acceptance_seconds` измеряет время от записи в очередь до приёма релеем с порогами 60 и 300 секунд. Цели доставки 99% за 1 минуту для подтверждения и 99% за 5 минут для остальных писем проверяются по данным о доставке выбранного провайдера.

## Проверка

```powershell
mvn verify
```

SMTP-тесты используют локальный тестовый сервер. Чтобы также прогнать сценарии с очередью, укажите JDBC URL отдельной тестовой базы PostgreSQL в `NOTIFICATIONS_TEST_DATABASE_URL`, а при необходимости укажите `NOTIFICATIONS_TEST_DATABASE_USER` и `NOTIFICATIONS_TEST_DATABASE_PASSWORD`. По умолчанию тестовый пользователь — `postgres`, пароль пустой. Интеграционные тесты проверяют запись события, повторы, обработку bounce и отказ при неподходящем домене ссылки.

Этот же набор проверяет приём письма через внутренний SMTP с аутентификацией и повторную передачу записи outbox. Для сквозного теста запустите общий стенд и дождитесь завершения миграций Keycloak. Затем выполните из папки `smtp-service`:

```powershell
$env:NOTIFICATIONS_TEST_GATEWAY_URL = 'http://127.0.0.1:8080'
mvn -Dtest=GatewaySmtpIntegrationTest verify
```

Тест создаёт покупателя и обращение через gateway, находит письмо в Mailpit и по его `Message-ID` проверяет, что оно прошло через очередь SMTP-сервиса. Для нестандартного адреса Mailpit задайте `NOTIFICATIONS_TEST_MAILPIT_URL`.
