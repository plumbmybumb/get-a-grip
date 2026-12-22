# Backup file, version 1

A person's data as one text file, the same on iPhone and Android. The code is
`Shared/Engine/Backup*.swift` and its twin `android/engine/.../Backup*.kt`: a writer, a
reader and one table of fields that both use. `Fixtures/backup/` holds the two together.

## The file

UTF-8, one JSON object per line, `.jsonl`. Every line has a `type`.

1. A header.
2. The rows, one per line: routines, workouts, maxes, critical force tests, each kind by the
   date it was made, started or recorded, then by id. Both are compared as the file spells
   them: whole milliseconds, and the id's upper-case letters and digits from left to right. A
   reader takes them in any order.
3. The counts.

```
{"bodyMassKg":68.45,"exportedAt":1766300000123,"profileName":"Ann","type":"backup","version":1}
{"durationSeconds":0,"edgeMM":20,"fingersRaw":"IMRL","id":"…","kg":48.35,…,"type":"max"}
{"criticalForce":0,"max":1,"routine":0,"type":"end","workout":0}
```

`profileName` is there if the profile was ever renamed, and `bodyMassKg` if one was entered.
Units, sound, the gauge, a routine being written and an unsaved session are not in the file.

A row's fields are the stored columns under their own names. A stored JSON blob (`setsData`,
`planData`, `resultsData`, `repsData`, the reminders) is nested JSON, and a recorded trace is
base64. An empty column is left out. Both apps write the same bytes for the same data: sorted
keys, no spaces, `/` escaped, and the shortest number that reads back the same.

## What a field accepts

| Field | Accepted |
| --- | --- |
| Dates | Whole milliseconds since 1970, rounded down, from 2015 to two days ahead. `dayKey` is a day number in the same span |
| Kilograms | 0 to 1,500, the most a gauge's reading may be, also inside the blobs. Below 0.01 reads as 0. The `kg` of a max and the `criticalForceKg` of a test must be 0.01 or more |
| `durationSeconds` of a max | 0 to 120, the longest hold |
| Other numbers | The app's own range in a routine's columns. Elsewhere 0 to 100,000 for whole numbers, 0 to 1,000,000 for seconds and kg·s |
| Ids | 36 characters, any case. Written in upper case |
| Words: hand mode, hand, position, target basis, source, session kind, outcome | A letter, then up to 31 letters or digits. Known or not, stored unchanged |
| A named exercise | `~` and a name that is already clean |
| `fingersRaw` | The letters of `IMRLT`, each once at most, in that order |
| `protocolKey` | Seconds on, seconds off, pulls: `7:3x24` |
| Names | Cleaned like the name in a share code and cut to 60 characters |
| Reminders | Minutes after midnight. The first four are kept, as many as the app can set, and the rest are dropped |
| Notes | Cut to 2,000 characters. Control characters other than line breaks and tabs are dropped |

A name or note is never a reason to lose a row. `null` means the same as absent. The JSON has
to be strict: no repeated keys, only ASCII in a key, no `NaN`, no number longer than 1,000
characters, nothing nested deeper than 64.

## What a reader does

| Found | Result |
| --- | --- |
| No readable header first | The whole file is refused: `notABackup` |
| A version above 1 | Refused: `newerVersion`, which asks for an update |
| More than 128 MB | Refused: `fileTooLarge` |
| More than 200 routines, 20,000 workouts, 20,000 maxes or 2,000 tests | Refused: `tooManyRows` |
| More in all rows together than a whole file may hold, see below | Refused: `tooManyRows` |
| No counts, counts that do not add up, or anything after them | Refused: `incomplete` |
| A damaged row, a field out of range or a line over 1 MB | The row is skipped and counted |
| More than 200 sets, 10,000 pulls in a workout, 999 in a test, a trace over 64 KB | The row is skipped and counted |
| An unknown `type`, or an id that already came | The row is skipped and counted |
| A second set with the same id in a routine | It gets a new id |
| An unknown field | The field is skipped and counted, in `skippedFields` |

The counts are whole numbers, zero or more, and must add up to the lines between the first and
the last, skipped ones included. A later version that adds a kind of row adds its count too, so
this reader can still tell that the file is whole. Blank lines, Windows line ends and a byte
order mark are allowed.

A whole file may hold 5,000 sets in its routines, 500,000 pulls, 500,000 sets in the plans of
its workouts, 1,000 different grips and 200 different names of workouts without a `templateID`.
A grip is counted wherever one has a card or a button: in maxes, tests, pulls and the sets of
routines. No training comes near these numbers. They keep a small file from making a screen
lay out more than it can. Only rows that are read count, not skipped ones.

The writer applies the same checks to every row, and the same limits to the whole file. A row
that fails one is left out and counted, never dropped in silence, so an app can always read
what it wrote.

## Changing it

- **A new stored column or blob field** goes into the table of fields on both platforms.
  `BackupColumnsTests` and `BackupFormatTests` fail until it does. Make it optional, or older
  files lose the row.
- **The version** goes up only when an older app would misread the file.
- **`cases.json`** holds the damaged and hostile input, with what both apps must make of it. A
  row case replaces `find` with `put` in one of the `lines`. `reads` is what stands there after
  a round trip, or null when the row is skipped. A case in `limits` is a whole file that holds
  `most` of something, which is read, and then one more, which is not.
