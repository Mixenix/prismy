# Prismy — план этапов (M0 → M5)

Методология: **SDD → Kernel TDD → вертикальные срезы**. Каждый этап заканчивается
зелёным `./gradlew test`, отчётом (файлы/статус/команда проверки) и **паузой до
подтверждения пользователя**. Никакой код следующего этапа до подтверждения.

Окружение текущей машины: Arch Linux, Wayland/KDE, JDK 21 (скачивается Gradle при первом
запуске), Gradle 9.9.4 wrapper. Во всех командах ниже подразумевается:

```bash
cd /home/mixantax/JavaProject
./gradlew <task>                  # либо scripts/gradlew-local <task> для локального JDK/кэша
```

## M0 — SDD + скелет (ЗАВЕРШЁН, ожидает подтверждения)

**Цель:** проектные документы и компилируемый multi-module каркас со всеми моделями и
портами, без реализации.

**Deliverables:**

- `docs/SPEC.md` (точные алгоритмы Happ, нормализация, инварианты, бюджеты);
- `docs/ARCHITECTURE.md` (модули, порты/адаптеры, потоки данных, ADR);
- `docs/MILESTONES.md` (этот файл);
- `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`,
  `gradle.properties`, wrapper 9.9.4;
- модули: `:core-vpn`, `:core-music`, `:core-lyrics`, `:core-audio`, `:core-storage`,
  `:core-linux`, `:app-desktop`, `:cli`;
- доменные модели, sealed-ошибки и интерфейсы-порты (см. ARCHITECTURE §3);
- `AppContainer` (composition root, без реализаций);
- smoke-тесты моделей + redaction-тесты (17 тестов);
- `.gitignore` c `reference/`, `scripts/gradlew-local`, `README.md`.

**Acceptance (проверено):**

- `scripts/gradlew-local build` → `BUILD SUCCESSFUL`;
- `scripts/gradlew-local test` → 17 тестов, 0 failures, 0 errors;
- `scripts/gradlew-local :app-desktop:run` открывает окно «Prismy» (ручная проверка ниже);
- ни один секрет из `reference/` не скопирован в проект.

**Manual check (M0):**

```bash
cd /home/mixantax/JavaProject
scripts/gradlew-local build          # сборка всех модулей
scripts/gradlew-local test           # JUnit 5, 17 тестов
scripts/gradlew-local :app-desktop:run   # окно Prismy; закрыть окно/ Ctrl+C
```

**Gate:** ждём команду пользователя на M1. После подтверждения — M1 строго по TDD.

---

## M1 — Ядро VPN (`:core-vpn`) + CLI-проверка (ВЫПОЛНЕН, ожидает подтверждения M2)

**Цель:** импорт `happ://crypt5`, расшифровка подписки, нормализация, запуск xray,
переключение локации, смена egress IP.

**Результат M1 (2026-12-13):** `:core-vpn` — 79 тестов, `:cli` — 4 теста (всего по проекту
93, 0 падений, включая интеграционные тесты с реальным Xray-core 26.11.9). Python-векторы
(`tools/gen_happ_vectors.py`) проверены эталонным алгоритмом и успешно расшифрованы Kotlin.
CLI на живой подписке: `import` → 5 локаций; `check` меняет egress IP относительно прямого
подключения; `serve` держит xray в foreground, HTTP-прокси отдаёт трафик; `stop`/SIGINT
удаляют процесс, временный конфиг и pid-файл.

### M1.1. Криптоядро (TDD)

Порядок: сначала тесты, потом реализация.

1. `Crypt5Cipher`:
   - синтетический payload, сгенерированный Python-референсом (dev-time) с
     `vdfzfoff`-ключом и salted-layout; Kotlin расшифровывает → ожидаемый URL;
   - legacy-layout вектор;
   - оба layout'а падают → `ImportError.DecryptionFailed`;
   - неизвестный маркер → `UnknownMarker`;
   - `b64_flex`: whitespace/URL-safe/недостающий padding/неалфавитные символы;
   - `block_pair_swap`/`swap_pairs`: хвосты <4 и непарный байт.
2. `AesGcmDecryptor`:
   - **официальный публичный key02** (Happ docs): Python-вектор (key02, IV
     `kkkkkkkkkkkk`, фиксированный plaintext) → Kotlin decrypt = plaintext;
   - `key11` синтетический вектор;
   - bit-flip tag → `AEADBadTagException`-обёртка `SubscriptionError.BodyDecryptionFailed`;
   - неверный key id → ошибка.
3. Генерация векторов: `tools/gen_happ_vectors.py` (только dev, вне сборки) пишет
   `core-vpn/src/test/resources/happ/vectors/*.json`; одновременно прогоняются
   **Python-эталон и Kotlin-тест**, результаты фиксируются в отчёте M1.

### M1.2. Импорт и подписка (TDD)

4. `LinkImporter`: `crypt5`, `add`, URL-encoded обёртка, `https://`, одиночные URI,
   base64/plain списки, мусор/пустота; рекурсия `add`.
