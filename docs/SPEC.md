# Prismy — техническая спецификация

Статус: **M0–M5 приняты (Linux v1.0), M6/M7 реализованы (ожидают проверки)**. Версия: `1.0`. Дата: 2026-12-13.
Платформа: Linux (приоритет Arch Linux, Wayland/KDE, PipeWire), JVM 21, Compose for Desktop.
Приложение: **Prismy**, bundle id `io.prismy.desktop`.

### 1.2 Кроссплатформенные пути (M6)

| ОС | data/config | cache | runtime |
|---|---|---|---|
| Linux | XDG data/config | XDG cache | XDG runtime |
| macOS | `~/Library/Application Support/Prismy` | `~/Library/Caches/Prismy` | `/tmp/prismy-<user>` (короткий UNIX socket) |
| Windows | `%LOCALAPPDATA%\Prismy` / `%APPDATA%\Prismy` | `%LOCALAPPDATA%\Prismy\Cache` | `%TEMP%\Prismy` |

Permissions: POSIX `0600/0700`; Windows owner-only ACL; MPRIS только Linux; mpv IPC —
UNIX socket на Linux/macOS, named pipe на Windows; бинарники ищутся с `.exe`, Homebrew
путями и `bin/` рядом с приложением.

## 1. Продукт

Prismy — десктопный клиент YouTube Music для Linux, повторяющий поведение Android-клиента
Prism (форк Yigder): мгновенный поиск, быстрый старт воспроизведения, Material 3 UI с
динамической палитрой от обложки и **встроенный per-app VPN** по подписке Happ
(`happ://`), работающий без TUN-интерфейса и без root.

### 1.1. Цели v1

1. Импорт `happ://`-ссылки, расшифровка подписки, выбор страны/локации, запуск встроенного
   `xray-core`, весь сетевой трафик приложения — через выбранный прокси.
2. Приложение не занимает системный VPN и не конфликтует с глобально запущенным Happ
   Desktop / системным VPN; остальной трафик ОС не затрагивается.
3. YouTube Music: поиск, подсказки, главная, альбомы/артисты/плейлисты, очередь/радио,
   воспроизведение через `mpv` без блокировок UI.
4. Синхронизированные и karaoke-тексты (LRCLIB + YT Music + локальный `.lrc`).
5. Выбираемая пользователем папка кэша с авто-кэшем (LRU), оффлайн-загрузками
   (pinned), миграцией и устойчивостью к отключённому диску.
6. MPRIS 2 для мультимедиа-клавиш и системных виджетов.
7. Работа в двух режимах: анонимно (текущий каскад InnerTube → NewPipe → yt-dlp) и с
   подключённым аккаунтом Google/YouTube Music (синхронизация лайков/плейлистов/
   рекомендаций с YouTube Music и Prism на Android, обход `LOGIN_REQUIRED` на VPN-нодах).

### 1.2. Вне scope v1

- Windows/macOS, мобильные платформы.
- Собственный TUN/транспорт, root-требующие схемы.
- Полная таблица ключей `crypt5` (36 маркеров) и `key01..key90` — решение пользователя:
  v1 регистрирует только `vdfzfoff` + `key11` (см. §6.2). Остальные маркеры дают
  `ImportError.UnknownMarker`; расширение — обновление keyring-ресурса без изменения кода.
- `crypt`/`crypt2`/`crypt3`/`crypt4` — детектируются, но в v1 возвращают
  `ImportError.UnsupportedCryptVersion` (референсный скрипт их не реализует; см. инвариант
  «только реально работающие форматы»).
- Встроенный браузер/Chromium/JCEF и OAuth-логин: авторизация v1 — только импорт cookies
  от `music.youtube.com` (см. §3.2.1); аккаунт и синхронизация — в scope v1.

### 1.3. Ограничения и допущения

- В системе должны быть установлены `xray` (Xray-core 26.x+) и `mpv` (≥ 0.38).
  `yt-dlp` — опционален.
- Wayland: глобальные hotkeys не используются; MPRIS покрывает мультимедиа-клавиши KDE.
- Сеть приложения всегда идёт через локальный `xray` HTTP-прокси (или напрямую в режиме
  `DIRECT`); исключений нет.

## 2. Терминология

| Термин | Значение |
|---|---|
| Happ | приложение/формат подписки VPN-провайдера |
| `happ://` | ссылка-обёртка: `crypt5`, `crypt..crypt4`, `add` |
| Локация | один exit-профиль подписки (полный Xray JSON или URI) |
| Нормализация | преобразование провайдерского Xray-конфига в конфиг Linux Track B |
| Track B | режим без TUN/root: локальные `socks`/`http` inbound'ы на `127.0.0.1` |
| Автокэш | неявное сохранение проигранного трека, управляется LRU |
| Pinned/оффлайн | явно скачанный трек, LRU не удаляет |
| Cold start | запуск трека без готового stream URL |

## 3. Функциональные требования

### 3.1. VPN (модуль `:core-vpn`)

- **FR-VPN-1** Импорт ссылок форматов: `happ://crypt5/<payload>`, `happ://cryptN/<payload>`
  (N=1..4, только детект в v1), `happ://add/<base64>`, URL-encoded обёртки
  (`https://…happ%3A%2F%2Fcrypt5%2F…`), прямые `https://` подписки, одиночные URI
  (`vless://`, `vmess://`, `trojan://`, `ss://`), Base64/plain списки URI.
- **FR-VPN-2** Гибкий Base64-декодер: удаление всех whitespace, `-`→`+`, `_`→`/`,
  добивка `=` до кратности 4, игнорирование неалфавитных символов (MIME-семантика).
- **FR-VPN-3** Расшифровка `crypt5` реализуется стандартной JCA (`javax.crypto`):
  RSA/ECB/PKCS1Padding + ChaCha20-Poly1305; Python в рантайме не вызывается.
- **FR-VPN-4** Таблица ключей — лениво загружаемый ресурс `happ/keyring.json` (см. §6.2),
  с возможностью override внешним файлом для диагностики.
