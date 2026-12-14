# Prismy — архитектура (M0)

Статус: **M0–M5 приняты (Linux v1.0), M6/M7 реализованы (ожидают проверки)**. Дополняет `docs/SPEC.md`; решения ниже обязательны для M1–M5,
изменения оформляются как ADR в §16.

## 1. Принципы

1. **Ports & Adapters.** Домены (`core-*`) не знают о Compose/OkHttp-деталях UI и о
   конкретных провайдерах. Внешние эффекты (сеть, БД, процессы, D-Bus) — за интерфейсами.
2. **Один источник правды по периферии.** VPN-состояние — только в `VpnController`;
   воспроизведение — только в `PlaybackController`; кэш — только в `CacheManager`.
3. **Секреты изолированы по типу.** Модели, содержащие приватные данные, имеют redacted
   `toString()`; логирование — только через allowlist-фильтр.
4. **Скорость достигается каскадами и кэшем, а не оптимизацией одного пути.**
   Stream URL cache → prefetch → файловый кэш → локальный stream-сервер.
5. **Без root и без TUN.** Track B: локальные порты Xray + HTTP-прокси в OkHttp.

## 1.1 Platform layer (M6)

`:core-platform` содержит `OperatingSystem` и `FilePermissions`; UI/CLI не вызывают
POSIX-права напрямую. `AppPaths` выбирает XDG/Application Support/AppData; MPRIS работает
только на Linux, остальные ОС получают `NoOpMprisService`; mpv IPC выбирает UNIX socket
или Windows named pipe; xray/mpv/yt-dlp ищутся в PATH, Homebrew, app `bin/` и per-user bin.

## 2. Модули и зависимости

```
:app-desktop ──► :core-audio, :core-music, :core-lyrics, :core-storage, :core-linux, :core-vpn
:core-audio   ──► :core-music, :core-vpn
:core-music   ──► :core-vpn
:core-lyrics  ──► :core-vpn
:core-storage ──► :core-music (типы Track/AudioQuality)
:core-vpn     — лист (OkHttp, serialization, coroutines)
:core-linux   — лист (dbus-java)
:cli          ──► все core-*
```

`:core-audio` **не зависит** от `:core-storage` (в графе выше этой стрелки нет).
Единственная точка соприкосновения — порт `StreamCachePort` (см. §3, §7): в M2 —
in-memory заглушка, в M3 — адаптер к `CacheManager`, который передаёт composition root.

Правила зависимостей:

- `:core-vpn` — нижний слой сети и VPN; не зависит от музыки/аудио.
- `:core-music` — InnerTube/NewPipe/yt-dlp; `:core-lyrics` — LRC/LRCLIB; `:core-audio` —
  mpv/stream-server. Composition root (`:cli`, позже `:app-desktop`) связывает их, не
  добавляя доменной логики.
- `:core-storage` — инфраструктура персистентности; зависит только от моделей музыки
  (`Track`/`AudioQuality`) для типизированных записей. M3: `SqliteDatabase` + миграции,
  `EncryptedSecretStore`, `DefaultCacheManager`, `DefaultCacheDirectoryProvider`,
  `SqliteMusicLibraryRepository`, `SqliteSettingsStore`.
- `:core-music`, `:core-lyrics` зависят от `:core-vpn` только ради `ProxyEndpointProvider`
  (единый проксированный клиент).
- `:core-audio` зависит от `:core-music` (модели трека) и `:core-vpn` (прокси для stream-сервера).
- `:app-desktop` и `:cli` — composition root: собирают адаптеры, ничего не содержат
  доменной логики.
- Запрещены циклы; `core-*` не импортируют Compose и не знают про UI.

## 3. Порты (интерфейсы) и адаптеры

