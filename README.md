# Edit-War Radar

Edit-War Radar is a Java/JavaFX desktop app that consumes Wikimedia EventStreams, detects reverts and edit wars with an embedded Kafka Streams topology, and displays the active disputes across all Wikipedias.

![Main window: list of disputed articles on the left, details of one dispute on the right](docs/screenshots/main-window.png)

## Download & Install

Prebuilt packages are on the [releases page](https://github.com/Lisalic/edit-war-radar/releases). They include a Java runtime. No Wikipedia account or API key is required.

| System | File | How to open it |
| --- | --- | --- |
| macOS, Apple silicon | `Edit-War-Radar-macOS-Apple-Silicon.dmg` | Open it and drag Edit-War Radar to Applications |
| macOS, Intel | `Edit-War-Radar-macOS-Intel.dmg` | Open it and drag Edit-War Radar to Applications |
| Windows | `Edit-War-Radar-Windows.zip` | Extract everything, then open `Edit-War Radar.exe` |
| Linux (x64) | `Edit-War-Radar-Linux.tar.gz` | Extract it, then run `bin/Edit-War Radar` |

The packages are unsigned, so the operating system warns on first launch:

- **macOS:** try to open the app once, then go to **System Settings > Privacy & Security** and choose **Open Anyway**.
- **Windows:** choose **More info**, then **Run anyway**.

On first launch the app backfills the prior 24 hours via the MediaWiki API. It stays within the limit of 10 requests per minute for anonymous clients, so the list takes a while to fill.

## Detection & UI

An article is flagged as an edit war when, within a 24-hour window, either:

- two editors revert each other at least 3 times in total, with at least one revert in each direction, or
- one editor makes at least 4 reverts of other editors.

Self-reverts and reverts by or of bots are excluded.

Selecting an article shows the editors involved, a timeline, and every revert with its edit summary and a link to the diff. The **More** menu exports the list as CSV and opens recordings.

## Architecture

```mermaid
flowchart LR
    S[Wikimedia EventStreams] --> P[Parse]
    A[MediaWiki API] -- page histories, backfill --> P
    P --> H[Detect reverts] --> W[24-hour windows] --> B[Board] --> U[Window]
```

1. **Ingest:** one server-sent events connection receives new revisions and tag changes, and resumes from its last position after a disconnect.
2. **Revert detection:** reverts are identified by MediaWiki tags, by content hashes that match an earlier revision, and by edit summaries.
3. **History lookup:** page histories are fetched from the MediaWiki API when needed to determine who was reverted, with the most disputed articles first.
4. **Windowing:** a [Kafka Streams](https://kafka.apache.org/documentation/streams/) topology counts reverts per editor pair and per editor in sliding 24-hour windows.

The desktop app runs the topology in-process through Kafka's `TopologyTestDriver`, without a broker. The same topology can also run against an external Kafka broker.

Application data is stored locally:

| System | Folder |
| --- | --- |
| macOS | `~/Library/Application Support/Edit-War Radar` |
| Windows | `%LOCALAPPDATA%\Edit-War Radar` |
| Linux | `~/.local/share/edit-war-radar` |

## Benchmarks

Results of one 24-hour live run of the headless engine on a Linux server in December 2026:

| Metric | Result |
| --- | --- |
| Revert recall, English articles (against MediaWiki revert tags, self-reverts excluded) | 3,798 of 3,800, plus 7 undetermined |
| Latency from edit to live alert (149 alerts) | median 2.9 s, p90 8.2 s, max 19 min |
| Reverts detected more than 10 minutes after the edit | 587 of 10,451 |
| Errors, refused API requests, stream gaps | 0 |
| Peak process memory | 367 MB |

## Development

Requirements: **JDK 21**, **Maven** and **Python 3**. Set `JAVA_HOME` if Maven selects a different Java version. Linux also needs GTK 3 and libXtst (`libgtk-3-0` and `libxtst6` on Ubuntu).

```bash
python3 scripts/desktop.py                       # run from source
python3 scripts/desktop.py --test                # tests
python3 scripts/desktop.py --window-check DIR    # drive the real window with invented articles
python3 scripts/desktop.py --smoke               # check against the live feed
python3 scripts/desktop.py --package             # make the app
```

| Package | Responsibility |
| --- | --- |
| `editwar.detect` | Revert detection and the Kafka Streams topology |
| `editwar.ingest` | Live stream client and recordings |
| `editwar.radar` | Live engine: backfill, page histories, API rate limiting, dispute list |
| `editwar.desktop` | JavaFX UI |
| `editwar.kafka`, `editwar.report` | Broker-backed pipeline and its output files and reports |

Report bugs under [Issues](https://github.com/Lisalic/edit-war-radar/issues), including the operating system and steps to reproduce.

<details>
<summary>More screenshots</summary>

Every revert in one dispute:

![Dispute details scrolled to the full list of reverts](docs/screenshots/every-undo.png)

Dark mode:

![Main window in dark mode](docs/screenshots/dark.png)

</details>

## License

[MIT](LICENSE). The bundled fonts, Inter and JetBrains Mono, are licensed under the [SIL Open Font License](src/main/resources/fonts), and the Hebrew and Arabic letters used on Linux come from [DejaVu Sans](src/main/resources/fonts/DejaVu-LICENSE.txt). This project is not affiliated with the Wikimedia Foundation.