- **FR-VPN-5** Загрузка подписки: `GET`, `User-Agent: Happ/4.6.0`, `Accept: */*`,
  connect timeout 10 с, read timeout 20 с, 1 retry; разбор заголовков `profile-title`,
  `announce`, `profile-update-interval`, `support-url`, `providerid`,
  `subscription-userinfo`. Транспорт не «прибит» к текущему режиму: запрос сначала идёт
  через текущий маршрут (активный HTTP-прокси Xray, если VPN поднят; `Proxy.NO_PROXY`,
  если режим `DIRECT`), при сетевой ошибке — ровно одна повторная попытка через
  альтернативный маршрут (DIRECT ↔ активный прокси), если он доступен. Логируются только
  `host:port` и код ошибки, не URL и не query.
- **FR-VPN-6** Расшифровка тела: при наличии `encrypt-tag` и `?key=keyNN` — AES-128-GCM
  (см. §6.4). При неудаче — `SubscriptionError.BodyDecryptionFailed`, локальный кэш не
  трогается.
- **FR-VPN-7** Детектор заглушки `DecoyDetected`: результат с фейковыми доменами
  `*.example` или текстом «ОБНОВИТЕ HAPP»/«ОБНОВИТЕ КЛЮЧ» → `ImportError.DecoyDetected`,
  рабочий кэш подписки сохраняется.
- **FR-VPN-8** Нормализация конфига под Linux Track B — §7.
- **FR-VPN-9** `XrayProcessManager`: проверка бинарника и `geoip.dat`/`geosite.dat`,
  `XRAY_LOCATION_ASSET`, запуск/остановка (SIGTERM → таймаут → SIGKILL), временный
  конфиг с правами `0600` и удаление при остановке, проверка готовности портов,
  `Runtime.addShutdownHook`, отсутствие зомби-процессов.
- **FR-VPN-10** Режимы `VpnMode.Direct` (без xray) и `VpnMode.Proxied(locationId)`.
- **FR-VPN-11** Переключение локации: остановка → новый конфиг → старт → обновление
  прокси в OkHttp (`connectionPool.evictAll()`) и в локальном stream-сервере → инвалидация
  кэша stream URL.
- **FR-VPN-12** Параллельный пинг локаций на `Dispatchers.IO`, таймаут и лимит
  одновременных запусков; результат: `LocationPing(locationId, latencyMs, reachable)`.

### 3.2. Музыка (модуль `:core-music`)

- **FR-MUS-1** Прямой InnerTube API: `search` (фильтры ALL/SONGS/ALBUMS/ARTISTS/PLAYLISTS),
  `music/get_search_suggestions`, `browse` (главная/quick picks/артист/альбом/плейлист),
  `next` (очередь/авторадио).
- **FR-MUS-2** Единый `OkHttpClient`: HTTP/2, keep-alive pool, `Proxy.Type.HTTP` на
  `127.0.0.1:<httpPort>` через динамический `ProxySelector`; `Proxy.Type.SOCKS` запрещён.
- **FR-MUS-3** Каскадный `StreamResolver`:
  1. InnerTube `player` через мобильные клиенты `ANDROID_VR` → `ANDROID_MUSIC` → `IOS`
     (прямые URL без JS-дешифровки, приоритет `audio/webm` Opus 128–160 kbps, иначе AAC);
  2. `NewPipeExtractor` с проксируемым `OkHttpDownloader` (обход `signatureCipher`/`n`);
  3. опциональный внешний `yt-dlp` (если установлен и включён).
- **FR-MUS-4** Кэш stream URL по `videoId` до `expire − 5 мин`; инвалидация при смене
  прокси и при 403.
- **FR-MUS-5** Префетч: при 70 % текущего трека или за 20 с до конца резолвится URL
  следующего; при включённом автокэше — предзагрузка файла.
- **FR-MUS-6** Устойчивость к anti-bot: опциональный импорт `cookies.txt`/`Cookie` (см.
  §3.2.1); при `LOGIN_REQUIRED` в анонимном режиме — fallback по каскаду и понятная ошибка,
  без вечного ретрая; в авторизованном — запросы идут с `SAPISIDHASH` + cookies.
- **FR-MUS-7** InnerTube `WEB_REMIX` (`music.youtube.com`) всегда отправляет браузерный
  `User-Agent`, `Origin: https://music.youtube.com`, `X-YouTube-Client-Name: 67`,
  `X-YouTube-Client-Version` (из ytcfg/`sw.js_data`, кэшируется) и `visitorData`
  (получается из `music.youtube.com/sw.js_data` или главной и кэшируется). В
  `context.client` передаются настраиваемые `gl` (по умолчанию `US`) и `hl` (по умолчанию
  `ru` или `en`); приоритет — за настройкой пользователя/локации.
- **FR-MUS-8 (критично)** На VPN-нодах Google может привязывать IP к `RU` и отдавать для
  `music.youtube.com` пустой результат, 403 или региональную заглушку, хотя
  `www.youtube.com` с того же IP работает. `MusicApi` (поиск, подсказки, треки) при таком
  ответе автоматически переключается на `NewPipeExtractor` (YouTube Music / YouTube
  search); `StreamResolver` сохраняет полный каскад
  `ANDROID_VR → ANDROID_MUSIC → IOS → NewPipeExtractor → yt-dlp(opt)`. Причина отказа
  каждого шага логируется безопасно (`host:port`/класс ошибки, без URL и секретов).
  Если player-запросы всех мобильных клиентов отдают `LOGIN_REQUIRED` (антибот Google на
  VPN-датацентровых IP), метаданные трека всё равно доступны через oEmbed, а
  воспроизведение обеспечивает опциональный `yt-dlp`, если он установлен; иначе трек
  помечается как недоступный для воспроизведения (без бесконечных ретраев).
- **FR-MUS-9** Единый сетевой стек: `NewPipeExtractor` (кастомный `Downloader`), `LRCLIB`,
  `oEmbed` и InnerTube обязаны ходить строго через тот же единственный проксируемый
  `OkHttpClient` (`Proxy.Type.HTTP`), без отдельных клиентов в обход прокси. Внешний
  `yt-dlp` получает тот же HTTP-прокси параметром `--proxy`.
- **FR-MUS-10** `StreamUrlCache`/`TrackPrefetcher` — по FR-MUS-4/5; префетч не блокирует
  текущее воспроизведение.