5. `SubscriptionParser`: JSON-массив Happ (с `remarks`), base64 URI-список, plain URI;
   заголовки `profile-title`/`announce` (включая `base64:`), `profile-update-interval`,
   `support-url`, `providerid`, `subscription-userinfo`.
6. `DecoyDetected`: `*.example`-домены, «ОБНОВИТЕ HAPP»/«ОБНОВИТЕ КЛЮЧ», base64-обёртка;
   проверка, что кэш подписки не перезаписан.
7. `SubscriptionFetcher` на MockWebServer: UA `Happ/4.6.0`, `Accept: */*`, retry,
   таймауты (конфигурируемые в тесте), AES-GCM-путь (тело + `encrypt-tag`).

### M1.3. Нормализатор (TDD)

8. Синтетический «провайдерский» конфиг (без реальных серверов/ключей):
   `MIXED/HTTP/ENTRY-SOCKS`, `proxy/ENTRY-*/via-entry/direct/block/LOOP-01/ENTRY-IN`,
   balancers, правила `block ::/0`, `block udp:443`, `PROXY-BAL`, `direct geosite:private`,
   `direct geosite:category-ru`, `direct geoip:ru`.
9. Тесты:
   - удалены `mixed`/`http`/`tun`; добавлены `app-socks`/`app-http` на 127.0.0.1;
   - `ENTRY-SOCKS` перевешен на `entryPort`, `users` сохранены;
   - `ENTRY-IN.servers[0]` → `127.0.0.1:entryPort`, `users` сохранены;
   - `remarks` и неизвестные поля верхнего уровня удалены;
   - balancers/routing/burstObservatory/dns сохранены;
   - `forceProxyAll=true` удаляет `direct`-правила не-приватных домен/IP, сохраняет
     `block`, `geosite:private`, `geoip:private`, сервисные `ENTRY-*`/`01-REROUTE`;
   - `forceProxyAll=false` — правила не тронуты;
   - битый/неподдерживаемый конфиг → degraded fallback с `degradedMode=true`.
10. `PortAllocator`: 3 различных свободных порта; все сокеты открыты одновременно
    (тест с инъекцией фабрики сокетов и проверкой порядка close).

### M1.4. Xray process manager + pinger (интеграция)

11. `XrayInstallation`: поиск бинарника, версия, `MissingGeoAssets`, `XRAY_LOCATION_ASSET`.
12. `XrayProcessManager`: start/ready/stop, SIGTERM→SIGKILL, temp-файл `0600` и его удаление,
    shutdown hook, отсутствие зомби (проверить `ProcessHandle`), конфиг с `geoip:` при
    отсутствии ассетов → ошибка до старта.
13. `LocationPinger`: параллельный пинг ≤4, таймаут, гарантированная очистка процессов.
14. `DefaultVpnController`: DIRECT/PROXY, переключение локации, `evictAll()`-hook,
    инвалидация stream URL (проверка через фейковые зависимости).

### M1.5. CLI-верификация

Команды:

```bash
scripts/gradlew-local :cli:installDist
cli/build/install/cli/bin/cli import --file /path/to/link.txt   # без логов секретов
cli/build/install/cli/bin/cli locations                # remarks + id
cli/build/install/cli/bin/cli check <locationId>       # поднять xray → GET api.ipify.org → остановить
cli/build/install/cli/bin/cli serve <locationId>       # foreground до Ctrl+C, печатает httpPort
# во втором терминале, пока serve жив:
curl -x http://127.0.0.1:<httpPort> https://api.ipify.org ; echo
cli/build/install/cli/bin/cli stop                     # best-effort SIGTERM по pid-файлу
```

`serve` держит процесс в foreground, чтобы `ShutdownHook` не убивал `xray` раньше
пользовательского `curl`; `check` — самодостаточный сценарий «старт → проверка IP →
остановка» для CI/ручной проверки.

**Acceptance M1:**

- все unit-тесты зелёные; Python↔Kotlin векторы совпадают;
- импорт рабочей ссылки даёт ≥1 локацию; запуск меняет egress IP; при выключенном
  системном VPN; `stop` не оставляет процессов/файлов;
- неизвестный маркер/decoy/AES-fail обрабатываются без падения и без потери кэша.

**Gate:** отчёт + пауза.

---

## M2 — Музыка + mpv + тексты (вертикальный срез) — ВЫПОЛНЕН (ожидает подтверждения M3)

**Цель:** поиск → выбор трека → воспроизведение через mpv через VPN → синхронный текст,
UI отсутствует (CLI-демо).

**Уточнения по итогам M1 (обязательны):** InnerTube-заголовки/`gl`/`hl`/`visitorData`,
NewPipe-фоллбэк при `GL: RU` для MusicApi и полный каскад резолвера, единый прокси для
NewPipe/LRCLIB, штатный `Broken pipe` в стримере, новые CLI-команды M2.4.