| Порт | Модуль | Адаптер (план) |
|---|---|---|
| `LinkImporter` | core-vpn | `DefaultLinkImporter` (парсинг/декод/рекурсия) |
| `KeyRing` | core-vpn | `JsonKeyRing` (ленивый `happ/keyring.json`, external override) |
| `Crypt5Cipher` | core-vpn | `JcaCrypt5Cipher` |
| `AesGcmDecryptor` | core-vpn | `JcaAesGcmDecryptor` |
| `SubscriptionFetcher` | core-vpn | `OkHttpSubscriptionFetcher` |
| `SubscriptionDecryptor` | core-vpn | `HappSubscriptionDecryptor` (AES-128-GCM) |
| `SubscriptionParser` | core-vpn | `HappSubscriptionParser` |
| `SubscriptionService` | core-vpn | `DefaultSubscriptionService` |
| `SubscriptionCache` | core-vpn | M1 CLI: `CliSubscriptionCache`; M3: storage-адаптер |
| `ConfigNormalizer` | core-vpn | `TrackBConfigNormalizer` |
| `PortAllocator` | core-vpn | `ServerSocketPortAllocator` |
| `XrayInstallation` | core-vpn | `FileSystemXrayInstallation` |
| `XrayProcessManager` | core-vpn | `DefaultXrayProcessManager` |
| `LocationPinger` | core-vpn | `XraySpawnPinger` |
| `ProxyEndpointProvider` | core-vpn | `VpnController` реализует |
| `VpnController` | core-vpn | `DefaultVpnController` |
| `MusicApi` / `MusicRepository` | core-music | `InnerTubeMusicApi` (+ NewPipe/oEmbed fallback) / `DefaultMusicRepository` |
| `InnerTubeTransport` | core-music | `OkHttpInnerTubeTransport` |
| `StreamResolver` | core-music | `CascadingStreamResolver` (InnerTube → NewPipe → yt-dlp) |
| `StreamUrlCache` | core-music | `InMemoryStreamUrlCache` |
| `TrackPrefetcher` | core-music | `DefaultTrackPrefetcher` |
| `LrcParser` | core-lyrics | `DefaultLrcParser` (plain + enhanced) |
| `LyricsProvider` / `LyricsRepository` | core-lyrics | `LrclibProvider` / `LocalLrcProvider` + `CascadingLyricsRepository` (YT Music provider — M4) |
| `MpvIpcClient` | core-audio | `UnixSocketMpvIpcClient` |
| `AudioPlayer` | core-audio | `MpvAudioPlayer` (version-aware loadfile) |
| `LocalStreamServer` | core-audio | `DefaultLocalStreamServer` (JDK `HttpServer`, Range/cache/broken-pipe) |
| `StreamCachePort` | core-audio | M2: stub; M3: `CacheManagerStreamCacheAdapter` в composition root |
| `PlaybackController` | core-audio | `DefaultPlaybackController` (recovery + queue) |
| `CacheDirectoryProvider` / `CacheManager` | core-storage | `DefaultCacheDirectoryProvider` / `DefaultCacheManager` |
| `MusicLibraryRepository` / `OfflineDownloadManager` | core-storage | `SqliteMusicLibraryRepository` / `OfflineDownloadManager` (M4) |
| `SettingsStore` / `SecretStore` | core-storage | `EncryptedSecretStore` + SQLite settings |
| `MprisService` / `DirectoryPicker` / `SystemTrayService` | core-linux | dbus-java / portal / kdialog-zenity |
| `GoogleAccountStore` (M4a) | core-storage | cookies + `SAPISIDHASH` через `SecretStore` (layer: storage зависит от music) |
| `SecretStore` | core-storage | `EncryptedSecretStore` (AES-256-GCM, `0600`) |
| `InnerTubeStreamSource` (visionOS/account) | core-music | `VisionOsStreamSource` / `SignedInPlayerSource` |
| `YouTubeMusicLyricsTransport` | core-lyrics | `InnerTubeLyricsTransport` в composition root |
| `OfflineDownloadManager` | core-storage | `DefaultOfflineDownloadManager` + CLI `OfflineContentSource` |

## 4. Composition root и жизненный цикл

`AppContainer` (в `:app-desktop`) собирается в `main` в порядке:

1. `AppDirectoriesProvider` → XDG-пути.
2. SQLite (`Database`) + миграции → репозитории/`CacheManager`/`SettingsStore`.
3. `SecretStore` (мастер-ключ `0600`).
4. `ResourceKeyRing` → `SubscriptionService` (+ кэш подписки).
5. `OkHttpClient` + динамический `ProxySelector`, читающий `ProxyEndpointProvider`.
6. `DefaultVpnController` (subscription + normalizer + ports + xray + pinger).
   `GoogleAccountStore` (M4) — опционально, из EncryptedSecretStore.
