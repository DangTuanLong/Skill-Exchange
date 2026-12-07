<div align="center">
  <img src="SkillExchangeLogo.png" alt="SkillExchange Logo" width="100" />
  <h1>SkillExchange</h1>
  <p><strong>Peer-to-peer skill-barter Android &amp; Ktor platform with multi-dimensional matching, AI CV parsing, circular skill-loop discovery, and real-time chat/calls.</strong></p>

  <p>
    <a href="https://github.com/DLdevcoder/Skill-Exchange/actions/workflows/ci.yml">
      <img src="https://github.com/DLdevcoder/Skill-Exchange/actions/workflows/ci.yml/badge.svg" alt="CI Status" />
    </a>
    <img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
    <img src="https://img.shields.io/badge/Android-Jetpack%20Compose-3DDC84?logo=android&logoColor=white" alt="Jetpack Compose" />
    <img src="https://img.shields.io/badge/Backend-Ktor%203.1.3-087CFA?logo=ktor&logoColor=white" alt="Ktor" />
    <img src="https://img.shields.io/badge/DB-PostgreSQL%20%28Supabase%29-4169E1?logo=postgresql&logoColor=white" alt="PostgreSQL" />
  </p>
</div>

---

## Key Features

- **Multi-Dimensional Partner Matching:** Ranks compatible partners using weighted scoring (skill complementarity, proficiency gap fit, schedule overlap, and normalized city bonus) paired with accent-insensitive `unaccent` + `pg_trgm` search and cursor pagination.
- **AI Multimodal Skill Extraction & Offline NLP:** Extracts `HAVE`/`WANT` skills and proficiency levels from bios, `.txt`/`.md`/`.pdf` resumes, and certificate images via Gemini API (with resilient key/model fallback and taxonomy auto-resolution), backed by an in-process Vietnamese NLP fallback.
- **Two-Way Booking, Rescheduling & Reputation:** Enforces valid skill pairs and a strict session state machine (`PENDING → ACCEPTED → COMPLETED` with two-sided confirmation), reschedule proposals, and weighted reputation badges.
- **Real-Time Chat & In-App Calls:** Cloud Firestore messaging with optimistic UI, typing indicators, read receipts, Cloudflare R2 media attachments, **LiveKit WebRTC** voice/video calls, and **FCM** push reminders.
- **Security & Standardized UX:** Supabase Email/OTP + JWKS JWT verification, encrypted local tokens (`EncryptedSharedPreferences`), automatic Ktor Bearer refresh, and a searchable 34-province Vietnam selector.

---

## Tech Stack

| Layer | Stack |
|---|---|
| **Android (`android/`)** | Kotlin, Jetpack Compose (M3), Clean Architecture + MVI, Koin, Ktor Client, Room, Coil 3, Firebase (Auth, Firestore, FCM), LiveKit SDK |
| **Backend (`api/`)** | Kotlin/JVM 17, Ktor Server (Netty), Koin, Exposed ORM + HikariCP, PostgreSQL (Supabase), Gemini API, Cloudflare R2, Docker / Render |
| **CI/CD** | GitHub Actions ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) — automated API tests + `shadowJar` & Android unit tests + debug APK build |

---

## Quick Start

1. **Database:** Run [`api/supabase_schema.sql`](api/supabase_schema.sql) in PostgreSQL / Supabase.
2. **Backend (`api/`):** Copy [`api/.env.example`](api/.env.example) to `api/.env`, set credentials, then run:
   ```powershell
   cd api
   .\gradlew.bat run
   ```
3. **Android (`android/`):** Add `android/app/google-services.json` (and optional `API_BASE_URL` in `android/local.properties`), then build:
   ```powershell
   cd android
   .\gradlew.bat assembleDebug
   ```
4. **Tests:**
   ```powershell
   cd api; .\gradlew.bat test shadowJar
   cd android; .\gradlew.bat testDebugUnitTest assembleDebug
   ```