**Результат M2 (2026-12-13):** 237 тестов (core-vpn 79, core-music 23, core-lyrics 43,
core-audio 86, cli 4, остальные 2), 0 падений. Живая проверка: `search` через VPN,
`lyrics` (синхронные строки LRCLIB) через VPN и через `--proxy`, `play` — mpv стартует,
`time-pos` растёт, SIGINT останавливает всё без процессов/сокетов/временных файлов.
Ограничение текущей среды: Google отдаёт `LOGIN_REQUIRED` player-запросам с
VPN-датацентровых IP; каскад доходит до опционального `yt-dlp` (`tools/yt-dlp/`,
gitignored), который и обеспечил воспроизведение. NewPipe-фоллбэк реализован и покрыт
тестами, но в этой среде живого потока не дал. Также вне живого приёмочного среза M2:
полный browse-маппинг альбомов/артистов/плейлистов (best-effort), YT Music-провайдер
текстов (M4), адаптер `StreamCachePort` к диску (M3).

### M2.1. `:core-lyrics` (TDD)

1. `LrcParser`:
   - обычный LRC: `[mm:ss.xx]`, несколько меток на строке, сортировка, CRLF, пустые строки;
   - метаданные `[ar:]`, `[ti:]`, `[offset:]` (сдвиг применяется к стартам);
   - enhanced/karaoke `<mm:ss.xx>`: слова, границы `endMs` из следующего слова/строки,
     строка считается synced; смешанные форматы;
   - невалидные строки игнорируются, но не ломают документ;
   - `Lyrics.hasKaraoke`.
2. `CascadingLyricsRepository`: LRCLIB → YT → local; провайдер упал → следующий; кэш.

### M2.2. `:core-music` (TDD + интеграция)

3. `StreamUrlCache`: TTL `expire−5min`, инвалидация, evict.
4. `CascadingStreamResolver` на MockWebServer/фейках:
   - ANDROID_VR успех → источник VR;
   - VR 403/`signatureCipher` → ANDROID_MUSIC → IOS;
   - все InnerTube упали → NewPipe (fake `StreamResolver`-адаптер);
   - все упали → `AllStreamSourcesExhausted`;
   - выбор `audio/webm` Opus 128–160 kbps vs AAC согласно качеству.
5. `InnerTubeMusicApi`: маппинг search/suggestions/browse/next (JSON-фикстуры, без сети).
6. `TrackPrefetcher`: порог 70 % и 20 с; повторный вызов не дублирует работу; при
   инвалидации прокси кэш сброшен.

### M2.3. `:core-audio` (TDD + интеграция)

7. `PlaybackQueue` (TDD): next/prev на границах, repeat ONE/ALL, shuffle с
   детерминированным seed, история, удаление текущего, пустая очередь.
8. `MpvIpcClient` (unit на Mock UNIX-сокете): JSON-команды, события, version-aware `loadfile`.
9. `LocalStreamServer`: Range-запросы (`bytes=a-b`, head, invalid range), атомарная запись
   `.part`→rename, 403→перерезолв→продолжение с offset, отмена.
10. `PlaybackController` recovery: EOF/403 до конца → seek на last-pos, не next; смена
    локации во время трека.

### M2.4. CLI-демо

```bash
CLI=cli/build/install/cli/bin/cli
$CLI search "artist track" --location loc-1     # поиск (VPN поднимается внутри процесса)
$CLI play <videoId> --location loc-1            # резолв → stream-сервер → mpv, затем чистый shutdown
$CLI lyrics <videoId> --location loc-1          # синхронные строки по позиции

# режимы маршрута (взаимоисключающие):
#   --location <id>  поднять xray внутри процесса и погасить по выходу
#   --direct         без VPN
#   --proxy http://127.0.0.1:<port>  подключиться к уже запущенному `cli serve`
```

`search`/`play`/`lyrics` не зависят от `cli serve`, если задан `--location`/`--direct`;
при `--proxy` переиспользуется внешний xray. По завершении mpv/xray/сокеты уничтожаются.

**Acceptance M2:** при выключенном системном VPN трек играет через локацию; текст
синхронизируется; префетч следующего трека не мешает UI/CLI; recovery при 403 сохраняет
позицию.

**Gate:** отчёт + пауза.

---

## M3 — Хранилище, каталог кэша, MPRIS — ПРИНЯТ

### M3.1. `:core-storage` (TDD)

1. `Database` + миграции: пустая БД → v1, повторный запуск идемпотентен, несовместимая
   версия → понятная ошибка.
2. `CacheManager`:
   - LRU-вытеснение до лимита: удаляются только `pinned=false`, самые старые по
     `lastAccessedAt`;
   - pinned не удаляются никогда; `unpin` возвращает трек в LRU;
   - `touch` обновляет `lastAccessedAt`;
   - битые/отсутствующие файлы: запись остаётся/помечается, приложение не падает;
   - `clearAutoCache` не трогает pinned; `clearTemporaryFiles` чистит `tmp/`.
3. `CacheDirectoryProvider`: 
   - недоступный корень → `CacheRootUnavailable`, БД не чистится;
   - `MOVE_EXISTING` (прогресс, файлы на месте, пути относительны);
   - `INDEX_EXISTING` (файлы уже в новой папке индексируются);
   - `START_EMPTY`;
   - ошибка копирования → `Failure`, старый корень сохраняется.
