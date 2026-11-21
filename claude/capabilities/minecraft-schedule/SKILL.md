---
name: minecraft-schedule
description: View or change when the AWS Minecraft server opens and closes (weekly sessions, one-off sessions, skipped dates) by editing its schedule YAML and saving it with `mc schedule set`. Use when the user describes play times in plain language ("Fridays 7 to 11pm", "cancel Christmas", "add Saturday afternoon").
---

# Minecraft schedule

The schedule lives in AWS, not in the repo, and is read and written with the `mc` script (see minecraft-server-control for how to run `mc`). Changes take effect within a minute; no deploy is needed.

## Workflow
1. Read the current schedule: `mc schedule show`.
2. Turn the user's request into the YAML below. Keep everything they didn't ask to change.
3. Write it to a temp file and validate: `mc schedule check <file>`. Fix any errors it reports.
4. Show the user the change (old vs new sessions in plain words) and the "Upcoming sessions" the check printed. Ask them to confirm.
5. Save: `mc schedule set <file>`. Never use `mc schedule edit`; it opens an interactive editor.

## Format (all times US Eastern; daylight saving is automatic)
```yaml
timezone: America/New_York
start_early_minutes: 10          # boot this long before the open time (default 10)
update_check_minutes: 20         # version check this long before open (must be > start_early_minutes)
weekly:
  friday:   ["19:00-23:00"]
  saturday: ["14:00-18:00", "20:00-01:00"]   # ends 1am Sunday
one_off:
  - date: 2026-12-26
    window: "12:00-20:00"
skip:
  - 2026-12-25
```

## Rules the validator enforces (apply them up front)
- 24-hour `"HH:MM-HH:MM"` **in quotes**. "7pm to 11pm" becomes `"19:00-23:00"`.
- A close earlier than or equal to the open ends the next day.
- **No times from 02:00 to 02:59**, including the computed early start and update times. Suggest 01:45 or 03:00 instead.
- Sessions are 30 min to 23 h and must not overlap (also across midnight and Sunday into Monday).
- A one-off must not overlap a weekly session that day. Add the date to `skip` if it replaces it.
- Full English weekday names, lowercase. ISO dates `YYYY-MM-DD`.
- An empty schedule (`weekly: {}`) means manual starts only.

If the user names a timezone other than Eastern, convert the times to US Eastern and say so.
