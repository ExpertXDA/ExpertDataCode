# Разработка и подготовка релиза

[Быстрый старт](../README.ru.md) · [English](development.md)

Для сборки нужны JDK 21 и Git. Для проверки JavaScript нужен Node.js 24. Скрипт упаковки использует Python 3.10 или новее. Gradle Wrapper закреплён на 9.2.1. Его дистрибутив проверяется по SHA-256.

## Сборка и проверки

На Linux запускай `./gradlew`. На Windows используй `gradlew.bat`.

```sh
./gradlew build
node --test ide/collaboration.test.cjs
```

`build` собирает клиентский и серверный JAR в `build/libs` и запускает `workspaceSmoke`. Этот сценарий проверяет права доступа, слияние правок, повторное подключение, конфликты бинарных файлов, границы ZIP и откат. VSIX расширения собирается в `build/ide` и включается в клиентский JAR.

### Интеграционная проверка в Minecraft

```powershell
.\gradlew.bat smokeClient -PtwoPlayers -PprofileImport
.\gradlew.bat smokeClient -PtitleFirst -Ptour -PsmokeDirectory=run-smoke-tour
.\gradlew.bat smokeClient -PcoldRuntime
```

Тест запускает отдельный клиент Fabric. Кадры пишет Minecraft в `screenshots` внутри тестового каталога. `-PtwoPlayers` подключает второй клиент для проверки запросов, выдачи прав и совместного редактирования. `-PprofileImport` проверяет импорт и выполнение локального расширения. `-PtitleFirst -Ptour` проверяет первое открытие обучения, пропуск и повторный вызов. Ему нужен профиль, в котором обучение ещё не открывалось. `-PcoldRuntime` проверяет подтверждение, загрузку и повторное использование компонентов в отдельном пустом тестовом каталоге.

`tools/prepare-windows-runtime.ps1` подготавливает проверенные компоненты для тестового каталога Windows. `runProductionServer` запускает выделенный Fabric-сервер из серверного JAR в `run-server`.

## Комплект релиза

На чистом checkout выполни сборку и тесты, затем запусти упаковку из корня:

```sh
python tools/package-release.py
```

В `dist/1.2.0-<коммит>` появятся клиентский JAR, серверный JAR, архив исходников, `SHA256SUMS` и идентификатор коммита. Упаковщик сверяет ZIP, версии и метаданные Fabric, включая MCEF на клиенте и VSIX. Готовые комплекты хранятся отдельно для каждого коммита.

Перед публикацией сверь [историю версий](../CHANGELOG.ru.md), [требования установки](../README.ru.md#установка) и [лицензии](third-party.ru.md). При распространении JAR приложи файл [LICENSE](../LICENSE) или ссылку на него по условиям [лицензии проекта](../LICENSE.ru.md).