7. `CascadingStreamResolver` (использует тот же `OkHttpClient`).
8. `MpvAudioPlayer` + `LocalStreamServer` + `DefaultPlaybackController`.
9. `CascadingLyricsRepository`.
10. `MprisService`, `DirectoryPicker`, tray (M5).

Завершение: `Window.onCloseRequest` → `VpnController.disconnect()` + `PlaybackController.stop()`
+ `player.release()` + `mpris.stop()` + `server.stop()`; дополнительно
`Runtime.addShutdownHook` в `XrayProcessManager` (гарантия отсутствия зомби).

## 5. Сеть

- Единственный `OkHttpClient` создаётся фабрикой `HttpClientFactory` (core-vpn helper):
  - `ProxySelector` → `ProxyEndpointProvider.currentEndpoint()` → HTTP-прокси `127.0.0.1:httpPort`;
  - `DIRECT` → `Proxy.NO_PROXY`;
  - `connectionPool = ConnectionPool(10, 5, MINUTES)`;
  - `dispatcher.maxRequests = 64`, `maxRequestsPerHost = 8`;
  - протоколы `HTTP_2`, `HTTP_1_1`; `retryOnConnectionFailure(true)`.
- При смене локации: `evictAll()`, инвалидация `StreamUrlCache`, сброс `LocalStreamServer`
  upstream (новые соединения уже через новый прокси).
- `SubscriptionFetcher` не привязан намертво к текущему маршруту: попытка через активный
  прокси → fallback `Proxy.NO_PROXY` при сетевой ошибке (и наоборот в `DIRECT`-режиме,
  если прокси доступен), ровно один alternativ-повтор.
- Единый `OkHttpClient` (HTTP-прокси) передаётся во все сетевые адаптеры: InnerTube,
  `NewPipeExtractor.Downloader`, LRCLIB, YT lyrics; отдельные клиенты в обход прокси
  запрещены (FR-MUS-9).
- Аккаунт YouTube Music (M4): `GoogleAccountStore` читает cookies только из
  `EncryptedSecretStore`; `InnerTubeAuthInterceptor` добавляет `Cookie`,
  `Authorization: SAPISIDHASH <ts>_<sha1(...)>`, `X-Goog-AuthUser` к `WEB_REMIX`/`player`.
  `yt-dlp` получает временный cookies-файл `0600` на один вызов. Секреты redacted,
  не логируются (FR-ACC-7). `WEB_REMIX` дополнительно шлёт `Origin`,
  `X-YouTube-Client-Name: 67`, `X-YouTube-Client-Version`, `visitorData`; `gl`/`hl` —
  из настроек (FR-MUS-7).
- Признаки региональной блокировки `music.youtube.com` (пусто/403/заглушка при `gl=RU`)
  переводят `MusicApi` на NewPipe; `StreamResolver` всегда пробует полный каскад
  (FR-MUS-8), каждый шаг логируется безопасно.
- Запрещено: `Proxy.Type.SOCKS` в OkHttp, собственный `Dns` с системным резолвом при
  активном прокси.

## 6. Жизненный цикл Xray

```
connect(locationId)
  ├─ ensure subscription cache/current
  ├─ ports = allocate(3)                       // 3 ServerSocket(0) одновременно
  ├─ cfg = normalizer.normalize(location, ports, forceProxyAll)
  ├─ manager.stop()                            // SIGTERM→wait 3s→SIGKILL
  ├─ write cfg to $XDG_RUNTIME_DIR/prismy/xray-<rand>.json (0600)
  ├─ ProcessBuilder(xray run -c cfg) env XRAY_LOCATION_ASSET
  ├─ waitReady(http, socks, entryPort?)        // entry — только если ENTRY-SOCKS есть
  ├─ state = Running(endpoint, degraded)
  ├─ event -> OkHttp pool evict + stream cache clear
  └─ on failure -> state=Failed, fallback DIRECT, cleanup temp file
```

Наблюдение: отдельный поток/корутина читает stdout/stderr процесса (в логах — только
`host:port` и уровень), при неожиданном exit — `VpnState.Failed` и авто-fallback в `DIRECT`.
Переключение локации идемпотентно и сериализовано `Mutex`.

