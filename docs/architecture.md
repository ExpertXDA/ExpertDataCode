# Архитектура ExpertDataCode

## Выбор компонентов

| Компонент | Решение |
|---|---|
| Minecraft | 1.21.11, Java 21, Fabric API. Форматы паков 94.1 и 75.0 по спецификации Mojang. [Minecraft 1.21.11](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21-11) |
| Workbench и Extension Host | VSCodium 1.143.17232 `reh-web`. Это Code-OSS Workbench с Node Extension Host, профилем и Open VSX. Нативные релизы доступны для Windows/Linux. [Web Host](https://github.com/VSCodium/vscodium/blob/master/docs/others.md) · [Релиз](https://github.com/VSCodium/vscodium/releases/tag/1.143.17232) |
| OpenVSCode Server и Monaco | OpenVSCode Server предоставляет полноценный Workbench. Для Windows выбран нативный Web Host VSCodium. Monaco встроен в Workbench и использует его систему редакторов, команд и расширений. [OpenVSCode Server](https://github.com/gitpod-io/openvscode-server) · [Monaco](https://github.com/microsoft/monaco-editor) |
| Chromium | MCEF Modern 0.3.3 с JCEF 146.0.10. Кадр браузера отрисовывается GPU-текстурой. MCEF распространяется отдельно по LGPL-2.1-only. [MCEF Modern для Fabric 1.21.11](https://modrinth.com/mod/mcef-modern/version/NfheQM6w) |
| Расширения | Open VSX и установка VSIX через Workbench. Node-хост работает на машине игрока. [Настройка Open VSX в VSCodium](https://github.com/VSCodium/vscodium/blob/master/docs/extensions.md) |
| Spyglass | Опциональный Language Server для локальных паков. Версия 4.15.3 установилась из Open VSX в изолированный профиль VSCodium вместе с зависимостью `minecraftcommands.syntax-mcfunction`. [Spyglass](https://github.com/SpyglassMC/Spyglass) · [Пакет в Open VSX](https://open-vsx.org/extension/SPGoding/datapack-language-server) |
| Синхронизация | Выбрано преобразование операций на сервере с ревизиями UTF-16. Minecraft-сервер хранит исходный текст, авторитетно применяет операции и сохраняет файл. Это позволяет поставить один Java JAR без отдельного Node-процесса на сервере. Yjs рассматривался как CRDT для полноценного offline merge. [Устройство обновлений Yjs](https://docs.yjs.dev/api/document-updates) |
| Отладчик | DAP — транспорт для отладчика. Нужен Minecraft-адаптер с представлением стека функций, безопасными точками приостановки, остановкой на границе игрового потока и тестами `execute`, `return`, `schedule`, макросов и рекурсивных функций. Существующий `mcfunction-debugger` использует инструментацию пака и требует отдельной проверки на этой версии. [DAP](https://microsoft.github.io/debug-adapter-protocol/) · [mcfunction-debugger](https://github.com/vanilla-technologies/mcfunction-debugger) |

Workbench и его лицензии загружаются из дистрибутива VSCodium. JCEF загружается из Maven Central. Для обеих загрузок закреплены версия, размер и SHA-256 по каждой платформе. Общий кэш разделяется по версиям компонентов и платформе. На время установки используется файловая блокировка. MCEF Modern ставится отдельным модом на стороне клиента.

## Границы процессов

1. Minecraft-клиент лениво создаёт сессию Chromium и Web Host на `127.0.0.1`. Workbench запускает Node Extension Host с отдельным профилем. Профиль хранится за пределами каталога лаунчера, чтобы Code-OSS загружал встроенное расширение также при открытии всей сборки в Restricted Mode. Chromium получает доступ к буферу обмена для локального origin Workbench. Просмотрщик файлов использует штатный webview и его service worker. Подключение к Minecraft-серверу само по себе расширений не устанавливает.
2. Встроенное расширение общается с локальным мостом по loopback HTTP. Мост проверяет токен и выполняет превью локальных ресурсов либо пересылает операцию по Fabric PLAY-каналу.
3. Сервер узнаёт UUID из сетевой сессии Minecraft и проверяет право для операции. Рабочая область содержит только паки, цепочки симлинков блокируются. Виртуальная папка Workbench не отображает файловую систему сервера.
4. Текстовая операция содержит эпоху документа, ревизию, смещение и удаляемый диапазон. Сервер сохраняет до 128 операций для объединения изменений во время короткого разрыва. Бинарные изменения используют ожидаемый SHA-256 и выдачу конфликтов.
5. Публикация отделена от черновика. Новый пак копируется и проверяется, старый перемещается во временную резервную папку. После reload снимок закрепляется как предыдущая версия. При ошибке прежний пак возвращается на место.
6. В одиночной игре владелец может редактировать файлы прямо в `datapacks` мира. При открытии IDE сохраняются исходные версии подключённых папок. Применение валидирует текущие файлы, сохраняет предыдущую успешную версию и при ошибке оставляет отклонённую папку в `world-pack-history`. Запросы к этому режиму разрешены только владельцу встроенного сервера. Выделенный сервер и приглашённые игроки работают с общей рабочей областью по ACL.