4. `EncryptedSecretStore`: AES-256-GCM round-trip, wrong key → ошибка, файл `0600`,
   master-key `0600`.
5. `MusicLibraryRepository`: favorites/playlists/history/recordPlay.
6. Подготовка секретов аккаунта: универсальный `EncryptedSecretStore` для Happ и будущих
   cookies YouTube Music; cookies/`SAPISIDHASH` — только в нём (FR-ACC-7). Полная
   авторизация и UI — M4.

### M3.2. `:core-linux` (интеграция)

6. MPRIS: регистрация сервиса, `Properties.Get/GetAll`, сигнал `PropertiesChanged`,
   методы Play/Pause/Next/Previous/Seek/SetPosition/Volume; LoopStatus↔RepeatMode.
7. `DirectoryPicker`: portal → kdialog/zenity → Swing fallback (тест доступности,
   ручная проверка в KDE).

### M3.3. Проверка

```bash
# скачать трек, выключить сеть, воспроизвести из выбранной папки
cli download <videoId> && cli play <videoId>   # file:// путь, без VPN
playerctl -p prismy status
playerctl -p prismy metadata
playerctl -p prismy play-pause
```

**Результат M3 (2026-12-13):** 349 тестов по проекту (core-storage 69, core-linux 37,
cli 9, core-music 26, core-audio 86, core-lyrics 43, core-vpn 79), 0 падений.
Живая проверка: `download` скачал pinned audio/cover/.lrc (4.7 MiB), `play --direct`
сыграл из кэша через `file://` без запуска xray; MPRIS отдал `Playing`/`Hello`/`Adele`/
`file://`-обложку/`Volume`, `play-pause` переключил в `Paused`; SIGINT очистил процессы,
mpv-сокет и MPRIS-имя. Все три режима миграции (`move`, `index`, `empty`) и
недоступный target проверены; `index` теперь сохраняет title/artist известных записей.

**Ограничения M3:** `playerctl` в системе отсутствовал — проверено локально собранным
`playerctl 2.4.1` из Arch-пакета (не установлен в систему); реальный KDE-портал выбора
папки проверен тестами на fake-портале, ручной GUI-тест остаётся; MPRIS `Rate` фиксирован
1.0, `OpenUri`/`Quit` не реализованы; аккаунт Google — только зашифрованное хранилище
секретов (M4). `START_EMPTY` сохраняет pinned-записи в БД (файлы в старой папке
не трогаются), поэтому до повторного скачивания такие записи недоступны оффлайн.

**Acceptance M3:** оффлайн-плейбек из выбранной папки; `playerctl` управляет; отключение
диска не роняет приложение; миграция кэша работает во всех 3 режимах; секреты на диске
зашифрованы.

**Gate:** отчёт + пауза.

---

## M4a — Аккаунт YouTube Music, полный browse/next, YT-тексты, оффлайн-загрузки — ПРИНЯТ

**Статус:** реализован по TDD с опорой на `reference/prism`; после M4a — отдельная
приёмка и СТОП перед M4b.

1. **Аккаунт (`:core-music` + `SecretStore`)**: парсер `Cookie`-строки и Netscape
   `cookies.txt`; `SapisidHashSigner`; `GoogleAccountStore` поверх `EncryptedSecretStore`
   со статусами `Anonymous`/`Authenticated`/`SessionExpired`; `InnerTubeAuthInterceptor`
   (`Cookie`, `Authorization: SAPISIDHASH`, `X-Goog-AuthUser`) для `WEB_REMIX`/`player`;
   401/`LOGIN_REQUIRED` → `SessionExpired` + чистый анонимный fallback; cookies для
   `yt-dlp` — временный файл `0600`, удаление в `finally`; redaction секретов.
2. **Полный InnerTube browse/next**: Home/Quick Picks/персональные рекомендации; Likes
   (`FEmusic_liked_videos`); User Playlists (`FEmusic_liked_playlists`); Album/Artist/
   Playlist; `next` (Up Next/радио); like/unlike с синхронизацией локальных `favorites`.
3. **`:core-lyrics`**: `YouTubeMusicLyricsProvider` через `next` → вкладка Lyrics → `browse`;
   фоллбэк после LRCLIB и перед/вместе с локальным `.lrc`.
4. **`:core-storage`**: `OfflineDownloadManager` — очередь трека/альбома/плейлиста,
   `StateFlow` прогресса, отмена, pinned audio+cover+`.lrc`.
5. **CLI**: `auth import --file <cookies.txt>`/`--cookie-file <header.txt>`,
   `auth status`, `auth logout`; `home --location`, `library --location`;
   `play` с аккаунтом показывает источник каскада и время старта.