- **FR-MUS-11 (M2 scope)** Полный парсинг `browse` для альбомов/артистов/плейлистов и
  `next`/радио реализован best-effort; живой приёмочный срез M2 — `search`, `lyrics`,
  `play` по videoId. Расширенный browse-маппинг и UI-страницы — M4.

### 3.2.1. Учётная запись YouTube Music (scope v1)

- **FR-ACC-1** Приложение обязано работать в **обоих режимах**: анонимно (каскад
  InnerTube → NewPipe → yt-dlp) и с подключённым аккаунтом Google. Аккаунт не является
  обязательным; переключение режима не ломает воспроизведение/тексты/кэш.
- **FR-ACC-2** Авторизованный режим даёт: синхронизацию лайков (favorites), плейлистов,
  истории/рекомендаций с YouTube Music и приложением Prism на Android; доступ к
  аккаунтным данным YT Music; обход `LOGIN_REQUIRED` для player-запросов на VPN-нодах.
- **FR-ACC-3** Авторизация Linux Desktop **без встроенного Chromium/JCEF**: импорт строки
  `Cookie` или файла `cookies.txt` (формат Netscape) от `music.youtube.com`.
- **FR-ACC-3a** При импорте дополнительно читаются `VISITOR_DATA` и `DATASYNC_ID` с
  `music.youtube.com` (reference Prism `sessionInfo`); `DATASYNC_ID` вида «brand||user»
  включает делегирование `context.user.onBehalfOfUser` и `X-Goog-PageId`; имя/email
  аккаунта — из `account/account_menu` (`activeAccountHeaderRenderer`) best-effort.
- **FR-ACC-4** Из cookies извлекаются `SAPISID`/`__Secure-3PAPISID`; для InnerTube
  генерируется стандартный заголовок
  `Authorization: SAPISIDHASH <unix_ts>_<sha1("<ts> <SAPISID> <origin>")>`;
  передаётся `X-Goog-AuthUser` (по умолчанию `0`), `Cookie` и `Authorization` только в
  запросы `music.youtube.com` (`WEB_REMIX`) и `player`; origin —
  `https://music.youtube.com`.
- **FR-ACC-5** Cookies передаются в `yt-dlp` только через временный файл `0600` в
  приватном каталоге, созданный на время одного вызова; файл удаляется сразу после
  завершения процесса (и в `finally`/shutdown hook при ошибке).
- **FR-ACC-6** Истёкшие/невалидные cookies → понятное состояние `AccountSessionExpired`
  и возврат к анонимному каскаду без бесконечных ретраев; пользователь может импортировать
  cookies заново. Смена аккаунта/выход очищают cookies и производные заголовки.
- **FR-ACC-7** Инвариант безопасности: cookies и `SAPISIDHASH`/секретные заголовки
  хранятся **только** в `EncryptedSecretStore` (AES-256-GCM, файлы `0600`), имеют
  redacted `toString()` и никогда не попадают в логи, исключения, crash-репорты, UI-события
  и тестовые фикстуры.

### 3.2.2. Резолвер потоков по мотивам reference Prism

- **FR-STR-7** Анонимный быстрый путь: один `player`-запрос как клиент `VISIONOS`
  (visitor id через `visitor_id`, заголовок `X-Goog-Api-Format-Version: 2`,
  client name `101`); принимаются только ответы с прямыми URL без `signatureCipher`/`n`;
  при bot-check (visitor обновляется один раз) шаг пропускается.
- **FR-STR-8** Авторизованный режим: клиенты в порядке reference —
  `TVHTML5` (Samsung TV), `WEB_EMBEDDED_PLAYER`, старый `TVHTML5`, новый `TVHTML5`,
  `WEB_REMIX`; cookies + `SAPISIDHASH` + `X-Goog-AuthUser`; только прямые URL
  (без player-JS-дешифровки), иначе следующий клиент/каскад.
- **FR-STR-9** Дальше — существующие InnerTube-профили, NewPipe, `yt-dlp`; причины
  отказов логируются только источником и классом ошибки/статусом playability.
- **FR-STR-10** Внутри `WEB_REMIX` контекст содержит `visitorData` и, для brand-аккаунта,
  `user.onBehalfOfUser` из `DATASYNC_ID` («brand||user»); заголовок `X-Goog-PageId`
  используется для действий аккаунта, как в reference.

### 3.3. Воспроизведение (модуль `:core-audio`)

- **FR-AUD-1** `mpv` управляется по UNIX socket JSON IPC; путь сокета —
  `$XDG_RUNTIME_DIR/prismy/mpv.sock` (каталог `0700`).
- **FR-AUD-2** Перед сетевым запросом всегда проверяется `:core-storage`: если трек
  скачан/в кэше — `file:`-воспроизведение без VPN и интернета.
- **FR-AUD-3** Онлайн-воспроизведение идёт **только** с локального
  `http://127.0.0.1:<streamPort>/stream/<videoId>` (см. §3.4); `mpv` не получает
  `--http-proxy` и не ходит в интернет напрямую.
- **FR-AUD-4** Флаги `mpv`: `--no-video`, `--idle=yes`, `--cache=yes`,
  `--demuxer-max-bytes=64MiB`, `--demuxer-readahead-secs=30`, `--gapless-audio=yes`,
  `--audio-display=no`, `--input-ipc-server=…`; при `mpv ≥ 0.38` учитывается изменившаяся
  сигнатура `loadfile` (проверка версии через `mpv --version`).
- **FR-AUD-5** Управление: play/pause/seek/volume/mute/speed/pitch; 10-полосный эквалайзер
  (`lavfi=[equalizer=…]`), нормализация громкости (`loudnorm`), pitch (`rubberband`).
- **FR-AUD-6** Автовосстановление: при 403/EOF до конца трека — сохранить `time-pos`,
  инвалидировать URL, перерезолвить через текущий прокси, возобновить с той же позиции;
  не переключать на следующий трек.

### 3.4. Локальный HTTP-стример (`:core-audio`, кэш — через порт `StreamCachePort`)

- **FR-STR-1** Лёгкий HTTP-сервер на `127.0.0.1:<streamPort>` (порт выделяется динамически),
  поддержка `Range`-запросов, путь `/stream/<videoId>`.