## 7. Воспроизведение

```
playNow(track)
  ├─ cache.find(videoId) → hit? ──► player.load("file://<root>/<relpath>")
  └─ miss
      ├─ server.ensureStarted()  (127.0.0.1:<streamPort>)
      ├─ player.load("http://127.0.0.1:<port>/stream/<videoId>")
      └─ server: upstream GET через proxied OkHttp (Range) ─┬─► mpv (chunked)
                                                             └─► tmp/<id>.part → rename
                                                                → cache.registerAutoCache(entry)
```

- `mpv` не получает URL провайдера и не знает о VPN.
- Кэширование потока: `.part` пишется только при непрерывном линейном скачивании
  `0..Content-Length`; публикация в `audio/` — только после полного непрерывного
  скачивания. Range внутри скачанного префикса отдаётся из `.part`, Range за его
  пределами (mpv иногда читает `moov`/`Cues` в конце) — pass-through без записи в кэш.
  Это исключает дыры и порчу кэша «прыжковыми» запросами mpv. `Broken pipe` при записи
  в клиентский сокет — штатная ситуация: закрывается только это соединение, фоновая
  линейная докачка не прерывается и не логируется стектрейсом (FR-STR-6).
- Recovery: `PlaybackController` слушает `MpvEvent.EndFile(ERROR)`/`time-pos` stall →
  `StreamResolver.invalidate` → `server.retarget(videoId)` → `player.seekTo(lastPos)`.
- `mpv` версия: `loadfile` args различаются до/после 0.38 — `MpvVersion` проверяется при
  старте, команды формируются version-aware.

## 7a. Reference Prism — перенесённые механики

`reference/prism` (Android) изучен как источник сетевой/доменной логики; Android-зависимости
(WebView, Room, Hilt, Media3, ExoPlayer) не переносятся. Всё ходит через наш единый
проксируемый `OkHttpClient`.

| Механика Prism | Перенос в Prismy |
|---|---|
| `visionOS` player (visitor_id, client 101, ~0.2 s, прямые URL) | `VisionOsClient`/`VisionOsStreamSource`, первый шаг резолвера |
| `DATASYNC_ID`/brand `onBehalfOfUser`, `X-Goog-PageId` | поля сессии + `InnerTubeAuthInterceptor` + контекст `WEB_REMIX` |
| аккаунтные клиенты `TV_SAMSUNG→WEB_EMBEDDED→TV_OLD→TV→WEB_REMIX` | `ClientProfiles.signedInOrder` + `SignedInPlayerSource` |
| `account/account_menu` | `GoogleAccountInfoFetcher`, имя/email аккаунта |
| `sessionInfo` VISITOR/DATASYNC | `GoogleSessionInfoFetcher` |
| `next`: вкладка `MPLY`, `timedLyricsData` (Android Music) | `YouTubeMusicLyricsProvider` + `InnerTubeLyricsTransport.syncedBrowse` |
| `VLLM` liked songs, `FEmusic_liked_playlists` | `likedTracks()`/`userPlaylists()`, `browse`/`next` |
| `like/like`/`like/removelike` | `MusicApi.setLiked`, локальные favorites в composition root |
| `PlayerJsSolver` (JS-дешифровка cipher/n) | **не перенесён** (нет JS-движка): такие ответы пропускаются, каскад идёт дальше |

## 8. Хранилище

- JDBC + тонкий слой миграций: `Migration` список (version → SQL), применяется в транзакции,
  `PRAGMA journal_mode=WAL`, `foreign_keys=ON`, `busy_timeout`.
- Репозитории — suspend-функции на `Dispatchers.IO`; UI получает `Flow` через
  `callbackFlow`/`StateFlow`-обёртки.
- Кэш: относительные пути; `last_accessed_at` обновляется при воспроизведении; LRU-вытеснение
  сортирует `pinned_offline=0` по `last_accessed_at`, удаляет файлы вне транзакции,
  затем строки; при ошибке удаления файла запись остаётся для повторной попытки.
- Миграция папки: staging-копирование с `Files.move`/`copy` в `tmp/`, прогресс через callback,
  после успеха — переиндексация и атомарная смена `cache_root` в настройках.
