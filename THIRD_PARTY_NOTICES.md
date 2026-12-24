# Уведомления о сторонних проектах

Zapret Control является неофициальным графическим интерфейсом. Перечисленные ниже проекты принадлежат их авторам. Упоминание не означает поддержку или одобрение со стороны авторов.

## zapret-discord-youtube

- Репозиторий: https://github.com/Flowseal/zapret-discord-youtube
- Автор производной сборки: Flowseal
- Лицензия: MIT
- Copyright (c) 2024–2026 Flowseal
- Файлы ядра и стратегий в `Windows/engine` взяты из [релиза 2.0.0](https://github.com/Flowseal/zapret-discord-youtube/releases/tag/2.0.0). SHA-256 исходного ZIP — `d684dd566ff286a4c4fc5615e06455058859f01e98142e2853468a9509ac3d70`.
- Полное уведомление сохранено в `Windows/engine/LICENSE.txt` и включается в собранный пакет.

## zapret2 и zapret

В поставку 2.0.0 входит [zapret2](https://github.com/bol-van/zapret2) от bol-van. Интерфейс также совместим с предыдущим ядром zapret.

- Репозиторий: https://github.com/bol-van/zapret
- Автор исходного проекта: bol-van
- Лицензия: MIT
- Copyright (c) 2016–2026 bol-van
- Используется через двоичные файлы в составе `zapret-discord-youtube`.

## WinDivert

- Репозиторий: https://github.com/basil00/WinDivert
- Лицензия на выбор: LGPLv3 или GPLv2.
- Немодифицированные двоичные файлы входят в состав ядра zapret.
- Исходный код и условия лицензий доступны в репозитории проекта. Соответствующее уведомление также сохранено в `Windows/engine/LICENSE.txt`.

## TG WS Proxy

- Репозиторий: https://github.com/Flowseal/tg-ws-proxy
- Автор: Flowseal
- Лицензия: MIT
- Copyright (c) 2026 Flowseal
- Полный текст лицензии: https://github.com/Flowseal/tg-ws-proxy/blob/main/LICENSE
- Zapret Control использует официальный CLI-движок `proxy.tg_ws_proxy` из исходного кода проекта. Отдельный entrypoint в `integration/TgWsProxyHeadless.py` удаляет только GUI/tray-оболочку и не изменяет алгоритмы прокси.
- Двоичный файл собирается в GitHub Actions из конкретного официального релиза Flowseal. Ссылка на использованный релиз указывается в описании каждой сборки движка.

## Telegram

Telegram Desktop и название Telegram принадлежат соответствующим правообладателям. Zapret Control не является продуктом Telegram и не связан с его разработчиками.

## Pixelify Sans

Copyright 2021 The Pixelify Sans Project Authors. Шрифт распространяется на условиях SIL Open Font License 1.1. [Исходный проект](https://github.com/googlefonts/Pixelify-Sans) и [лицензия](Windows/Assets/PixelifySans-OFL.txt). Копия лицензии включена в архив приложения.
