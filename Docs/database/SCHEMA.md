# Siren database proposal (step 2) — DRAFT, not created

Owner: Moe. Status: created in the shared Directus 2026-12-14. Tables use the company prefix from siren-company.json (`<prefix>` below; this doc writes `iot_siren_`). Phones count as "online" if last_seen_at is under ~10 min old.

## Ground rules

- New tables only, named `iot_siren_*`. Existing `iot_*` tables are never altered; Siren only links to them.
- Times are `dateTime` in UTC. Booleans use `cast-boolean`. Composite uniqueness = one string key column.
- Keep contact data to the minimum: phone numbers and emails live in one table, readable only by the Siren server role. Delivery records keep counts and results, never addresses.
- Phones never hold a key that can read contact details.
- No paid subscriptions (user decision). Channels for now: PUSH/ALARM over the phone's live Directus connection (no Firebase, user decision; LAN-only) and EMAIL (company mail server). SMS and CALL need a paid provider, so they are left out until that changes.

## Tables

| Table | Purpose | Main columns |
|---|---|---|
| `iot_siren_sources` | Systems that raise alerts (iot-temp first) | id, name, kind, enabled |
| `iot_siren_source_devices` | One row per alarm button; Siren Server only, phones have no access | id, source_id → sources (ON DELETE CASCADE), device_key (unique), place, key_hash (SHA-256 of the button's key, never the key), enabled, status ONLINE/OFFLINE/FAULT, last_seen_at, offline_after_seconds (default 180), last_press_at, last_test_at, last_boot_at, firmware_version, rssi (Wi-Fi signal, dBm), battery_mv (empty = no battery sensing), on_battery (empty = no mains sensing), created_at, updated_at |
| `iot_siren_alerts` | One row per alert episode | id, source_id → sources, source_ref (e.g. the iot-temp incident id), level AMBER/CRITICAL, title, message, place, value, limit_value, unit (alarm screen), status OPEN/ACKNOWLEDGED/CLEARED, started_at, acknowledged_at, cleared_at, dedupe_key (unique: source + source_ref + level) |
| `iot_siren_people` | Who can receive alerts | id, display_name, active, cardholder_id (optional link to the access system) |
| `iot_siren_contacts` | How to reach them (sensitive) | id, person_id → people, channel PUSH/EMAIL, address, verified, active |
| `iot_siren_devices` | Phones running Siren | id, person_id → people, directus_user (one per phone), platform, app_version, last_seen_at, dnd_override_granted |
| `iot_siren_routes` | Who gets which alert | id, source_id (empty = all), level, person_id, channels (list), step (1 = first), enabled, delay_minutes (escalate if not acknowledged) |
| `iot_siren_deliveries` | Every send attempt | id, alert_id → alerts, person_id, device_id → devices (empty for email), channel PUSH/ALARM/EMAIL, step (escalation order reached), status QUEUED/SENT/DELIVERED/FAILED/SUPPRESSED, provider_ref, error (no addresses), attempted_at |
| `iot_siren_acknowledgements` | Who responded | id, alert_id → alerts, person_id (set by server), user_created (auto), via (APP/DASHBOARD), acknowledged_at, note |

Foreign keys: real database FKs between `iot_siren_*` tables (alerts → sources, deliveries/acks → alerts ON DELETE CASCADE). A link to the access system's cardholder table is Directus-only (no FK on a real table).

## Rules the server keeps

- Rate limit: amber at most once per route per cooldown; critical repeats only by escalation.
- Full-screen alarms only for CRITICAL (user decision; calls are out while there are no paid services).
- Escalation = the Siren alarm on the next person's phone (user decision). Each attempt is one delivery row per person and phone: PUSH = normal notification (amber), ALARM = full-screen alarm (critical).
- First acknowledgement closes the escalation for that alert; later ones are recorded too.
- Cleared alerts send one "all clear" to everyone who was alerted.

## Access

- Siren server role: read/write on `iot_siren_*`, no delete except via admin; reads contacts.
- Siren phone role (one user per phone, like Harbour); no access to contacts, people's details or other phones:
  - deliveries: read where `device_id.directus_user = $CURRENT_USER` (the phone subscribes; ALARM = ring, PUSH = amber notice, step = escalation order).
  - alerts: read, limited to the fields the app shows (no contact data lives there), so every phone sees ACKNOWLEDGED/CLEARED and stops ringing.
  - acknowledgements: create only. The phone sends alert_id, via, and note. A `user_created` column (Directus fills it) records who acknowledged. Directus can't restrict a create by a linked record, so the server checks that this phone had a delivery for that alert before it counts.
  - devices: update `last_seen_at` (and app_version) where `directus_user = $CURRENT_USER`, as the check-in.
  - The phone never changes alert status. The server sets ACKNOWLEDGED when it accepts an acknowledgement.

## Sign-in (user decision 2026-12-14, replaces passwords)

- Like Harbour: no sign-up, no passwords. Only people on `iot_siren_people` can use Siren (a short list chosen by the company admin), each linked by `cardholder_id` to the access system.
- The person taps their card or types its number. The Siren server matches it against the active access-system cards (read-only, using Harbour's card rules and columns, never pin), checks that the cardholder is on `iot_siren_people` and active, then sets `iot_siren_devices.person_id` for that phone. The phone keeps its own per-phone token.
- Created by setup scripts kept with the database admin, outside this repo.

## Open questions for the user (answered 2026-12-14)

1. Do recipients come from the access system's cardholders (like Harbour) or a separate Siren list?
2. Who is on call for CRITICAL, and after how many minutes should the next person be alerted?
3. Keep the monitor's own alert-limit tables for iot-temp's limits, and let Siren handle delivery only?

## Later: SMS and phone calls (recommended: Twilio)

Left out for now because every message and minute costs money (decision: no paid services). When a company wants them, Twilio is the recommended provider: one account covers SMS and voice calls, it has a plain REST API, it reports delivery status, and it can read the reply to a text or a keypress on a call.

What it would take:
- Contacts: add `SMS` and `CALL` (a phone number) to `iot_siren_contacts.channel`. Only the Siren server reads that table.
- Deliveries: add `SMS` and `CALL` to `channel`, and keep Twilio's message or call id in `provider_ref`. Never store the number there.
- Acknowledgements: add `SMS` (reply "OK") and `CALL` (press 1) to `via`.
- Keep calls for CRITICAL only, as the last escalation step after the phone alarm.
- Costs: a monthly fee for the sending number, plus a charge for each text and each call minute. Set a spending limit in the Twilio account.
- Network: Twilio's status reports and replies arrive as web requests from the internet, but the Siren server is office-only. Either give it a small public HTTPS endpoint, or have it ask Twilio for status on a timer (in that case, replies and keypresses need the endpoint).
- Secrets: the Twilio account id and auth token go only in the server's gitignored settings file.
- Tests: use a fake Twilio server so tests never send a real text or call.