- **FR-STR-2** Сервер сам тянет upstream через проксируемый `OkHttpClient` с нужными
  заголовками и стримит в `mpv` **без двойного трафика**. Кэш пишется в
  `tmp/<videoId>.part` только пока скачивание линейно и непрерывно покрывает
  `0..Content-Length`; файл публикуется в `audio/<videoId>.<ext>` атомарным `rename`
  **только при полном непрерывном скачивании всего содержимого**. Пока префикс неполон,
  `.part` остаётся временным (в `tmp/`) и при старте приложения вычищается.
- **FR-STR-3** Отдача клиенту: запрошенный `Range` внутри уже скачанного префикса
  обслуживается напрямую из `.part`; запрос за пределами префикса (например, `moov`/
  `Cues` в конце файла у mpv) выполняется как **pass-through Range** без записи в кэш.
  Фоновая линейная докачка продолжается независимо. Это гарантирует, что «прыжковые»
  запросы mpv в конец файла не создают дыр и не портят кэш.
- **FR-STR-4** При 403/обрыве upstream сервер запрашивает свежий URL через
  `StreamResolver` и продолжает с последнего непрерывно скачанного байта; при
  невозможности — завершает поток, контроллер запускает recovery-сценарий.
- **FR-STR-5** `:core-audio` не зависит от `:core-storage`: единственная точка
  соприкосновения — узкий порт `StreamCachePort` (M2 — заглушка/реализация в памяти,
  M3 — адаптер к `CacheManager`).
- **FR-STR-6** Обрыв клиентского сокета (`Broken pipe`) — штатная ситуация: mpv при
  пробинге контейнера и перемотке часто открывает и резко закрывает HTTP-соединения.
  Сервер обязан перехватывать `IOException` записи в клиентский сокет, тихо завершать
  только это соединение, не прерывая фоновую линейную докачку `.part`, и не писать
  стектрейсы в лог.

### 3.5. Тексты (модуль `:core-lyrics`)

- **FR-LYR-1** Каскад: LRCLIB (`/api/get`, `/api/search`) → YouTube Music lyrics
  (`next` → вкладка Lyrics с `browseId`, начинающимся на `MPLY`; plain-текст из
  `musicDescriptionShelfRenderer`; синхронный — только `ANDROID_MUSIC`-browse с
  `timedLyricsData`) → локальный `lyrics/<videoId>.lrc`. Все сетевые вызовы — через
  единый проксируемый `OkHttpClient` (FR-MUS-9).
- **FR-LYR-2** `LrcParser`: обычный LRC (`[mm:ss.xx]`, несколько меток на строку,
  метаданные `[ar:]`, `[ti:]`, `[offset:]`, сортировка, CRLF) и enhanced/karaoke
  (`<mm:ss.xx>` на словах, объединение в `LyricsLine.words`).
- **FR-LYR-3** Активная строка/слово вычисляются по позиции; клик по строке — seek (UI M4).

### 3.6. Хранилище и кэш (модуль `:core-storage`)

- **FR-STO-1** SQLite (`org.xerial:sqlite-jdbc`) + простые версионированные SQL-миграции
  (без SQLDelight Gradle-плагина), схема — §9.
- **FR-STO-2** Настраиваемая папка кэша: по умолчанию `$XDG_CACHE_HOME/prismy`
  (fallback `~/.cache/prismy`); структура `audio/`, `covers/`, `lyrics/`, `tmp/`;
  в БД только **относительные** пути.
- **FR-STO-3** Выбор папки: нативный диалог (XDG Desktop Portal → `kdialog`/`zenity` →
  Swing `JFileChooser`) + поле ручного ввода; проверка прав записи и свободного места.
- **FR-STO-4** Миграция папки: 3 действия — перенести файлы (с прогрессом), использовать
  новую папку и проиндексировать существующие файлы, начать с чистого кэша.
- **FR-STO-5** Автокэш (LRU): лимит 1/2/5/10 ГБ или без лимита; вытесняются только
  `isPinnedOffline=false`; pinned-треки не удаляются.
- **FR-STO-6** Оффлайн-загрузка (pinned): аудио + обложка + `.lrc`; кнопка скачивания
  доступна на треке/альбоме/плейлисте; прогресс и отмена.
- **FR-STO-7** Устойчивость: если папка временно недоступна — приложение не падает,
  записи из БД не удаляются, в UI баннер, воспроизведение — онлайн.
- **FR-STO-8** Статистика в настройках: путь, занято автокэшем, занято оффлайном,
  свободно на диске, кнопки «Сменить папку», «Открыть в файловом менеджере»,
  «Очистить временный кэш».
- **FR-STO-9** Секреты: AES-256-GCM, файл `0600` в `$XDG_DATA_HOME/prismy`; опционально
  `org.freedesktop.secrets` (не обязательно для v1).

### 3.7. Linux-интеграция (модуль `:core-linux`)

- **FR-LIN-1** MPRIS 2: `org.mpris.MediaPlayer2.prismy`, объект
  `/org/mpris/MediaPlayer2`, интерфейсы `MediaPlayer2` и `MediaPlayer2.Player`; свойства
  `PlaybackStatus`, `LoopStatus`, `Shuffle`, `Rate`, `Metadata`, `Volume`, `Position`,
  `Can*`; обязательны `org.freedesktop.DBus.Properties.Get/GetAll/Set` и сигнал
  `PropertiesChanged`.
- **FR-LIN-2** Управление через `playerctl` для проверки (M3).
- **FR-LIN-3** Системный трей — опционально, M5.

### 3.8. UI (модуль `:app-desktop`, M4)

- Material 3: темы Dark / Pure Black (AMOLED) / Light; динамическая схема из доминирующих
  цветов обложки; плавный размытый градиентный фон; анимации через `animateColorAsState`.
- Layout: левый Navigation Rail (Главная/Поиск/Библиотека/Оффлайн/Настройки), верхняя
  панель с поиском и **пилюлей VPN** (флаг+страна+пинг+статус, поповер: локации / Direct /
  импорт `happ://`), нижний мини-плеер, полноэкранный Now Playing (обложка + вкладки
  «Очередь»/«Текст», автоскролл, karaoke-подсветка, seek по строке).
- Экран настроек: VPN (импорт/локации/обновление, `announce`, `support-url`, квота,
  тумблер Force Proxy All, Direct), Хранилище (папка кэша, лимит, качество, управление),
  Внешний вид/Аудио (тема, эквалайзер, нормализация).

