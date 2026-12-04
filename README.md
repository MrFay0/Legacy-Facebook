# TabFace — Cloud-Rendered Facebook Client for Android 4.1.2 (Galaxy Tab 2)

TabFace brings modern `m.facebook.com` to legacy Android 4.1.2 (API 16, 1GB RAM) tablets by rendering Chromium in the cloud and streaming ultra-lightweight JPEG frames (`600x900`) over TLS 1.2.

## Repository Layout

- `/backend` — Python FastAPI + Playwright headless Chromium server (Docker-ready for Hugging Face Spaces, Render, or Koyeb).
- `/android-app` — Pure Java Android SDK (API 16) client with zero external dependencies (< 1 MB APK), custom TLS 1.2 socket patch, RGB_565 bitmap recycling, and 1-click GitHub auto-updater.
- `/.github/workflows/release.yml` — Automated CI pipeline that compiles, signs, and publishes a new GitHub Release APK on every push to `main`.

---

## 1. Deploy `/backend` on Hugging Face Spaces (Free 16GB RAM Gradio Space)

Hugging Face Spaces offers free **Gradio** Spaces with **2 vCPU and 16GB RAM**, which is ideal for headless Chromium (Docker Spaces now require a paid tier, so `/backend` includes `app.py` and `packages.txt` to run FastAPI + Playwright natively inside a free Gradio Space).

1. Create a free account on [Hugging Face](https://huggingface.co) and click **New Space**.
2. Choose a name (e.g., `tabface-cloud`), select **Gradio** as the Space SDK, choose the **Blank** template, keep **CPU Basic (Free tier)**, and set Visibility to **Public** (your Facebook session stays locked behind `APP_SECRET`; private Spaces block app requests at Hugging Face's proxy).
3. Upload these four files from `/backend` to the root of your Space repository:
   - `app.py`
   - `main.py`
   - `requirements.txt`
   - `packages.txt`
4. Go to your Space **Settings → Variables and secrets → New secret**:
   - **Name:** `APP_SECRET`
   - **Value:** A strong personal PIN or passphrase (for example, `my-tabface-pin-9482`).
5. Wait for the build to finish (first launch downloads Chromium once, ~2–3 minutes). Your Space API URL will be:
   ```text
   https://<your-hf-username>-<your-space-name>.hf.space
   ```
   *(If deploying on Render or Koyeb via Docker instead, use `/backend/Dockerfile`, set `APP_SECRET`, and point the health check path to `/health`.)*

---

## 2. Configure Auto-Updater & Consistent APK Signing (`KEYSTORE_BASE64`)

Android requires every update APK to be signed with the exact same signing key.

1. Update your GitHub username and repository name in `/android-app/app/src/main/java/com/tabface/app/UpdateManager.java`:
   ```java
   public static final String GITHUB_OWNER = "YOUR_GITHUB_USERNAME";
   public static final String GITHUB_REPO = "YOUR_REPO_NAME";
   ```
2. Generate a signing keystore once on your computer:
   ```bash
   keytool -genkey -v \
     -keystore release.jks \
     -keyalg RSA -keysize 2048 \
     -validity 10000 \
     -alias tabface
   ```
3. Encode `release.jks` into a single-line Base64 string:
   - **Linux:** `base64 -w 0 release.jks`
   - **macOS:** `base64 -i release.jks | tr -d '\n'`
   - **Windows PowerShell:** `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks"))`
4. Open your GitHub repository → **Settings → Secrets and variables → Actions → New repository secret** and add all four secrets:
   - `KEYSTORE_BASE64` — the Base64 string from step 3
   - `KEYSTORE_PASSWORD` — your keystore password
   - `KEY_ALIAS` — `tabface`
   - `KEY_PASSWORD` — your key password
5. Push to `main`. GitHub Actions will automatically build, sign, and publish `TabFace-v1.0.<run_number>.apk` under **Releases**.

---

## 3. First-Time Setup on Samsung Galaxy Tab 2

1. Enable **Settings → Security → Unknown sources** on your tablet.
2. Download and install the first `TabFace-v1.0.X.apk` from your GitHub **Releases** page.
3. Open **TabFace**, tap **Settings**, enter your Hugging Face Space URL and `APP_SECRET`, and tap **Save & Connect**.
4. Log in to Facebook once using tap + the **Type** button. Your session stays saved in the cloud container's persistent Chromium profile (`/tmp/fb_profile`).
5. On every future push to `main`, opening TabFace automatically detects the new GitHub Release and installs it with one tap on **Update Now**.
