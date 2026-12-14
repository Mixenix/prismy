# Prismy

Десктопный клиент **YouTube Music** для Linux (Arch Linux, Wayland/KDE) на Kotlin +
Compose for Desktop, с встроенным **per-app VPN** по подписке Happ (`happ://`) без TUN и
без root, и с настраиваемой папкой кэша/оффлайна.

Статус: **M0–M5 приняты (Linux v1.0)**, **M6/M7 реализованы** (488 тестов): Compose for Desktop UI, локальные плейлисты, быстрый visionOS-first резолвер и prefetch, аудио-качество, живой gl/hl, автообновление VPN-подписки, локальные MPRIS-обложки, автономный Linux-пакет и установка в KDE.

Кроссплатформенность:
- **Linux:** пакет `dist/prismy-linux.tar.gz` / `scripts/install-linux.sh` (готово).
- **macOS:** `./gradlew :app-desktop:createDistributable` (или `packageDmg`); для mpv/xray:
  `brew install mpv xray` (Homebrew ищется и при запуске `.app` из Finder).
- **Windows:** `gradlew.bat :app-desktop:createDistributable` (или `packageMsi`); положите
  `mpv.exe`, `xray.exe`, `yt-dlp.exe` в `bin/` рядом с Prismy — приложение найдёт их без PATH.
  CI `.github/workflows/build.yml` собирает артефакты на Ubuntu/Windows/macOS.

Запуск десктоп-приложения:

```bash
./gradlew :app-desktop:run
```

Минимальный размер окна 1000×680, старт 1280×800. Горячие клавиши: `Space` — play/pause,
`Ctrl+K` — поиск, `Esc` — закрыть Now Playing/диалог.

Linux-пакет и установка для текущего пользователя:

```bash
./gradlew :app-desktop:packageLinuxTar
./scripts/install-linux.sh
```

Пакет: `dist/prismy-linux.tar.gz`; установка — `~/.local/opt/prismy`, runtime-бинарники
(`xray`, geo-ассеты, `yt-dlp`) — в `$XDG_DATA_HOME/prismy/bin`, плюс `.desktop` и
иконка для меню KDE. Установленное приложение работает без исходного репозитория.

## Документы

- [docs/SPEC.md](docs/SPEC.md) — требования, точные алгоритмы `happ://crypt5`/AES-GCM,
  нормализация Xray Track B, бюджеты скорости, безопасность.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — модули, порты/адаптеры, потоки данных,
  конкурентность, ADR.
- [docs/MILESTONES.md](docs/MILESTONES.md) — план M0–M5, TDD-инвентарь, критерии приёмки.

## Модули

| Модуль | Назначение |
|---|---|
| `:core-vpn` | импорт/крипто Happ, подписка, нормализация Xray, процесс xray, пинг |
| `:core-music` | InnerTube, каскадный резолв потока, URL-кэш, префетч |
| `:core-lyrics` | LRCLIB + YT Music + локальный LRC, парсер (plain/karaoke) |
| `:core-audio` | mpv JSON IPC, локальный HTTP-стример, очередь, recovery |
| `:core-storage` | SQLite, кэш/LRU/pinned, миграция папки, секреты, библиотека |
| `:core-linux` | MPRIS 2, нативный выбор каталога, трей (M5) |
| `:app-desktop` | Compose UI (M4), composition root |
| `:cli` | проверочные команды M1/M2 |

## Сборка

Требования: JDK 21 (toolchain), Gradle wrapper (входит), Linux-бинарники `xray` и `mpv`
для M1+/M2+.

```bash
cd /home/mixantax/JavaProject
./gradlew build
./gradlew test
./gradlew :app-desktop:run
```

## CLI-проверка VPN (M1)

Xray-core можно положить в `tools/xray/` (gitignored) скриптом:

```bash
scripts/fetch-xray.sh              # скачивает Xray-core 26.11.9 + geoip/geosite
scripts/fetch-ytdlp.sh             # опциональный внешний резолвер потоков (gitignored)
./gradlew :cli:installDist
CLI=cli/build/install/cli/bin/cli

$CLI import --file /path/to/happ-link.txt   # расшифровка и кэш подписки
$CLI locations                              # локации (без секретов)
$CLI check loc-1                            # старт xray → api.ipify.org → остановка
$CLI serve loc-1                            # foreground, печатает httpPort; Ctrl+C
# в другом терминале, пока serve работает:
curl -x http://127.0.0.1:<httpPort> https://api.ipify.org
$CLI stop                                   # остановить foreground serve
```