## 4. Нефункциональные требования

| ID | Требование |
|---|---|
| NFR-1 | UI не блокируется: сеть/БД/крипта — вне main thread; 60 fps при скролле |
| NFR-2 | Таймауты сети 10/20 с; общий retry ≤ 2 для идемпотентных операций |
| NFR-3 | Память приложения ≤ 512 МБ steady-state; xray ≤ 150 МБ |
| NFR-4 | Корректное завершение при SIGTERM/закрытии окна: xray и mpv уничтожаются, сокеты удаляются |
| NFR-5 | Устойчивость к пропаже сети/смене локации: восстановление без перезапуска приложения |
| NFR-6 | Никаких секретов в логах/краш-репортах (см. §11) |
| NFR-7 | Все пути чувствительных файлов — `0600`/`0700`; конфиг xray удаляется после остановки |

### 4.1. Бюджеты скорости (p95, VPN включён)

| Сценарий | Бюджет |
|---|---|
| Подсказки поиска после ввода (debounce 120 мс) | ≤ 250 мс |
| Первые результаты поиска | ≤ 600 мс |
| Главная (quick picks) | ≤ 900 мс |
| Старт трека из кэша/оффлайна | ≤ 300 мс |
| Старт онлайн-трека (тёплый URL) | ≤ 1.5 с |
| Старт онлайн-трека (cold resolve) | ≤ 3 с |
| Переключение локации (stop→ready) | ≤ 4 с |

## 5. Архитектурные инварианты

1. **`Proxy.Type.HTTP`**, никогда `SOCKS` для `OkHttpClient` — иначе локальный DNS-резолв
   `Dns.SYSTEM` и утечка/подмена DNS провайдером.
2. Порты выделяются тремя **одновременно открытыми** `ServerSocket(0)`; сокеты закрываются
   только после чтения всех трёх портов.
3. При смене локации обязательны `connectionPool.evictAll()` и очистка кэша stream URL.
4. `forceProxyAll` не вставляет перехватывающее правило в начало `routing.rules`, а удаляет
   только правила `direct`, матчащие не-приватные домены/IP (см. §7.3).
5. `mpv` никогда не ходит в интернет: только `127.0.0.1` stream/file URL.
6. Секреты не попадают в лог, БД в открытом виде, git и `reference/`.
7. Python-референс не входит в сборку и не вызывается в рантайме.

## 6. Протокол Happ — точная референсная реализация

Источник истины: локальный Python-скрипт `decrypt_happ.py` (вне репозитория; см. §12).
Скрипт содержит **только один** crypt5-ключ (`vdfzfoff`) и **один** AES-ключ (`key11`),
не содержит ссылки подписки и UUID (они лежат рядом в каталоге-референсе и в проект не
переносятся). Скрипт **не** реализует `crypt..crypt4` и полные таблицы `keys.rs`.

### 6.1. Форматы входа

| Вход | Поведение v1 |
|---|---|
| `happ://crypt5/<payload>` | расшифровка §6.3 → URL подписки |
| `happ://crypt[2-4]/<payload>` | детект, `ImportError.UnsupportedCryptVersion` |
| `happ://crypt/<payload>` | то же |
| `happ://add/<base64>` | гибкий base64 → рекурсивный разбор результата |
| URL-encoded обёртка | извлечь `happ://…` подстроку (percent-decode) и разобрать рекурсивно |
| `https://…` | URL подписки |
| одиночный `vless/vmess/trojan/ss` URI | `ImportedLink.ProxyUris([uri])` |
| Base64/plain список URI | `ImportedLink.ProxyUris(list)` |
| пустая строка/мусор | `ImportError.BlankInput` / `UnsupportedInput` |

### 6.2. Формат таблицы ключей (keyring)

Ресурс `core-vpn/src/main/resources/happ/keyring.json`, ленивая загрузка при первом
использовании, override внешним файлом через настройку:

```json
{
  "version": 1,
  "crypt5": { "<8-char-marker>": "<base64 PKCS#8 DER RSA private key>" },
  "legacyRsa": [ "<base64 PKCS#1 DER RSA private key>", "..." ],
  "aesGcm": { "<keyNN>": "<base64 16-byte key>" }
}
```

- `crypt5`: 36 маркеров в полной таблице (`hpwnr` `CRYPT5_PKCS8`); ключ — PKCS#8 DER.
- `legacyRsa`: 4 PKCS#1-ключа для `crypt..crypt4` (в v1 не используются).
- `aesGcm`: `key01..key90`, ровно 16 байт каждый; значение включает префикс `keyNN:`
  (например `key02` из официальной документации Happ — 16 ASCII-байт).
- **v1-содержимое**: `crypt5 = {"vdfzfoff": <key>}`, `aesGcm = {"key11": <key>}`.
- Тестовый публичный ключ `key02` (документация Happ) допускается только в тестовых
  ресурсах, не в продовом keyring.
- Неизвестный маркер/ключ → `ImportError.UnknownMarker` (для crypt5) или
  `SubscriptionError.BodyDecryptionFailed` (для AES), без падения приложения.

### 6.3. Алгоритм `happ://crypt5/<payload>`

Работа побайтовая (ASCII), как в Python-скрипте:

1. `payload` — строка после `happ://crypt5/` (без URL-decode).
2. `sh = block_pair_swap(payload_bytes)`: для каждого блока из 4 байт
   `ABCD → CDAB` (swap индексов 0↔2 и 1↔3); хвост короче 4 байт не меняется.
3. `marker = sh[0..4) + sh[-4..)`, `body = sh[4 .. len-4)`.
4. Найти PKCS#8 RSA private key по `marker` в keyring → иначе `UnknownMarker`.
5. `nonce = body[0..12)` (12 ASCII-байт).
6. `salted = !body[12].isDigit()` (только ASCII-цифры). Порядок попыток:
   `salted=true` → сначала salted, затем legacy; `salted=false` → сначала legacy, затем salted.
7. Разбор layout:
   - salted: `tag = body[12..14)` (2 байта, читается и пропускается, в деривации не участвует),
     `salt = body[14..22)` (8 байт), `lenStart = 22`;
   - legacy: `salt = null`, `lenStart = 12`.
