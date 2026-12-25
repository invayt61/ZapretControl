# Third-party notices

## Android 1.1.0-alpha08

* The independent Telegram service uses the MTProto transport code from [ihtfw/tg-ws-proxy-android, commit 9603b85](https://github.com/ihtfw/tg-ws-proxy-android/tree/9603b85b3dcc3c6aa91947e12b9764beb7c1219d). Copyright (c) 2026 Vadim, [MIT license](app/src/main/assets/tg-ws-proxy-MIT.txt). The included Kotlin files are Constants, Crypto, MtProto, MsgSplitter and related unit tests. Unused utilities were removed, a size limit was added to the splitter and the original tests were extended. The Android service, connection management and proxy interface are local integrations.
* The optional cellular relay list is a fixed snapshot from [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy/blob/22e3bb111c68856f873bd1514be59afadc07e605/.github/cfproxy-domains.txt), copyright (c) 2026 Flowseal, [MIT license](app/src/main/assets/tg-ws-proxy-upstream-MIT.txt). Both direct and cellular WebSocket transports use OkHttp and Okio, listed below.

## Android 1.1.0-alpha06

* [OkHttp 4.12.0](https://github.com/square/okhttp/tree/parent-4.12.0) and [Okio 3.6.0](https://github.com/square/okio/tree/3.6.0), Square, Inc., [Apache License 2.0](app/src/main/assets/Apache-2.0.txt). Used by the optional direct Telegram WebSocket transport.

## Android 1.1.0-alpha01

* The Android VPN service, quick settings integration and notification utilities were adapted from the local Zapret Direct 1.2.0 tree (revision `2bc8652`), based on ByeDPIAndroid. This application is distributed under [GPLv3](LICENSE).
* [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) supplies the TUN and SOCKS transport. Its sources, Android changes and [license](app/src/main/jni/hev-socks5-tunnel/License) are included. See also the [SOCKS core](app/src/main/jni/hev-socks5-tunnel/src/core/License), [hev-task-system](app/src/main/jni/hev-socks5-tunnel/third-part/hev-task-system/License), [lwIP](app/src/main/jni/hev-socks5-tunnel/third-part/lwip/License) and [YAML](app/src/main/jni/hev-socks5-tunnel/third-part/yaml/License) licenses.
* AndroidX and Material Components are licensed under Apache-2.0.
* Pixelify Sans is distributed under the [SIL Open Font License](app/src/main/assets/PixelifySans-OFL.txt).

## Earlier prototype only

The following notices refer to the [archived prototype](https://github.com/invayt61/ZapretControl/tree/ed5e9d9c667d67244111ff7934535e65fb6aae10). The current Android app omits ByeDPI and its payloads. Its separate Telegram service uses the transport code credited in the alpha08 section above.

### ByeDPI

Source: https://github.com/hufrea/byedpi

MIT License

Copyright (c) 2024 hufrea

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

### TG WS Proxy Android

Source: https://github.com/ihtfw/tg-ws-proxy-android

MIT License

Copyright (c) 2026 Vadim

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

### Fake TLS and QUIC payloads

Sources:
- https://github.com/Flowseal/zapret-discord-youtube
- https://github.com/Flowseal/zapret-discord-youtube/blob/main/bin/tls_clienthello_www_google_com.bin
- https://github.com/Flowseal/zapret-discord-youtube/blob/main/bin/quic_initial_www_google_com.bin

MIT License

Copyright (c) 2016-2026 bol-van
Copyright (c) 2024-2026 Flowseal

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

### Other components

- hev-socks5-tunnel and its submodules retain their original licenses: https://github.com/heiher/hev-socks5-tunnel
- OkHttp is licensed under Apache-2.0: https://github.com/square/okhttp
- AndroidX and Material Components are licensed under Apache-2.0.
