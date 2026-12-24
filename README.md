# Zapret Control для Android

Отдельный проект для Android 7.0+ на ARM64. Интерфейс основан на пиксельном рабочем столе Zapret Control для Windows. Пакет `io.github.invayt61.zapretcontrol` устанавливается рядом с Zapret Direct.

## Контрольная сборка

В теге `prototype-1.0.0` сохранён работающий прототип на основе Zapret Direct 1.2.0 (коммит `2bc8652`), ByeDPI и hev-socks5-tunnel. Компонент TG WS Proxy для Telegram подключается отдельно и при сетевых испытаниях был выключен. Для запуска используется системное подтверждение VPN. Приложение выполняет локальную обработку, внешний IP остаётся прежним.

Исходники нативных библиотек входят в дерево проекта. Повторно скачивать модули Git для сборки не требуется. Лицензии приведены в [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) и каталогах библиотек. У шрифта Pixelify Sans есть [отдельная лицензия](app/src/main/assets/PixelifySans-OFL.txt).

## Сборка

Нужны JDK 17, Android SDK 34, Build Tools 34.0.0, NDK 28.1.13356709 и Gradle 8.7. Для этой рабочей станции есть команда `powershell -NoProfile -File .\build-local.ps1`. При использовании другого SDK задайте ANDROID_HOME и JAVA_HOME. Укажите путь к NDK без пробелов. Стандартная команда сборки — `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest`.

Локальный APK помещается в `dist`. Это тестовая подпись. Перед публикацией нужна отдельная подпись релиза. Сборка и результаты испытаний не публиковались.

[Результаты испытаний на Samsung](DEVICE_TESTS.md)