**Результат M4a (2026-12-13):** 406 тестов (core-vpn 79, core-music 51, core-lyrics 61,
core-audio 86, core-linux 37, core-storage 83, cli 9), 0 падений; шапки статуса и
reference-раздел обновлены. Живая проверка: `auth import --file` (синтетические cookies)
через VPN → `Authenticated`, секрет лежит только в `secrets.bin` (0600, без plaintext),
`auth logout` → `Anonymous`; `home --location` отдаёт реальные персональные полки;
`play` некэшированного трека — `INNERTUBE_VISIONOS` за **235–248 мс**, mpv играет без
`yt-dlp`; `library` в анонимном режиме корректно требует аккаунт. Оффлайн-менеджер
покрыт 11 тестами. Живая проверка с реальными cookies, `library`/like и синхронных
YT-текстов с аккаунтом — на стороне владельца (нужны его cookies).

**Ключевые находки reference Prism:** visionOS player с visitor_id и client 101 (~0.2 с,
прямые URL) — первый шаг; аккаунтные клиенты `TV_SAMSUNG → WEB_EMBEDDED → TV_OLD → TV →
WEB_REMIX`; `DATASYNC_ID` brand-аккаунта → `onBehalfOfUser` + `X-Goog-PageId`;
`sessionInfo` (VISITOR_DATA/DATASYNC_ID); `account/account_menu`; liked songs через
`VLLM`, аккаунтные плейлисты `FEmusic_liked_playlists` + continuation; lyrics-вкладка
`MPLY` и `timedLyricsData` только у Android Music; `PlayerJsSolver` не переносим
(нет JS-движка) — cipher/n-ответы пропускаются.

**Acceptance M4a:** импорт cookies → статус Authenticated; `home`/`library` отдают
персональные данные; `player` с auth обходит `LOGIN_REQUIRED` (или честно помечает
SessionExpired); `like/unlike` синхронизирует локальные favorites; YT-тексты работают как
фоллбэк; оффлайн-загрузка очереди с прогрессом/отменой; секреты не в логах.

**Gate:** отчёт + пауза.

---

## M4b — Compose Desktop UI в стиле Prism + AppContainer — ВЫПОЛНЕН

**Статус:** реализован; после приёмки — отдельный commit и M5. UI проверен на Wayland/XWayland:
окно 1280×800 открывается, MPRIS-имя регистрируется на всё время жизни, SIGTERM/закрытие
не оставляют xray/mpv/сокетов.

1. Тема/палитра: Dark/AMOLED/Light; извлечение доминирующих цветов обложки; анимированный
   градиентный фон; `PrismyTheme`.
2. Каркас: `NavigationRail` (Главная/Поиск/Библиотека/Оффлайн/Настройки), top bar с поиском
   и VPN-пилюлей, mini player, `NavHost`.
3. Экраны: Home (quick picks/недавнее), Search (suggestions/фильтры), Library (лайки,
   плейлисты), Offline (pinned/загрузки), Album/Artist/Playlist, Now Playing (обложка +
   очередь + текст с автоскроллом/karaoke/seek), Settings (VPN/Storage/Appearance/Audio),
   Import VPN dialog (вставка из буфера, автодетект, ошибки UnknownMarker/Decoy).
4. `AppContainer`: полное связывание модулей (VPN/музыка/аудио/тексты/хранилище/MPRIS),
   постоянно работающий MPRIS (вне CLI-процесса), настройки аккаунта/кэша.
5. State holders + тесты (без Compose UI): загрузка/main-thread запрет, debounce поиска 120 мс.
6. Упаковка: `:app-desktop:run`; ручной чек-лист UI.

**Результат M4b (2026-12-13):** 450 тестов (app-desktop 39, core-vpn 82, core-music 53,
core-lyrics 61, core-audio 86, core-linux 37, core-storage 83, cli 9), 0 падений;
`./gradlew clean build` — BUILD SUCCESSFUL. Живая проверка: окно 1280×800 на Wayland
(XWayland/Skiko) открывается, навигация/тема/пустые состояния отрисованы; MPRIS
`org.mpris.MediaPlayer2.prismy` зарегистрирован постоянно; SIGTERM завершил приложение
без mpv/xray/сокетов, MPRIS-имя снято. Полный UI-чек-лист — в отчёте M4b.

**Исправления после живой проверки (2026-12-13):**
- `:app-desktop:run` теперь имеет `workingDir = rootProject.projectDir` и системное свойство
  `prismy.projectDir`; `XrayInstallationResolver` и `YtDlpSource.locate` ищут
  setting/`XRAY_BINARY`/`PATH` → `./tools` → `../tools` → `$XDG_DATA_HOME/prismy/bin`.
  Живой запуск из `scripts/gradlew-local`: cwd корня проекта,
  `xray=/…/tools/xray/xray`, assets рядом, `yt-dlp=/…/tools/yt-dlp/yt-dlp`, Xray 26.11.9.
- Модальные окна VPN/аккаунта/кэша — in-window слой (scrim и карточка — соседи в `Box`,
  без `DialogWindow`/Popup); карточка перехватывает клики, чтобы кнопки не проваливались
  в scrim. Черновики живут в `AppState` (`ImportDrafts` на `StateFlow<String>`), основные
  поля — стандартные `OutlinedTextField(value, onValueChange)`, высота `heightIn`, `maxLines=4`;
  кастомного `onPreviewKeyEvent`/`OutputTransformation` в них больше нет. В обоих полях
  импорта есть «Вставить из буфера»/«Очистить»; чтение буфера — `DesktopClipboard`
  (AWT string/best text flavor → `wl-paste` → Klipper `qdbus6`) с пользовательской ошибкой,
  без логирования содержимого. VPN также импортируется из файла через kdialog/zenity/AWT picker.