- При недоступном корне: `CacheManager.stats()` возвращает `freeDiskBytes=null`,
  UI-баннер; чтение кэша возвращает `null`, воспроизведение идёт онлайн.

## 9. Тексты

`CascadingLyricsRepository` пробует провайдеров по приоритету, кэширует результат в памяти
и на диске (`lyrics/<videoId>.lrc` при явных загрузках). Провайдеры не блокируют UI;
ошибки одного провайдера не прерывают каскад.

## 10. Linux

- MPRIS: `dbus-java` 5.x + native-unixsocket; регистрация сервиса
  `org.mpris.MediaPlayer2.prismy`; `Properties.Get/GetAll/Set` + `PropertiesChanged`.
  Состояние подписывается на `PlaybackController`/`MprisPlaybackState`; методы
  `Play/Pause/PlayPause/Stop/Next/Previous/Seek/SetPosition/OpenUri` (OpenUri — v1.1).
- Выбор каталога: XDG Desktop Portal `FileChooser.OpenFile` (`directory=true`) через D-Bus;
  fallback `kdialog --getexistingdirectory`/`zenity --file-selection --directory`;
  последний fallback — `JFileChooser`; всегда доступно ручное поле пути.
- Трей — M5, опционально (`StatusNotifierItem`/GTK-зависимость не тянем раньше времени).

## 11. UI (M4, план)

- `PrismyRoot`: `Scaffold` + `NavigationRail` + top bar + mini player + `NavHost`.
- Разделение: `Screen` (composable) ← `ScreenState` (immutable) ← `*ViewModel/StateHolder`
  (корутины, StateFlow) ← use-case/порты.
- Тема: `PrismyTheme(mode, seedPalette)`; палитра — из обложки (квантование доминирующих
  цветов, без внешних библиотек), `animateColorAsState` на смене трека.
- Экраны: Home, Search, Library, Offline, Album, Artist, Playlist, NowPlaying, Settings(VPN/
  Storage/Appearance/Audio), ImportVpnDialog.
- Now Playing: обложка + вкладки Queue/Lyrics; LazyColumn с автоскроллом активной строки;
  karaoke — пословная подсветка по `KaraokeWord`.
- Пилюля VPN: статус/флаг/пинг; popover: список локаций, Direct, «Импортировать happ://».

## 12. Безопасность

- `SecretStore` шифрует значения AES-256-GCM; файл `0600`; ключ — 32 случайных байта в
  отдельном файле `0600` (v1; D-Bus secrets — опционально позже).
- Redacted `toString()` — обязательный приём для моделей с секретами; покрыто тестами.
- Логи: фабрика `SafeLog` с allowlist-полями и явной маскировкой.
- Ссылки/конфиги не передаются в UI-события/аналитику; исключены crash-репорты.
- YouTube cookies/`SAPISIDHASH` — только `EncryptedSecretStore`; временный cookies-файл
  для yt-dlp `0600` удаляется сразу после вызова; redacted `toString()` покрыт тестами.
- Xray-конфиг: временный файл `0600`, удаляется в `finally` и в shutdown hook.

## 13. Конкурентность и таймауты

- UI: `Dispatchers.Main` (Compose).
- Сеть/крипта/БД: `Dispatchers.IO`; CPU-крипта — `Dispatchers.Default`.
- `VpnController` — `Mutex` на операции start/stop/switch; ping — `Semaphore(4)`.
- `PlaybackController` — `Mutex` на смену трека; prefetch — отдельная `CoroutineScope`
  (`SupervisorJob`) с ограничением 1 задача.
- Таймауты: сеть 10/20 с; старт xray 5 с; stop 3 с; пинг 5 с; mpv IPC 2 с на команду.

## 14. Ошибки

- Доменные ошибки — sealed-классы (`ImportError`, `SubscriptionError`, `VpnError`,
  `MusicError`, `LyricsError`, `AudioError`, `StorageError`, `LinuxIntegrationError`);
  UI маппит их в человеко-читаемые сообщения.
- Повторяемые операции: 1 retry для сети, без retry для 4xx (кроме 408/429).
- Ни одна ошибка не должна приводить к удалению кэша подписки или файлов пользователя.

