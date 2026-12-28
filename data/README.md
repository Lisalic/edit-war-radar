# Recordings

`demo.jsonl` is made up: five edits to one article by "Alice", "Bob" and "Base". It gives three undos and one alert.

Make a real recording with `scripts/run.sh record data/today.jsonl.gz 600` (ten minutes). It holds the public events of
[Wikimedia EventStreams](https://wikitech.wikimedia.org/wiki/Event_Platform/EventStreams_HTTP_Service), with user names
and edit summaries as published there. Everything else in this folder is ignored by git, and so are such recordings.

A recording has one JSON event per line, optionally after its time of arrival (`<milliseconds><tab><json>`), as
`.jsonl` or `.jsonl.gz`.
