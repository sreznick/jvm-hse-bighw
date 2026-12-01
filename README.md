# Большая домашняя работа по Kotlin

[Постановка задачи](kotlin-big-homework.md) — потоковый анализатор логов.

В репозитории один Gradle build с двумя подпроектами:

- [`homework`](homework/README.md) — каркас для студенческой реализации. DSL, чтение источников, анализаторы и отчёты
  предстоит реализовать самостоятельно.
- [`log-server`](log-server/README.md) — готовый локальный HTTP-сервер логов. Его код входит в выдаваемые материалы;
  реализация HTTP-клиента остаётся частью домашней работы.

## Требования

Установленный JDK 21. Gradle 8.14.1 запускается через Wrapper, отдельно устанавливать Gradle не нужно.
Kotlin 2.2.20, kotlinx.coroutines 1.10.2, kotlinx.serialization JSON 1.9.0. Скачивание JDK не настроено.
При первом запуске нужен доступ к репозиториям зависимостей. Затем можно использовать `--offline`.
В IntelliJ IDEA откроем корневой `settings.gradle.kts` как Gradle-проект.

## Сборка

Все команды ниже выполняются из корня репозитория. В Windows используем `gradlew.bat` вместо `./gradlew`.

```bash
./gradlew build
./gradlew :homework:run
./gradlew :log-server:test
```

Сборка проверяет готовый сервер. В каркасе пока нет реализации и тестов анализатора.
Зависимости для JUnit 5 и kotlinx-coroutines-test уже подключены в `homework`.
Подпроекты не зависят друг от друга; HTTP-клиент не использует классы сервера.

## Локальный пример

В первом терминале:

```bash
./gradlew :log-server:run
```

Во втором:

```bash
curl 'http://127.0.0.1:8080/logs'
curl --get --data-urlencode 'cursor=страница 1 /+?=&' 'http://127.0.0.1:8080/logs'
```

Курсор для следующего запроса берём из `nextCursor` ответа, не вычисляем самостоятельно.
Специальные символы в курсоре намеренны: они проверяют корректное кодирование query-параметра.
При `done=true` источник завершён. Ctrl+C останавливает сервер.

В `homework/examples/application.ndjson` есть отдельный файловый источник для совместного примера с HTTP.
Каркас `homework:run` пока только выводит подсказку: подключения к серверу и обработки логов в нём нет.

## Другие сценарии

```bash
./gradlew :log-server:run --args='--scenario empty'
./gradlew :log-server:run --args='--scenario retry --failure-status 429 --failures 2'
./gradlew :log-server:run --args='--scenario slow --delay-ms 2000'
./gradlew :log-server:run --args='--scenario endless'
./gradlew :log-server:run --args='--input homework/examples/application.ndjson --page-size 1 --port 8081'
./gradlew :log-server:run --args='--help'
```

Сценарии запускаются по отдельности. Полный протокол, сценарии ошибок и правила сброса состояния описаны
в [README сервера](log-server/README.md).