- AccountDialog: открытие/закрытие идёт через `AccountSessionController`; повторный клик
  по бейджу не вызывает `logout` (выход — только явная кнопка), тест
  `AccountDialogSessionTest` проверяет сохранение `Authenticated`.
- В `:app-desktop` включён `kotlin.serialization`; `AppSubscriptionCacheTest` реально
  сохраняет/читает подписку через `EncryptedSecretStore`, сгенерирован
  `AppSubscriptionCache$Payload$$serializer`.
- Тема: нейтральный графит `#0B0B0E`/`#141419`/`#1C1C23`/`#2A2A35`, AMOLED `#000000`/`#101014`,
  белый акцент `#F5F5F7`, серый `#A1A1AA`, красный индикатор `#FF4E45`; динамическая палитра
  зажимается по WCAG AA. Глобальный `LocalContentColor = onBackground` устраняет чёрный
  текст на тёмном фоне, snackbar — `#22222B` с белым текстом. Чистый build без warnings,
  `scripts/gradlew-local test` — 450 тестов.

**Acceptance M4b:** приложение запускается, поиск/воспроизведение/текст/очередь работают
в UI; VPN-пилюля переключает локации; настройки меняют папку кэша; тема/палитра меняются
от обложки; MPRIS доступен постоянно; нет фризов UI; секреты не утекают в логи.

**Gate:** отчёт + пауза.

**Результат M4b:** принят пользователем; локальный коммит `fe5043c` (без push).

---

## M5 — Полировка, аудит, упаковка — ПРИНЯТ (Linux v1.0)

1. Автообновление подписки по `profile-update-interval` (фон, без UI-блокировки); ручное
   «обновить»; истёкший UUID → `KeyExpired`, без вечного retry.
2. Аудит логов: grep по ссылке/UUID/`encrypt-tag`/stream URL; отчёт «0 совпадений»;
   проверка redaction-тестов.
3. Обработка краевых случаев: диск отключён, xray отсутствует, geo-ассеты отсутствуют,
   mpv старый, Wayland-порталы недоступны.
4. Сборка `packageDistributionForCurrentOS` (AppImage/tar.gz/deb), проверка запуска
   из пакета, иконка/desktop-файл, права файлов.
5. Финальный прогон всех тестов + интеграционные сценарии; обновление docs.

**Результат M5 (2026-12-14):**
- 465 тестов, 0 падений; `scripts/gradlew-local clean build` — BUILD SUCCESSFUL без warnings.
- Исправления после проверки пакета: в `nativeDistributions` добавлены `jdk.httpserver`,
  `java.net.http`, `jdk.crypto.*`, `java.logging`, `java.instrument`; задача `verifyRuntime`
  запускает упакованный `runtime/bin/java` и проверяет HttpServer на свободном порту, SQLite,
  ChaCha20-Poly1305/AES-GCM, UnixDomainSocketAddress и `DefaultLocalStreamServer.start()`.
  Приложение больше не падает с `NoClassDefFoundError: com/sun/net/httpserver/HttpServer`.
- Старт: `Main` сначала ждёт `container.start()` (восстановление VPN), затем
  `appState.initialize()`; `AppState.observeVpn` перезагружает Home/Library при переходе в
  `VpnState.Running`, если они пусты/в ошибке. Тест с задержкой — `VpnStartupReloadTest`.
- Плейлисты: `normalizePlaylistBrowseId` добавляет `VL` для `PL…`, `OLAK5uy_…`, `LM`, `RD…`
  и не дублирует `VL`; парсер двухколоночной страницы читает header/shelf.
- Текстовые поля: общий `ShortcutTextField`/`textEditingShortcuts` с `TextFieldValue`
  обрабатывает физические Ctrl+A/C/V/X (RU/EN), не перехватывая обычный ввод.
- UI E2E: `PrismyUserFlowUiTest` (Compose headless) проверяет Pill-actions, клики внутри
  ModalLayer, все типы LyricsPanel, playlist id, Ctrl+A-модификатор и delayed VPN reload.
- Пакет переустановлен в `~/.local/opt/prismy`, `runtime/bin/java` присутствует,
  `prismy.desktop`/иконка в меню KDE; установленный бинарник запущен вне Gradle,
  MPRIS активен, после SIGTERM нет зомби.
- visionOS-first резолвер (уже стоял первым) подтверждён тестами приоритета и fallback на
  аккаунт; `DefaultTrackPrefetcher` подключён в `AppContainer` и вызывается на 70%/за 20 с
  до конца; качество из Settings доходит до `StreamResolver` и stream-сервера.
- mpv: `--cache-pause-initial=no`, `--demuxer-readahead-secs=20`; локальный HTTP-сервер
  отдаёт чанки с flush.