8. Начиная с `lenStart`: `segLen` = ASCII-десятичные цифры (как минимум одна), затем
   ровно **1** байт-разделитель (пропускается), затем `url_b64 = packed[0..segLen)`
   (ASCII-символы), `rsa_b64 = packed[segLen..)`.
9. `rsa_ct = b64_flex(rsa_b64)`; `rsa_plain = RSA/ECB/PKCS1Padding.decrypt(privKey, rsa_ct)`.
10. `value = b64_flex(swap_pairs(rsa_plain))`, обязана быть длина **32** байта.
11. `key = salted ? value[i] XOR salt[i % 8] : value`.
12. `ct = b64_flex(url_b64)`; `intermediate = ChaCha20-Poly1305.decrypt(key, nonce, ct, no AAD)`.
13. `url = UTF-8(b64_flex(swap_pairs(intermediate)))`.
14. Любая ошибка на шагах 7–13 текущего layout → попытка альтернативного layout; если оба
    упали → `ImportError.DecryptionFailed`.

Вспомогательные операции:

- `swap_pairs(bytes)`: для пар `(0,1), (2,3), …` поменять местами; непарный последний байт
  остаётся как есть.
- `b64_flex(text)`: удалить все whitespace, заменить `-`→`+`, `_`→`/`, дополнить `=` до
  кратности 4, декодировать как стандартный Base64 (неалфавитные символы игнорируются, как
  в `base64.b64decode`); ошибки декодирования → `DecryptionFailed`.
- Тэг Poly1305 (16 байт) входит в `ct` последними 16 байтами (стандартный JCA `ChaCha20-Poly1305`).

### 6.4. AES-128-GCM слой тела подписки

- Условие активации: присутствует заголовок `encrypt-tag` (case-insensitive) **и** в URL
  подписки есть query-параметр `key=keyNN`.
- Параметры: `AES/GCM/NoPadding`, key = 16 байт из keyring по ID `keyNN`,
  IV = ASCII `kkkkkkkkkkkk` (12 байт), tagLen = 128 бит, AAD отсутствует.
- `ciphertext = b64decode(response.body)`, `tag = b64decode(encrypt-tag)`;
  decrypt выполняется над `ciphertext || tag` (JCA принимает tag как `GCMParameterSpec(128, iv)`).
- Результат — исходное тело подписки (JSON или Base64-список URI).
- Ошибка аутентификации → `SubscriptionError.BodyDecryptionFailed`; локальный кэш не
  перезаписывается.

### 6.5. HTTP-контракт загрузки подписки

```
GET <decrypted_url>
User-Agent: Happ/4.6.0
Accept: */*
```

- connect timeout 10 с, read timeout 20 с, 1 retry (без ретрая на 4xx, кроме 408/429).
- Заголовки ответа:
  - `profile-title` — при префиксе `base64:` декодировать Base64 → UTF-8;
  - `announce` — аналогично;
  - `profile-update-interval` — целое, часы;
  - `support-url` — строка;
  - `providerid` — строка;
  - `subscription-userinfo` — `upload=N; download=N; total=N; expire=N` (байты, epoch сек).
- Тело: JSON-массив Xray-конфигов Happ **или** Base64/plain список URI.

### 6.6. Детектор заглушки

После расшифровки (если она была) и до парсинга:

- признак 1: в теле встречаются домены вида `*.example` (фейковые ноды);
- признак 2: текст (UTF-8, регистронезависимо) содержит «ОБНОВИТЕ HAPP» или
  «ОБНОВИТЕ КЛЮЧ»;
- дополнительно: тело, которое не является ни JSON-массивом, ни URI-списком, а также
  содержит указанные маркеры в Base64-декодированном виде.

Результат: `ImportError.DecoyDetected`; **не** затирать `SubscriptionCache`, UI показывает
ошибку и последнюю рабочую подписку.

## 7. Нормализация провайдерского Xray-конфига (Linux Track B)

### 7.1. Анатомия входного конфига (референсный провайдер)

Верхний уровень: `remarks`, `log`, `dns`, `inbounds`, `outbounds`, `routing`,
`burstObservatory`. Типовые элементы:

- inbounds: `MIXED` (`mixed`), `HTTP` (`http`), `ENTRY-SOCKS` (`socks`);
- outbounds: `proxy` (vless), `ENTRY-1-*`, `ENTRY-2-*`, `via-entry`, `direct` (freedom),
  `block`/`block-http` (blackhole), `LOOP-01` (loopback → inboundTag `01-REROUTE`),
  `ENTRY-IN` (socks → `127.0.0.1:<entry>`; используется через `sockopt.dialerProxy`);
- routing: balancers `PROXY-BAL` (leastPing), `01-FALLBACK`, `02-FALLBACK`;
  `domainStrategy: IPIfNonMatch`; правила `block` для `::/0` и UDP :443,
  сервисные правила `ENTRY-SOCKS`/`01-REROUTE`, `PROXY-BAL` для прочего,
  `direct` для `geosite:private`/`geoip:private`/`geosite:category-ru`/`geoip:ru`.
- `dns`: внешние резолверы + локальный dict-сервер; `log.loglevel: none`.

Нормализатор обязан поддерживать эту структуру, включая цепочки `via-entry`.

### 7.2. Алгоритм

1. Если payload — URI/список URI: построить минимальный Xray-конфиг
   (`proxy` outbound из URI + `direct`/`block`), `degradedMode=false`.
2. Для JSON: удалить не-Xray поля верхнего уровня (`remarks` и неизвестные), сохранить
   поддерживаемые секции.
3. Выделить 3 различных свободных порта на `127.0.0.1` (все `ServerSocket(0)` открыты
   одновременно, затем закрыты).
4. Inbounds:
   - удалить `mixed`, `http`, `tun`;
   - inbound `tag=ENTRY-SOCKS` перевесить на `listen=127.0.0.1`, `port=entryPort`,
     сохранив `users`/`settings`/`sniffing`;
   - добавить `app-socks` (`socks`, `127.0.0.1:socksPort`, `settings.udp=true`,
     sniffing http/tls/quic);
   - добавить `app-http` (`http`, `127.0.0.1:httpPort`, sniffing http/tls/quic).
