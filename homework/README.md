# Каркас анализатора логов

Реализацию пишем в `src/main/kotlin/ru/hse/logs`, тесты — в `src/test/kotlin/ru/hse/logs`.
Точка входа — `Main.kt`. Она компилируется и выводит подсказку; обработка данных не реализована.

Требования к DSL и поведению программы заданы в [постановке](../kotlin-big-homework.md).
Каркас не навязывает внутреннюю архитектуру: пакеты, модель конфигурации и взаимодействие компонентов выберем сами.

Подключены:

- kotlinx.coroutines для конкурентной обработки;
- kotlinx.serialization JSON для разбора JSON через `Json.parseToJsonElement`;
- kotlin-test/JUnit 5 и kotlinx-coroutines-test для автоматических проверок.

Компиляторный плагин serialization не нужен для работы с JsonElement. Если выберем модели с `@Serializable`,
добавим соответствующий Kotlin-плагин в Gradle.

Из корня репозитория:

```bash
./gradlew :homework:run
./gradlew :homework:test
./gradlew :homework:build
```

В Gradle-задаче run рабочий каталог — корень репозитория; пример файла доступен по пути
`homework/examples/application.ndjson`. При запуске из IDE проверим её рабочий каталог.

До начала реализации `:homework:test` сообщает NO-SOURCE: учебных тестов и готовых решений здесь нет.
Готовый HTTP-сервер запускается отдельной командой `./gradlew :log-server:run`.