- Локальные плейлисты: создание/переименование/удаление/добавление текущего трека в UI.
- gl/hl применяются без перезапуска (общий mutable `MusicClientSettings`, Home обновляется);
  Force Proxy All меняет `NormalizationOptions` и мягко переподключает активную локацию.
- Фоновое автообновление подписки по `profile-update-interval`; `KeyExpired` (HTTP 401/403/410)
  показывает баннер «Ключ подписки истёк» без вечного retry.
- `slf4j-nop` подключён; в собранном пакете предупреждения SLF4J нет.
- MPRIS artUrl — только локальный `file://` из `covers/<id>.*`; сетевые обложки сохраняются
  через проксируемый загрузчик. Локальный пакет запущен вне Gradle, MPRIS зарегистрирован,
  после выхода нет зомби `mpv`/`xray`.
- Linux-пакет: `app-desktop:createDistributable` + `packageLinuxTar`, артефакт
  `dist/prismy-linux.tar.gz`; иконка 512×512 и `scripts/install-linux.sh` устанавливают
  приложение в `~/.local/opt/prismy`, xray/geo/yt-dlp в `$XDG_DATA_HOME/prismy/bin`,
  создают `prismy.desktop` и иконку для меню KDE.
- Аудит: в tracked-файлах нет реальных секретов (только synthetic test fixtures);
  `secrets.bin`/`master.key` — `0600`, runtime dir — `0700`, MPRIS socket — `0600`;
  локальные тестовые `cookies.txt`/`vpntmp.txt` удалены и добавлены в `.gitignore`.
- Ограничение: финальная живая проверка UI-плейлистов/автообновления за пользователем;
  финальный commit M5 — после проверки.

**Acceptance M5:** пакет устанавливается и запускается; критерии §14 SPEC выполнены;
финальный отчёт.

---

## M6 — Кроссплатформенность (Windows + macOS) и GitHub Actions — ВЫПОЛНЕН (ожидает проверки)

1. `core-platform`: `OperatingSystem`, `FilePermissions` (POSIX/ACL), тесты.
2. `AppPaths`: Linux XDG, macOS Application Support/Caches + короткий `/tmp/prismy-<user>`,
   Windows APPDATA/LOCALAPPDATA/TEMP; тесты путей.
3. Права owner-only через единый helper в секретах, xray-временном конфиге, cookies-файле,
   runtime/data каталогах; Windows ACL + fallback.
4. Поиск `xray`/`mpv`/`yt-dlp`: `.exe`, Homebrew `/opt/homebrew/bin` и `/usr/local/bin`,
   `File.pathSeparator`, app-resources/bin и per-user `dataDir/bin`.
5. `NamedPipeMpvIpcClient` для Windows и выбор Unix/NamedPipe по ОС; тесты выбора транспорта.
6. MPRIS: `DefaultMprisService` только Linux, `NoOpMprisService` на других ОС.
7. Platform directory/file pickers, file-manager (`xdg-open`/`open`/`explorer`), Cmd/⌘
   шорткаты на macOS, AWT clipboard на Win/mac.
8. Иконки `.ico`/`.icns`, `nativeDistributions` для Linux/macOS/Windows; CI workflow
   Ubuntu/Windows/macOS, тесты, дистрибутивы, packaged-runtime probe, artifacts/release.
9. Итог: 471 тест, 0 падений; Linux package/jlink проверка зелёные.

**Результат M6 (2026-12-14):** реализован слой Windows/macOS; Linux-функциональность не
изменена. Полный live-прогон Windows/macOS в этом окружении невозможен — CI-workflow
подготовлен; Windows named-pipe и ACL требуют проверки на соответствующих runners.
**Commit M6 — после проверки.**

---

## M7 — Скорость, вход, оффлайн, Plasma Overdose — ВЫПОЛНЕН (ожидает проверки)

1. `verifyRuntime` переведён на кроссплатформенный Kotlin Gradle-код без `bash`:
   Linux/macOS/Windows layouts, packaged `java`, проверка модулей, SQLite/JCA/socket и
   `RuntimeProbe`/`DefaultLocalStreamServer.start()`.
2. CI: `setup-java@v5`, `test --continue`, failure-логи jpackage; отдельная release-job
   (`needs: build`, tags `v*`, `contents: write`, действия артефактов + softprops/action-gh-release).
3. Стриминг:
   - `GooglevideoStreamInterceptor`: GET→POST `[0x78,0]`, `rn`, `range` в query,
     `Accept-Encoding: identity`, visionOS/web UA, Origin/Referer, 416 при `start>=clen`,
     повторные 403/5xx с паузами 300/900 мс;
   - `CascadingStreamResolver`: дедупликация `inflight` по `videoId`, 30-мин backoff
     источника после bot check;
   - `DefaultTrackPrefetcher` прогревает next/afterNext после старта; mpv flags
     `cache-secs=10`, `demuxer-lavf-probesize=32768`, `analyzeduration=0.5`.