5. Outbound `tag=ENTRY-IN`: `settings.servers[0].address="127.0.0.1"`,
   `settings.servers[0].port=entryPort`, `users` сохраняются; остальные поля — без изменений.
6. Outbounds/routing/balancers/burstObservatory/dns сохраняются (кроме правил, удалённых
   в §7.3). `LOOP-01`/`01-REROUTE` не ломать.
7. `forceProxyAll=true`: §7.3.
8. Провалидировать итоговый JSON (структурная проверка); при ошибке сложной схемы —
   fallback §7.4.
9. Записать JSON во временный файл `0600` (имя — случайное, путь в `$XDG_RUNTIME_DIR/prismy`),
   передать `xray run -c <file>`.

### 7.3. Безопасный `forceProxyAll`

- **Не** добавлять catch-all правило в начало `routing.rules`.
- Удалять только правила, у которых `outboundTag == "direct"` и которые матчат
  **не-приватные** домены/IP: например `geosite:category-ru`, `geoip:ru`, прочие
  гео-правила страны, домены провайдера.
- Сохранять: все `block`/`blackhole` правила (`::/0`, UDP :443/QUIC), правила
  `geosite:private`/`geoip:private`, `localhost`/`.local`, сервисные правила
  `ENTRY-SOCKS`, `01-REROUTE`, `LOOP-01` и всё, что не является `direct`-исключением.
- Сохранять финальное правило/поведение, направляющее остаток в `PROXY-BAL` (или `proxy`).
- Правила `direct`, матчащие только private-диапазоны, остаются (не ломаем локалку).

### 7.4. Деградированный режим

Если балансировщики/цепочки/неизвестные поля не удаётся сохранить корректно:

- сгенерировать минимальный конфиг: `proxy` (первый рабочий outbound), `direct`, `block`,
  `app-socks`, `app-http`, `routing` с final→proxy;
- `NormalizedXrayConfig.degradedMode = true`, в UI — предупреждение;
- локация остаётся рабочей.

### 7.5. Процесс и Geo-ассеты

- Поиск бинарника: настройка → `$PATH` (`xray`) → `tools/xray` рядом с приложением.
  Версия парсится из вывода `xray version`; проверка — `major >= 26` (CalVer,
  допускаются `26.x`, `27.x`, …).
- Если `geoip.dat`/`geosite.dat` отсутствуют, а конфиг использует `geoip:`/`geosite:` —
  `VpnError.MissingGeoAssets` (без запуска). `XRAY_LOCATION_ASSET` выставляется в окружение
  процесса.
- Остановка: SIGTERM → ожидание (например 3 с) → SIGKILL; временный конфиг и сокеты
  удаляются. `Runtime.addShutdownHook` обязателен.
- Готовность: polling TCP-connect к `httpPort`/`socksPort` с таймаутом (5 с);
  `entryPort` проверяется **только если** в нормализованном конфиге реально остался
  inbound `ENTRY-SOCKS`. Для конфигов из URI и для `degradedMode` `entryPort = null`,
  и проверка entry-порта пропускается (иначе такие локации падали бы по таймауту).

### 7.6. Пинг локаций

- Для каждой локации: временный xray-инстанс с нормализованным конфигом и свободными
  портами. Выделение портов + старт процесса сериализуются общим `Mutex` (или
  повторяются при конфликте bind-порта), чтобы параллельные пинги не воевали за порты.
- `latencyMs` замеряется **строго по HTTP-запросу** `GET https://www.gstatic.com/generate_204`
  через локальный http-прокси **после** успешной TCP-готовности портов; время запуска
  процесса в latency не входит.
- Параллельность ограничена (по умолчанию 4), таймаут 5 с на локацию; процесс всегда
  уничтожается в `finally`.
- Результат кэшируется в состоянии локации (`lastPingMs`) и не является гарантией
  доступности контента YouTube.

## 8. Сетевой слой

- Один `OkHttpClient` (HTTP/2, `connectionPool` 10/5 min, `retryOnConnectionFailure=true`,
  `followRedirects=true`, `callTimeout` ≤ 30 с) — для InnerTube, подписки, обложек, LRCLIB.
- `ProxySelector` отдаёт `Proxy(HTTP, InetSocketAddress("127.0.0.1", httpPort))` при
  прокси-режиме; `DIRECT` — `Proxy.NO_PROXY`. При переключении — `evictAll()`.
- Проксируется всё, включая `googlevideo.com`, обложки, тексты.
- DNS: при HTTP-прокси резолв делает Xray (защита от подмены); `Dns.SYSTEM` не используется
  при активном прокси.

## 9. Данные

Каталоги (XDG):

| Назначение | Путь |
|---|---|
| Конфиг | `$XDG_CONFIG_HOME/prismy/` |
| Данные (БД, keyring-настройки) | `$XDG_DATA_HOME/prismy/` |
| Секреты | `$XDG_DATA_HOME/prismy/secrets.bin` (0600) |
| Кэш по умолчанию | `$XDG_CACHE_HOME/prismy/` |
| Runtime (mpv.sock, xray.json) | `$XDG_RUNTIME_DIR/prismy/` (0700) |

Схема SQLite v1 (черновик, миграции forward-only):

- `schema_version(version INTEGER)`
- `library_tracks(video_id TEXT PK, title, artists_json, album, duration_s, thumbnail_url, added_at, last_played_at, play_count)`
- `favorites(video_id TEXT PK, added_at)`
- `playlists(id TEXT PK, name, created_at)`
- `playlist_tracks(playlist_id, video_id, position, added_at, PK(playlist_id, video_id))`
- `history(id INTEGER PK AUTOINCREMENT, video_id, title, artist, played_at)`
- `cache_entries(video_id TEXT PK, audio_rel_path, cover_rel_path, lyrics_rel_path, size_bytes, last_accessed_at, pinned_offline INTEGER, title, artist, duration_ms)`
- `downloads(video_id TEXT PK, state, progress, error, requested_at)`
- `settings(key TEXT PK, value TEXT)`
- `subscription_cache(id INTEGER PK CHECK(id=1), payload BLOB, fetched_at)` — зашифрованный blob

Файловая раскладка кэша: `audio/<videoId>.<ext>`, `covers/<videoId>.jpg`,
`lyrics/<videoId>.lrc`, `tmp/<videoId>.part`; атомарная публикация через `rename`.

