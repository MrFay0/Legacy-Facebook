import logging
import os
import subprocess
import sys

# Store Playwright Chromium browser in writable /tmp directory on Hugging Face Spaces.
os.environ.setdefault("PLAYWRIGHT_BROWSERS_PATH", "/tmp/ms-playwright")

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("tabface.hf_space")


def ensure_chromium_installed() -> None:
    browsers_dir = os.environ["PLAYWRIGHT_BROWSERS_PATH"]
    if not os.path.isdir(browsers_dir) or not os.listdir(browsers_dir):
        logger.info("Installing Playwright Chromium into %s ...", browsers_dir)
        subprocess.run(
            [sys.executable, "-m", "playwright", "install", "chromium"],
            check=True,
        )


ensure_chromium_installed()

from fastapi.responses import HTMLResponse
import uvicorn

from main import app as fastapi_app


@fastapi_app.get("/", response_class=HTMLResponse)
async def landing_page() -> str:
    return (
        "<!doctype html><html><body style='background:#0b0e14;color:#f3f6fa;"
        "font-family:sans-serif;display:flex;align-items:center;justify-content:center;"
        "height:100vh;margin:0'><div style='text-align:center'>"
        "<h2>TabFace Cloud Renderer</h2>"
        "<p>Service is online. Connect with your TabFace app using your APP_SECRET.</p>"
        "</div></body></html>"
    )


if __name__ == "__main__":
    port = int(os.environ.get("PORT", "7860"))
    uvicorn.run(fastapi_app, host="0.0.0.0", port=port, workers=1)
