# ExpertDataCode

[English](README.md)

Редактор датапаков и ресурс-паков внутри Minecraft. Встроенный Workbench на базе Code-OSS открывается по `F8`, проверяет код команд через Minecraft и позволяет применять паки и редактировать общие файлы с другими игроками.

## Совместимость

| Компонент | Версия |
|---|---|
| Minecraft Java Edition | **1.21.11** |
| Java | **21** |
| Fabric Loader | От 0.18.6. Тестовая версия 0.20.1 |
| Fabric API | От 0.141.6 для 1.21.11 |
| MCEF Modern | [0.3.3 для 1.21.11](https://modrinth.com/mod/mcef-modern/version/NfheQM6w), только на клиенте |
| Платформы редактора | Windows и Linux x86-64. Для установки компонентов нужен `tar` |

## Установка

1. В папку `mods` клиента положи `ExpertDataCode-1.2.0.jar`, Fabric API и MCEF Modern. Для выделенного Fabric-сервера возьми `ExpertDataCode-1.2.0-server.jar` и Fabric API.
2. Запусти Minecraft и нажми **F8**. Если компонентов ещё нет, подтверди загрузку Workbench и Chromium. Установщик показывает прогресс по файлам и общий объём.
3. Пройди или пропусти **Первое знакомство**. Обучение открывается один раз на профиль, в том числе при обновлении с 1.1.0. Его можно снова вызвать через **Explorer → Minecraft Collaboration** или `F1 → ExpertDataCode: Getting Started`.

На Windows общий кэш хранится в `%LOCALAPPDATA%/ExpertDataCode/runtime`. На Linux используется `$XDG_DATA_HOME/ExpertDataCode/runtime` либо `~/.local/share/ExpertDataCode/runtime`. Настройки и расширения Workbench хранятся в отдельных профилях рядом с кэшем.

## Первый датапак

В одиночном мире нажми **F8**, открой **F1 → ExpertDataCode: Create Pack** и выбери **Current world · datapacks**. Открой сгенерированный `hello.mcfunction`, измени команду `say`, сохрани файл и нажми **Ctrl+Alt+R**. Для пака с ID `demo` результат можно проверить командой `/function demo:hello` при наличии игровых прав.

Для совместной работы открой **Explorer → Minecraft Collaboration → Add developer**, выдай нужные права и откройте общий файл через **Open shared packs**.

## Документация

- [Работа с паками, расширениями и правами](docs/user-guide.ru.md)
- [Архитектура и границы доступа](docs/architecture.ru.md)
- [Сборка, проверки и релизные файлы](docs/development.ru.md)
- [История версий](CHANGELOG.ru.md)
- [Сторонние компоненты и лицензии](docs/third-party.ru.md)

## Лицензия

Оригинальные JAR можно использовать коммерчески и распространять без изменений, в том числе в модпаках. Изменения кода и JAR требуют предварительного письменного разрешения ExpertXDA. [Условия лицензии](LICENSE.ru.md)
