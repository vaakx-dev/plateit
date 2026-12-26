# Read a plateit backup offline

With a JDK 17 or later, open a terminal in this folder and run:

```
java ReadBackup.java backup.plateit diary.json
```

Enter the passphrase at the prompt. The reader verifies the authentication tag before creating the output and never overwrites an existing file. The JSON is **unencrypted** and contains private health data. Use a private destination. To restore on Android, choose the original `.plateit` file, not this JSON or a CSV.

## File format

| Offset | Bytes | Content |
| --- | ---: | --- |
| 0 | 10 | ASCII `plateit-2` or `plateit-1`, followed by LF |
| 10 | 16 | Random salt |
| 26 | 12 | Random nonce |
| 38 | variable | Ciphertext |
| Last 16 | 16 | Authentication tag |

Derive a 256-bit key using PBKDF2-HMAC-SHA256 with 600,000 iterations, the salt and the UTF-8 passphrase without normalization. Decrypt with AES-256-GCM, using the 10 header bytes as additional authenticated data. Version 2 contains gzip-compressed UTF-8 JSON. Version 1 contains plain UTF-8 JSON. File limit: 32 MiB. Expanded limit: 128 MiB.

## Diary schema 1

`version` identifies the JSON schema independently of the envelope. `started` and `example` capture setup state. `prefs` stores strings. `meals` holds active labels; older entries can retain other labels. `notes` and `complete` use civil dates (`YYYY-MM-DD`).

- `foods` contains saved foods, recipes and meals. Nutrients are per serving. Missing values are unknown. Ingredients embed a food and a serving count for the batch.
- `entries` embed food snapshots, not pointers to the current library. Multiply nutrients by `amount`. Keep planned and eaten entries separate. `date` is the diary day, independent of `timestamp` (Unix milliseconds) and `zone`.
- `readings` include the measurement kind, value, unit and source. `batch` links imported entries and readings.
- `goals` are dated changes. Weekday 0 is the default; 1 through 7 are Monday through Sunday. Meal shares are fractions of daily energy.
