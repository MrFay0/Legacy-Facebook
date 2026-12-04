import asyncio
import hmac
import logging
import os
import sys
from contextlib import asynccontextmanager
from typing import Literal, Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Response, status
from playwright.async_api import (
    BrowserContext,
    Page,
    Playwright,
    Route,
    TimeoutError as PlaywrightTimeoutError,
    async_playwright,
)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("tabface.backend")

VIEWPORT_WIDTH = 600
VIEWPORT_HEIGHT = 900
HOME_URL = "https://m.facebook.com"
USER_DATA_DIR = os.environ.get("USER_DATA_DIR", "/tmp/fb_profile")
APP_SECRET = os.environ.get("APP_SECRET", "")

MOBILE_USER_AGENT = (
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/129.0.0.0 Mobile Safari/537.36"
)

BLOCKED_RESOURCE_TYPES = {"media"}
BLOCKED_URL_SUBSTRINGS = (
    "doubleclick.net",
    "googlesyndication.com",
    "google-analytics.com",
    "googletagmanager.com",
    "/ajax/bz",
    "/logging_client_events",
)


class BrowserSessionManager:
    """Manages a single persistent headless Chromium context and serializes all input."""

    def __init__(self) -> None:
        self._playwright: Optional[Playwright] = None
        self._context: Optional[BrowserContext] = None
        self._page: Optional[Page] = None
        self._lock = asyncio.Lock()
        self._init_task: Optional[asyncio.Task] = None

    def schedule_start(self) -> None:
        if self._init_task is None or self._init_task.done():
            self._init_task = asyncio.create_task(self.ensure_started())

    async def ensure_started(self) -> None:
        async with self._lock:
            if self._context is None:
                await self._start_unlocked()

    async def _ensure_chromium_binary(self) -> None:
        browsers_dir = os.environ.get("PLAYWRIGHT_BROWSERS_PATH")
        if browsers_dir and (not os.path.isdir(browsers_dir) or not os.listdir(browsers_dir)):
            logger.info("Installing Playwright Chromium into %s ...", browsers_dir)
            proc = await asyncio.create_subprocess_exec(
                sys.executable, "-m", "playwright", "install", "chromium"
            )
            rc = await proc.wait()
            if rc != 0:
                raise RuntimeError(f"playwright install chromium exited with code {rc}")

    async def _start_unlocked(self) -> None:
        os.makedirs(USER_DATA_DIR, exist_ok=True)
        await self._ensure_chromium_binary()
        self._playwright = await async_playwright().start()
        self._context = await self._playwright.chromium.launch_persistent_context(
            user_data_dir=USER_DATA_DIR,
            headless=True,
            viewport={"width": VIEWPORT_WIDTH, "height": VIEWPORT_HEIGHT},
            device_scale_factor=1,
            is_mobile=True,
            has_touch=True,
            user_agent=MOBILE_USER_AGENT,
            locale="en-US",
            timezone_id="UTC",
            ignore_https_errors=False,
            args=[
                "--no-sandbox",
                "--disable-setuid-sandbox",
                "--disable-dev-shm-usage",
                "--disable-gpu",
                "--disable-extensions",
                "--disable-background-networking",
                "--disable-sync",
                "--disable-translate",
                "--metrics-recording-only",
                "--mute-audio",
                "--no-first-run",
                "--autoplay-policy=user-gesture-required",
                "--renderer-process-limit=2",
            ],
        )
        await self._context.route("**/*", self._route_filter)
        self._context.on("page", self._on_new_page)

        if self._context.pages:
            self._page = self._context.pages[0]
        else:
            self._page = await self._context.new_page()

        self._page.set_default_timeout(15000)
        self._page.set_default_navigation_timeout(25000)

        try:
            logger.info("Navigating initial session to %s", HOME_URL)
            await self._page.goto(HOME_URL, wait_until="domcontentloaded", timeout=25000)
        except PlaywrightTimeoutError:
            logger.warning("Initial navigation timed out; continuing with current DOM.")
        except Exception as exc:
            logger.exception("Initial navigation error: %s", exc)

    async def stop(self) -> None:
        if self._init_task is not None and not self._init_task.done():
            self._init_task.cancel()
        async with self._lock:
            if self._context is not None:
                try:
                    await self._context.close()
                except Exception as exc:
                    logger.warning("Error closing Chromium context: %s", exc)
                self._context = None
                self._page = None

            if self._playwright is not None:
                try:
                    await self._playwright.stop()
                except Exception as exc:
                    logger.warning("Error stopping Playwright: %s", exc)
                self._playwright = None

    async def _route_filter(self, route: Route) -> None:
        request = route.request
        if request.resource_type in BLOCKED_RESOURCE_TYPES:
            await route.abort()
            return

        url = request.url.lower()
        for blocked in BLOCKED_URL_SUBSTRINGS:
            if blocked in url:
                await route.abort()
                return

        await route.continue_()

    def _on_new_page(self, new_page: Page) -> None:
        """Keep all popup/target=_blank links inside the active rendered viewport."""
        new_page.set_default_timeout(15000)
        new_page.set_default_navigation_timeout(25000)
        self._page = new_page

    async def _ensure_page_unlocked(self) -> Page:
        if self._context is None:
            await self._start_unlocked()

        assert self._context is not None
        if self._page is None or self._page.is_closed():
            open_pages = [p for p in self._context.pages if not p.is_closed()]
            if open_pages:
                self._page = open_pages[-1]
            else:
                self._page = await self._context.new_page()
                self._page.set_default_timeout(15000)
                self._page.set_default_navigation_timeout(25000)
                try:
                    await self._page.goto(HOME_URL, wait_until="domcontentloaded")
                except PlaywrightTimeoutError:
                    pass
        return self._page

    async def _capture_unlocked(self, page: Page, quality: int) -> bytes:
        clamped_quality = max(15, min(95, quality))
        return await page.screenshot(
            type="jpeg",
            quality=clamped_quality,
            full_page=False,
            animations="disabled",
        )

    async def capture_frame(self, quality: int = 65) -> bytes:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            return await self._capture_unlocked(page, quality)

    async def tap(self, x: int, y: int, quality: int = 65) -> bytes:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            clamped_x = max(0, min(VIEWPORT_WIDTH - 1, x))
            clamped_y = max(0, min(VIEWPORT_HEIGHT - 1, y))
            await page.mouse.click(clamped_x, clamped_y)
            await asyncio.sleep(0.4)
            page = await self._ensure_page_unlocked()
            return await self._capture_unlocked(page, quality)

    async def scroll(self, dy: int, quality: int = 65) -> bytes:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            clamped_dy = max(-3000, min(3000, dy))
            await page.mouse.move(VIEWPORT_WIDTH // 2, VIEWPORT_HEIGHT // 2)
            await page.mouse.wheel(0, clamped_dy)
            await asyncio.sleep(0.3)
            return await self._capture_unlocked(page, quality)

    async def type_text(self, text: str, enter: bool = False, quality: int = 65) -> bytes:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            if text:
                await page.keyboard.insert_text(text)
            if enter:
                await page.keyboard.press("Enter")
            await asyncio.sleep(0.4)
            page = await self._ensure_page_unlocked()
            return await self._capture_unlocked(page, quality)

    async def navigate(
        self,
        action: Literal["back", "forward", "reload", "home"],
        quality: int = 65,
    ) -> bytes:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            try:
                if action == "back":
                    await page.go_back(wait_until="domcontentloaded", timeout=15000)
                elif action == "forward":
                    await page.go_forward(wait_until="domcontentloaded", timeout=15000)
                elif action == "reload":
                    await page.reload(wait_until="domcontentloaded", timeout=20000)
                elif action == "home":
                    await page.goto(HOME_URL, wait_until="domcontentloaded", timeout=25000)
            except PlaywrightTimeoutError:
                logger.info("Navigation '%s' reached timeout; returning current frame.", action)
            await asyncio.sleep(0.35)
            return await self._capture_unlocked(page, quality)


session_manager = BrowserSessionManager()


@asynccontextmanager
async def lifespan(_app: FastAPI):
    if not APP_SECRET:
        logger.warning(
            "APP_SECRET environment variable is empty! Set APP_SECRET to secure your session."
        )
    session_manager.schedule_start()
    try:
        yield
    finally:
        await session_manager.stop()


app = FastAPI(title="TabFace Cloud Browser", version="1.0.0", lifespan=lifespan)


def verify_app_token(x_app_token: Optional[str] = Header(default=None, alias="X-App-Token")) -> None:
    expected = os.environ.get("APP_SECRET", "")
    if not expected:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Server misconfigured: APP_SECRET environment variable is not set.",
        )
    if not x_app_token or not hmac.compare_digest(x_app_token, expected):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid or missing X-App-Token header.",
        )