## 10. Безопасность и приватность

- Секреты (ссылка подписки, расшифрованный subscription JSON, UUID, `encrypt-tag`,
  stream URL) не пишутся в логи, не коммитятся, не попадают в тесты и документацию.
- `reference/` в `.gitignore`; Python-скрипт и реальные данные не входят в артефакт
  приложения и не вызываются в рантайме.
- Хранилище секретов: AES-256-GCM; мастер-ключ в файле `0600` в `$XDG_DATA_HOME/prismy`;
  случайный IV на запись; опциональная интеграция с `org.freedesktop.secrets` (post-v1).
- YouTube cookies и `SAPISIDHASH` хранятся только в `EncryptedSecretStore`; исходная
  строка `Cookie`/`cookies.txt` не остаётся в plaintext/логах; yt-dlp получает cookies
  через временный файл `0600`, удаляемый сразу после вызова (FR-ACC-7).
- Временные Xray-конфиги: файл `0600`, каталог `0700`, удаление после остановки.
- Модели, содержащие секреты (`Location.payload`, `NormalizedXrayConfig.json`,
  `FetchedSubscriptionResponse.body`, `StoredSubscription.rawBody`, `ResolvedStream.url`),
  обязаны иметь redacted `toString()` (покрыто тестами M0).
- Decoy-заглушка никогда не перезаписывает последний рабочий кэш подписки.
- Приложение не изменяет системные настройки, не трогает `resolv.conf`, не поднимает TUN,
  не требует root — конфликт с глобальным VPN исключён по построению.

## 11. Политика логирования

| Можно | Нельзя |
|---|---|
| `host:port` локации | ссылка подписки, её URL и query |
| `remarks`/тег локации | UUID и любые `users[].id` |
| `marker` (8 символов) | приватные ключи и keyring-значения |
| `keyNN` (ID ключа) | `encrypt-tag`, тело подписки |
| размеры, коды ответов, тайминги | сырые Xray-конфиги |
| названия/ID видео, жанр ошибок | подписанные `googlevideo` URL |

Debug-логи допустимы только для `host:port`, тегов нод, кодов ошибок и таймингов.
Лог-сообщения проходят через фильтр с явным allowlist-форматированием.

## 12. Референсные материалы и происхождение

- Источник истины по `happ://`: локальный `decrypt_happ.py` (вне репозитория; в проектной
  папке он не копируется, а используется по абсолютному пути). Скрипт:
  - читает секретную ссылку из `happ_link.txt` (в репозиторий не переносится);
  - реализует `block_pair_swap`, PKCS#8 RSA (один маркер), ChaCha20-Poly1305,
    гибкий Base64, разбор salted/legacy layout;
  - реализует AES-128-GCM слой (`?key=keyNN`, `encrypt-tag`, IV `kkkkkkkkkkkk`);
  - пишет расшифрованный JSON в `subscription_decrypted.json` (не коммитить).
- Полные таблицы ключей (`hpwnr/src/keys.rs`: 36 маркеров `CRYPT5_PKCS8`, 4 PKCS#1,
  90 AES-ключей) **не включены** в v1 по решению пользователя; keyring допускает
  атомарное расширение ресурса.
- Публичный тестовый ключ `key02` берётся из официальной документации Happ
  (Subscription Content Encryption) и используется только в тестах.
- Провайдерские данные (реальные конфиги, UUID, внутренние URL) в проектных файлах
  отсутствуют; структура нормализатора описана обезличенно.

## 13. Обработка ошибок (матрица)

| Ситуация | Поведение |
|---|---|
| неизвестный crypt5-маркер | `UnknownMarker`; UI: «ключ не поддерживается v1», кэш цел |
| decoy-заглушка | `DecoyDetected`; кэш цел, UI-предупреждение |
| AES-GCM tag mismatch | `BodyDecryptionFailed`; кэш цел |
| HTTP 4xx/5xx | `HttpStatusFailure`/`NetworkFailure`; exponential-backoff-обновление позже |
| нет `geoip.dat`/`geosite.dat` | `MissingGeoAssets` до запуска xray, UI-инструкция |
| xray упал на старте | `ProcessStartFailed`/`PortsNotReady`; вернуть `DIRECT`, UI-ошибка |
| смена локации во время трека | сервер переподключается, mpv продолжает; при обрыве — recovery |
| 403 на stream URL | инвалидация URL → перерезолв → seek на прежнюю позицию |
| папка кэша недоступна | баннер; БД не чистится; онлайн-воспроизведение |
| `LOGIN_REQUIRED` | понятная ошибка, без бесконечного retry |
| истёк ключ подписки | `KeyExpired`, обновление подписки не чаще чем раз в час |

## 14. Критерии приёмки v1 (M5)

1. `./gradlew test` зелёный; интеграционные сценарии M1–M3 пройдены.
2. Импорт рабочей `happ://crypt5`-ссылки → 5 локаций → запуск выбранной → смена egress IP
   подтверждена (`api.ipify.org` через прокси приложения), системный VPN выключен.
3. Поиск и воспроизведение трека: cold start ≤ 3 с, cached ≤ 300 мс; переключение треков
   без «зависаний» UI.
4. Текст песни синхронизирован, karaoke-строки подсвечиваются; клик по строке — seek.
5. Скачивание трека/альбома; отключение сети → воспроизведение из выбранной папки.
6. Смена папки кэша (все 3 режима); отключение диска во время работы — приложение живо.
7. `playerctl` управляет Prismy; метаданные и обложка отображаются в KDE.
8. Аудит логов: grep по секретам не даёт совпадений; временные файлы `0600` удалены.
9. Пакет для Linux собирается и запускается (`packageDistributionForCurrentOS`/AppImage).

## 15. Открытые вопросы

1. Расширение keyring до полной таблицы (36+90) — отдельное решение после M1.
2. `crypt1..crypt4` — реализация после появления эталонной реализации/векторов.
3. Точные InnerTube client profiles и anti-bot-стратегия на дату M2 (исследование).
4. Нужен ли аккаунт/`cookies.txt` по умолчанию — решается на M2.
5. Системный трей и автозапуск — M5, опционально.
6. Формат поставки: AppImage/tar.gz/deb — решается на M5.
