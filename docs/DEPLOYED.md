# What is deployed

securevox.app is a Cloudflare Pages project `securevox` (direct upload, not Git-connected). Deploy = `wrangler pages deploy <dir> --project-name securevox --branch main` from a clean checkout of `origin/main`.

Do not deploy `docs/` as is: it also holds internal working files (`play-data-safety*.csv`, `consent-copy.md`, this file) that are NOT on the live site (securevox.app/play-data-safety.csv is 404). Stage a copy of only the site files first:
`tar cf - --exclude='*.csv' --exclude='*.md' -C docs . | tar xf - -C <stage dir>`.

| Component | Project | Deployment | Built from | Date |
|---|---|---|---|---|
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `63b4ff82` (https://63b4ff82.securevox.pages.dev) | `origin/main` at `4d18c7b` (#99: privacy Anonymous Daily Counts for 1.7.18 step counts; live page checked) | 2026-12-26 (UTC) |
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `1d05bd3b` (https://1d05bd3b.securevox.pages.dev) | `origin/main` at `3cb3126` (#96: privacy for 1.7.17, Transcript ready notice counts + Notifications permission line; live page checked) | 2026-12-26 (UTC) |
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `77c9ef86` (https://77c9ef86.securevox.pages.dev) | `origin/main` at `c8ba2b6` (#94: privacy Anonymous Daily Counts for 1.7.16 new-user counts + 1.7.15 device facts; live page checked) | 2026-12-26 (UTC) |
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `70256b77` (https://70256b77.securevox.pages.dev) | `origin/main` at `f23dfa9` (#91: privacy for 1.7.14, Enjoying? reasons + counts again; live page checked) | 2026-12-24 (UTC) |
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `b7464faa` (https://b7464faa.securevox.pages.dev) | `origin/main` at `3e2ad86` (#84 privacy: Anonymous Daily Counts, before 1.7.10 sends them; live page checked) | 2026-12-21 (UTC) |
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `b1b95724` (https://b1b95724.securevox.pages.dev) | `origin/main` at `6961799` (after #79 privacy wording, #80) | 2026-12-21 (UTC) |
| Site (`docs/` minus the `.csv` and `.md` working files) | Cloudflare Pages `securevox` | `32771027` (https://32771027.securevox.pages.dev) | `origin/main` at `5b666cb` (merge of #25) | 2026-11-18 (UTC) |

## 2026-11-17 Site: install-referrer tag on the Play link (#25)
- `docs/index.html`: Play link carries `referrer=utm_source=securevox_web&utm_medium=web&utm_campaign=download`.
- Only `index.html` changed in the upload; the other five files were already identical. Verified live: tagged link served at securevox.app; tagged URL returns HTTP 200 on play.google.com.