4. Аккаунт: `clearHistory()` при logout/import; Home/Library/Recent перезагружаются;
   Firefox cookie import (копия `cookies.sqlite` 0600, чтение SQLite, удаление в finally),
   кнопки «Открыть music.youtube.com» / «Подхватить вход из Firefox»; cookies.txt остаётся.
5. Автокэш/оффлайн: `CacheManager.autoCache()`, раздельные Auto/Pinned, тумблер автокэша
   реально отключает запись через `StreamCachePort`, вкладки «Все/Скачанные/Автокэш»,
   Pin автокэшированного трека, «Очистить автокэш», оффлайн-режим (сеть/VPN-запросы Home
   отключаются; воспроизведение из локального кэша).
6. Тема `PLASMA_OVERDOSE`: `#090C12/#111724/#161E2E`, циан `#00D4FF/#38BDF8`,
   читаемый текст `#F1F5FF/#8FA3BF`, динамическая палитра с WCAG-контрастом; тема по
   умолчанию; DARK/AMOLED/LIGHT сохранены.

**Результат M7 (актуально):** 488 тестов, 0 падений.
- `verifyRuntime`: `release`/`MODULES`, `--limit-modules` на текущем JDK + упакованные jars;
  без `bash` и без копирования `java`.
- Autocache: `CacheManagerStreamCacheAdapter` публикует завершённый поток в `audio/` +
  `cache_entries` (copy), `clen` fallback, reactive refresh через cache listener;
  `releaseCompletedParts()` вызывается при смене трека и удаляет `.part`; интеграционный
  тест переживает перезапуск и проверяет удаление `.part` без stop сервера.
  Найденная живая причина пустого `audio/`: `DefaultLocalStreamServer` создавался без
  `cache = cachePort` (NoOpStreamCachePort), поэтому `onCompleted` никогда не вызывался;
  теперь адаптер передаётся в сервер. Добавлен безопасный лог
  `prismy-autocache: videoId=... bytes=... enabled=... result=published|skipped:<reason>`.
- Browser: Firefox/Zen/LibreWolf/Flatpak/Snap/macOS/Windows paths; Chromium через
  `yt-dlp --cookies-from-browser` с temp `0600`, `--proxy` активного HTTP-порта VPN и
  удалением; UI выбора браузера.
- Streaming: полноценный 1-МБ `ChunkedBody` c double-buffer prefetch (MockWebServer test),
  resolver dedup/backoff, mpv tuning; chunkClient подключён к `GooglevideoStreamInterceptor`
  в AppContainer; `PlaybackYieldGate` (8 с, 150 мс) подключён к prefetcher/playback.
  320-КБ `.part` прогрев следующего трека остаётся ограничением (реализованы URL-prefetch
  и yield-gate).
- Home: continuation + `FEmusic_explore`, Quick Picks `musicShelfRenderer`; mood-чипы
  хранят `browseId`/`params` и делают реальный `browse`; переключатель «Для вас / Обзор и
  новинки» переключает `FEmusic_home` / `FEmusic_explore`; повторный клик сбрасывает чип.
- Plasma Overdose: пастельная лавандово-розовая светлая тема, индиго-рамки/текст,
  ретро-углы; DARK/AMOLED/LIGHT не изменены.
Commit M7 — после проверки.

---

## Сводка TDD-ядра по этапам

| Ядро | Этап | Кол-во тест-кейсов (ориентир) |
|---|---|---|
| crypt5 + RSA + ChaCha20 + b64_flex | M1 | 15–20 (факт: 26 crypto-тестов) |
| AES-128-GCM (key02, key11) | M1 | 6–8 |
| LinkImporter/SubscriptionParser/Decoy | M1 | 15–20 |
| ConfigNormalizer (ENTRY-SOCKS/forceProxyAll/degraded) | M1 | 15–20 |
| XrayProcessManager/Pinger | M1 | 6–10 (интеграционные) |
| LrcParser (plain + enhanced) | M2 | 12–16 |
| StreamResolver-каскад + URL-кэш + префетч | M2 | 10–14 |
| PlaybackQueue | M2 | 10–14 |
| LocalStreamServer (Range/atomic/recovery) | M2 | 8–12 |
| CacheManager LRU/Pinned/Migration | M3 | 15–20 |
| EncryptedSecretStore | M3 | 5–8 |
| MPRIS | M3 | интеграционные, playerctl |

## Риски

| Риск | Митигация |
|---|---|
| YouTube anti-bot меняет требования к InnerTube | каскад (InnerTube→NewPipe→yt-dlp), cookies.txt, изоляция резолвера |
| Неполный keyring (v1: 2 ключа) | явная ошибка UnknownMarker, расширение ресурса |
| Сложные провайдерские цепочки | degraded fallback, тесты на синтетической структуре |
| Нет `xray`/`mpv`/geo-ассетов в системе | ранние проверки и понятные ошибки, инструкции |
| Wayland-порталы/выбор папки | fallback kdialog/zenity/Swing + ручной путь |
| Лимит диска 4.1 ГБ на `/` (кэш Gradle вынесен на `/mnt/windisk`) | `GRADLE_USER_HOME` вне системного раздела |