Музыкальный вертикальный срез M2 (mpv + синхронные тексты):

```bash
$CLI search "Adele Hello" --location loc-5
$CLI lyrics Ei8UnOPJX7w --location loc-5
$CLI play   Ei8UnOPJX7w --location loc-5          # mpv; Ctrl+C останавливает
# альтернативные маршруты:
$CLI search "Adele Hello" --direct
$CLI search "Adele Hello" --proxy http://127.0.0.1:<httpPort>   # к запущенному cli serve
```

Хранилище и MPRIS (M3):

```bash
$CLI download Ei8UnOPJX7w --location loc-3     # pinned: audio + cover + .lrc
$CLI cache-stats
$CLI play Ei8UnOPJX7w --direct                 # file:// из кэша, без VPN
$CLI cache-dir /path/to/cache --mode move      # move|index|empty
$CLI cache-clear auto                          # tmp — очистить временные
playerctl -p prismy status                     # если playerctl установлен
playerctl -p prismy metadata
playerctl -p prismy play-pause
```

`play` при наличии трека в кэше не запускает xray; при воспроизведении поднимается
MPRIS 2 `org.mpris.MediaPlayer2.prismy` (Status/Metadata/artUrl/Volume/Loop/Shuffle,
PlayPause/Next/Previous/Seek/SetPosition). При отсутствии `playerctl` те же свойства
доступны через `gdbus`/`busctl`.

Аккаунт и M4a (нужны реальные cookies вашего аккаунта):

```bash
$CLI auth import --file cookies.txt --location loc-3      # или --cookie-file header.txt
$CLI auth status                                          # только статус, без secrets
$CLI home --location loc-3
$CLI library --location loc-3                             # лайки и плейлисты аккаунта
$CLI like <videoId> [--off] --location loc-3              # YT Music + локальные favorites
$CLI auth logout
```

Быстрый резолвер: анонимный `visionOS` player обычно отдаёт поток за ~0.2–0.3 с и не
требует `yt-dlp`; авторизованный режим добавляет клиентов Prism и SAPISIDHASH.

Примечание: YouTube периодически отвечает `LOGIN_REQUIRED` на player-запросы с
VPN-датацентровых IP. `MusicApi` в этом случае берёт метаданные через oEmbed, а
`StreamResolver` проходит каскад до опционального `yt-dlp` (`scripts/fetch-ytdlp.sh`);
без него воспроизведение на такой ноде недоступно. Подробности — в отчёте M2.

Кэш подписки CLI: `~/.local/share/prismy/cli/` (AES-256-GCM, файлы `0600`);
xray-конфиг живёт в `$XDG_RUNTIME_DIR/prismy/` (`0600`) и удаляется при остановке.

Первый запуск скачает JDK 21 (Gradle daemon JVM criteria + foojay) и зависимости;
повторные — быстрые. Если JDK 21 уже установлен и хочется использовать локальный кэш,
используйте `scripts/gradlew-local` (переменные `PRISMY_JDK21` / `PRISMY_GRADLE_HOME`).

## Безопасность

- В репозитории нет реальных ссылок подписок, UUID, ключей провайдера и конфигов;
  локальные референсы и данные лежат в `reference/`, которая в `.gitignore`.
- Секреты не логируются; модели с секретами имеют redacted `toString()`.
- Python-референс расшифровки не входит в сборку и не вызывается в рантайме.
- v1 keyring содержит только `vdfzfoff` + `key11` (решение пользователя); остальные маркеры
  дают `ImportError.UnknownMarker`, `crypt..crypt4` — `UnsupportedCryptVersion`.
- `NewPipeExtractor` (GPLv3, JitPack) — зависимость M2; `yt-dlp` — опциональный внешний
  бинарник, не входит в дистрибутив и не коммитится (`tools/yt-dlp/`).
