# Сторонние компоненты

[Быстрый старт](../README.ru.md) · [English](third-party.md)

Собственный код ExpertDataCode регулируется [лицензией проекта](../LICENSE.ru.md). У перечисленных ниже компонентов действуют их собственные лицензии.

| Компонент | Как используется | Источник лицензии или условий |
|---|---|---|
| Gradle Wrapper 9.9.4 | Скрипты и JAR входят в исходный архив. Gradle скачивает Wrapper при сборке | [Apache-2.0, копия из Wrapper JAR](../gradle/wrapper/LICENSE.txt) |
| Fabric Loader и Fabric API | Зависимости сборки и запуска. Устанавливаются отдельно от ExpertDataCode | [Fabric Loader](https://github.com/FabricMC/fabric-loader/blob/master/LICENSE), [Fabric API](https://github.com/FabricMC/fabric/blob/1.21.11/LICENSE) |
| Minecraft Java Edition 1.21–26.4 | Целевая платформа. Игра и игровые ресурсы устанавливаются отдельно | [Minecraft EULA](https://www.minecraft.net/en-us/eula), [Правила использования Minecraft](https://www.minecraft.net/en-us/usage-guidelines) |
| VSCodium Web Host 1.143.17232 | Скачивается клиентом после подтверждения. Дистрибутив содержит собственные уведомления | [Лицензия VSCodium](https://github.com/VSCodium/vscodium/blob/1.143.17232/LICENSE) |
| MCEF Modern 0.3.3 и 0.3.4 | Отдельная клиентская зависимость для версий из README | [Страница версии](https://modrinth.com/mod/mcef-modern/version/NfheQM6w) |
| JCEF 146.0.10 | Клиент скачивает нативные файлы с Maven Central после подтверждения. Лицензии поставляются в скачанном архиве | [JCEF Maven](https://github.com/jcefmaven/jcefmaven) |

В клиентский JAR упаковано расширение ExpertDataCode. Сборки без MCEF Modern включают Java-библиотеки JCEF. Workbench и нативные файлы Chromium скачиваются после подтверждения. Расширения пользователя устанавливаются в локальный профиль и распространяются на условиях своих авторов.