## 15. Тестирование

- Unit: JUnit 5 + `kotlinx-coroutines-test` + `MockWebServer` + `@TempDir`.
- Крипта: синтетические векторы, сгенерированные Python-референсом (офлайн, один раз),
  коммитятся как ресурсы; Kotlin обязан расшифровать их байт-в-байт.
- TDD-порядок: тесты → реализация → прогон; интеграционные (xray/mpv) — отдельный
  Gradle-таск/профиль и ручные CLI-сценарии.
- UI: state-holder тесты; Compose UI-тесты — по возможности в M4.

## 16. ADR (зафиксированные решения)

| ID | Решение | Причина |
|---|---|---|
| ADR-1 | Track B без TUN/root | конфликты с системным VPN, безопасность, Wayland |
| ADR-2 | `Proxy.Type.HTTP` в OkHttp, socks только как запасной порт | DNS не резолвится локально, нет утечек |
| ADR-3 | mpv играет локальный stream URL, а не сеть через `--http-proxy` | кэширование в один проход, стабильный seek/Range, recovery |
| ADR-4 | Ручной DI (`AppContainer`) | прозрачность на старте, без Koin/фреймворков |
| ADR-5 | SQLite JDBC + SQL-миграции, без SQLDelight | меньше Gradle-плагинов, контроль схемы |
| ADR-6 | Compose Multiplatform (desktop) + Material 3 | требование заказчика, Skiko |
| ADR-7 | Keyring — внешний ресурс `happ/keyring.json`, v1: 2 ключа | решение пользователя; расширяемо без кода |
| ADR-8 | Python-референс вне сборки и git | секретность, воспроизводимость |
| ADR-9 | Имя `Prismy`, id `io.prismy.desktop` | решение пользователя |
| ADR-10 | `mpv`/`xray` — внешние бинарники, проверка версий | Linux-нативность, размер сборки |
| ADR-11 | MPRIS через dbus-java | штатная интеграция KDE/мультимедиа-клавиш |

## 17. Структура репозитория

```
prismy/  (корень проекта)
├─ docs/                      SPEC / ARCHITECTURE / MILESTONES
├─ gradle/                    версия-каталог и wrapper
├─ core-vpn/                  крипто, импорт, подписка, нормализация, xray, пинг
├─ core-music/                InnerTube, resolver-каскад, URL-кэш, префетч
├─ core-lyrics/               LRCLIB/YT/local, LRC-парсер
├─ core-audio/                mpv IPC, stream-сервер, очередь, recovery
├─ core-storage/              SQLite, кэш/LRU/migration, secrets, библиотека
├─ core-linux/                MPRIS, выбор папки, трей
├─ app-desktop/               Compose UI + composition root
├─ cli/                       проверочные CLI-команды (M1/M2)
└─ reference/                 (gitignored) локальные референсы, секреты — не коммитить
```

## 18. Сборка и окружение

- Gradle 9.9.4 (wrapper), Kotlin 2.5.0, JVM toolchain 21, Compose Multiplatform 1.13.0.
- M1 реализован в `:core-vpn` (крипто/importer/subscription/normalizer/xray/ping/controller)
  и проверяется через `:cli`; ключи — ресурс `happ/keyring.json`, Xray-core 26.x+
  подхватывается из `PATH`, `XRAY_BINARY` или `tools/xray/xray`.
- `gradle/gradle-daemon-jvm.properties` фиксирует daemon JVM 21; foojay-резолвер в
  `settings.gradle.kts` при необходимости скачивает JDK 21 при первом `./gradlew`.
- `scripts/gradlew-local` — опциональный путь через локальные `JAVA_HOME`/`GRADLE_USER_HOME`
  (в текущем окружении `/mnt/windisk/toolchain/jdk21` и `/mnt/windisk/gradle-home`),
  чтобы не скачивать toolchain и использовать уже прогретый кэш.
- Зависимости: OkHttp 5.5.1, kotlinx-coroutines 1.11.0, kotlinx-serialization 1.13.0,
  sqlite-jdbc 3.55.0.0, dbus-java 5.2.2, JUnit 5.14.5; `jitpack.io` — для NewPipeExtractor (M2).