def _jpeg_response(frame_bytes: bytes) -> Response:
    return Response(
        content=frame_bytes,
        media_type="image/jpeg",
        headers={
            "Cache-Control": "no-store, no-cache, must-revalidate, max-age=0",
            "Pragma": "no-cache",
            "X-Viewport-Width": str(VIEWPORT_WIDTH),
            "X-Viewport-Height": str(VIEWPORT_HEIGHT),
        },
    )


@app.get("/health")
async def health_check() -> dict:
    return {"status": "ok"}


@app.get("/status")
async def auth_status(_auth: None = Depends(verify_app_token)) -> dict:
    return {
        "service": "TabFace Cloud Browser",
        "status": "running",
        "viewport": {"width": VIEWPORT_WIDTH, "height": VIEWPORT_HEIGHT},
    }


@app.get("/frame")
async def get_frame(
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    frame = await session_manager.capture_frame(quality=quality)
    return _jpeg_response(frame)


@app.post("/tap")
async def post_tap(
    x: int = Query(..., ge=0, le=VIEWPORT_WIDTH),
    y: int = Query(..., ge=0, le=VIEWPORT_HEIGHT),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    frame = await session_manager.tap(x=x, y=y, quality=quality)
    return _jpeg_response(frame)


@app.post("/scroll")
async def post_scroll(
    dy: int = Query(..., ge=-3000, le=3000),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    frame = await session_manager.scroll(dy=dy, quality=quality)
    return _jpeg_response(frame)


@app.post("/type")
async def post_type(
    text: str = Query(default=""),
    enter: bool = Query(default=False),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    frame = await session_manager.type_text(text=text, enter=enter, quality=quality)
    return _jpeg_response(frame)


@app.post("/nav")
async def post_nav(
    action: Literal["back", "forward", "reload", "home"] = Query(...),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    frame = await session_manager.navigate(action=action, quality=quality)
    return _jpeg_response(frame)
