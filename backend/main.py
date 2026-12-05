import asyncio
import hmac
import logging
import os
import random
import sys
from contextlib import asynccontextmanager
from typing import Literal, Optional, Tuple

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

DEFAULT_VIEWPORT_WIDTH = 412
DEFAULT_VIEWPORT_HEIGHT = 820
MIN_VIEWPORT_WIDTH = 320
MAX_VIEWPORT_WIDTH = 900
MIN_VIEWPORT_HEIGHT = 480
MAX_VIEWPORT_HEIGHT = 1280

HOME_URL = "https://m.facebook.com"
USER_DATA_DIR = os.environ.get("USER_DATA_DIR", "/tmp/fb_profile")
APP_SECRET = os.environ.get("APP_SECRET", "")
BROWSER_TIMEZONE = os.environ.get("BROWSER_TIMEZONE", "America/New_York")

MOBILE_USER_AGENT = (
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/130.0.6723.31 Mobile Safari/537.36"
)

# Only block heavy streaming video/audio; keep all Facebook scripts, CSS, images, and integrity checks intact.
BLOCKED_RESOURCE_TYPES = {"media"}

STEALTH_INIT_SCRIPT = """
() => {
  Object.defineProperty(navigator, 'webdriver', {
    get: () => undefined,
    configurable: true,
  });
  Object.defineProperty(navigator, 'languages', {
    get: () => ['en-US', 'en'],
    configurable: true,
  });
  Object.defineProperty(navigator, 'platform', {
    get: () => 'Linux armv8l',
    configurable: true,
  });
  Object.defineProperty(navigator, 'maxTouchPoints', {
    get: () => 5,
    configurable: true,
  });
  Object.defineProperty(navigator, 'hardwareConcurrency', {
    get: () => 8,
    configurable: true,
  });
  Object.defineProperty(navigator, 'deviceMemory', {
    get: () => 4,
    configurable: true,
  });
  if (!window.chrome) {
    Object.defineProperty(window, 'chrome', {
      value: { runtime: {}, app: { isInstalled: false } },
      configurable: true,
    });
  }
  const originalQuery = window.navigator.permissions && window.navigator.permissions.query;
  if (originalQuery) {
    window.navigator.permissions.query = (parameters) => (
      parameters && parameters.name === 'notifications'
        ? Promise.resolve({ state: Notification.permission })
        : originalQuery.call(window.navigator.permissions, parameters)
    );
  }
}
"""

ACTIVE_INPUT_SCRIPT = """
() => {
  const el = document.activeElement;
  if (!el) return { editable: false, isPassword: false };
  const tag = (el.tagName || '').toUpperCase();
  const type = (el.getAttribute && (el.getAttribute('type') || '')).toLowerCase();
  const nonTextTypes = [
    'button', 'submit', 'reset', 'checkbox', 'radio',
    'file', 'image', 'hidden', 'range', 'color'
  ];
  const isTextInput = tag === 'INPUT' && !nonTextTypes.includes(type);
  const editable = isTextInput || tag === 'TEXTAREA' || Boolean(el.isContentEditable);
  return {
    editable: editable,
    isPassword: tag === 'INPUT' && type === 'password'
  };
}
"""


class FrameResult:
    def __init__(
        self,
        jpeg_bytes: bytes,
        width: int,
        height: int,
        input_focused: bool,
        input_password: bool,
    ) -> None:
        self.jpeg_bytes = jpeg_bytes
        self.width = width
        self.height = height
        self.input_focused = input_focused
        self.input_password = input_password


class BrowserSessionManager:
    """Manages a single persistent headless Chromium context with anti-bot stealth and dynamic viewport."""

    def __init__(self) -> None:
        self._playwright: Optional[Playwright] = None
        self._context: Optional[BrowserContext] = None
        self._page: Optional[Page] = None
        self._lock = asyncio.Lock()
        self._init_task: Optional[asyncio.Task] = None
        self._viewport_width = DEFAULT_VIEWPORT_WIDTH
        self._viewport_height = DEFAULT_VIEWPORT_HEIGHT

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
            viewport={"width": self._viewport_width, "height": self._viewport_height},
            device_scale_factor=1.5,
            is_mobile=True,
            has_touch=True,
            user_agent=MOBILE_USER_AGENT,
            locale="en-US",
            timezone_id=BROWSER_TIMEZONE,
            ignore_https_errors=False,
            extra_http_headers={
                "Accept-Language": "en-US,en;q=0.9",
                "Sec-CH-UA": '"Chromium";v="130", "Google Chrome";v="130", "Not?A_Brand";v="99"',
                "Sec-CH-UA-Mobile": "?1",
                "Sec-CH-UA-Platform": '"Android"',
            },
            ignore_default_args=["--enable-automation"],
            args=[
                "--no-sandbox",
                "--disable-setuid-sandbox",
                "--disable-dev-shm-usage",
                "--disable-blink-features=AutomationControlled",
                "--disable-infobars",
                "--mute-audio",
                "--no-first-run",
                "--autoplay-policy=user-gesture-required",
                "--renderer-process-limit=2",
            ],
        )
        await self._context.add_init_script(STEALTH_INIT_SCRIPT)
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
        if route.request.resource_type in BLOCKED_RESOURCE_TYPES:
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
                await self._page.set_viewport_size(
                    {"width": self._viewport_width, "height": self._viewport_height}
                )
                try:
                    await self._page.goto(HOME_URL, wait_until="domcontentloaded")
                except PlaywrightTimeoutError:
                    pass
        return self._page

    async def _apply_viewport_unlocked(
        self, page: Page, w: Optional[int], h: Optional[int]
    ) -> None:
        if w is None or h is None:
            return
        clamped_w = max(MIN_VIEWPORT_WIDTH, min(MAX_VIEWPORT_WIDTH, w))
        clamped_h = max(MIN_VIEWPORT_HEIGHT, min(MAX_VIEWPORT_HEIGHT, h))
        if clamped_w != self._viewport_width or clamped_h != self._viewport_height:
            self._viewport_width = clamped_w
            self._viewport_height = clamped_h
            await page.set_viewport_size({"width": clamped_w, "height": clamped_h})
            await asyncio.sleep(0.15)

    async def _inspect_input_state_unlocked(self, page: Page) -> Tuple[bool, bool]:
        try:
            info = await page.evaluate(ACTIVE_INPUT_SCRIPT)
            if isinstance(info, dict):
                return bool(info.get("editable", False)), bool(info.get("isPassword", False))
        except Exception:
            pass
        return False, False

    async def _capture_unlocked(self, page: Page, quality: int) -> FrameResult:
        clamped_quality = max(15, min(95, quality))
        jpeg_bytes = await page.screenshot(
            type="jpeg",
            quality=clamped_quality,
            full_page=False,
            animations="disabled",
        )
        editable, is_password = await self._inspect_input_state_unlocked(page)
        return FrameResult(
            jpeg_bytes=jpeg_bytes,
            width=self._viewport_width,
            height=self._viewport_height,
            input_focused=editable,
            input_password=is_password,
        )

    async def capture_frame(
        self,
        quality: int = 65,
        w: Optional[int] = None,
        h: Optional[int] = None,
    ) -> FrameResult:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            await self._apply_viewport_unlocked(page, w, h)
            return await self._capture_unlocked(page, quality)

    async def resize(self, w: int, h: int, quality: int = 65) -> FrameResult:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            await self._apply_viewport_unlocked(page, w, h)
            return await self._capture_unlocked(page, quality)

    async def tap(self, x: int, y: int, quality: int = 65) -> FrameResult:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            clamped_x = max(0, min(self._viewport_width - 1, x))
            clamped_y = max(0, min(self._viewport_height - 1, y))
            # Human-like move + brief press avoids instant-teleport bot detection and focuses inputs reliably.
            await page.mouse.move(clamped_x, clamped_y, steps=random.randint(3, 6))
            await page.mouse.down()
            await asyncio.sleep(random.uniform(0.04, 0.08))
            await page.mouse.up()
            await asyncio.sleep(0.45)
            page = await self._ensure_page_unlocked()
            return await self._capture_unlocked(page, quality)

    async def scroll(self, dy: int, quality: int = 65) -> FrameResult:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            clamped_dy = max(-3000, min(3000, dy))
            await page.mouse.move(self._viewport_width // 2, self._viewport_height // 2)
            # Split scroll into 2 smooth increments for natural feed behavior.
            half = clamped_dy // 2
            await page.mouse.wheel(0, half)
            await asyncio.sleep(0.08)
            await page.mouse.wheel(0, clamped_dy - half)
            await asyncio.sleep(0.28)
            return await self._capture_unlocked(page, quality)

    async def type_text(
        self,
        text: str,
        enter: bool = False,
        clear: bool = False,
        quality: int = 65,
    ) -> FrameResult:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            if clear:
                await page.keyboard.press("Control+A")
                await page.keyboard.press("Backspace")
                await asyncio.sleep(0.05)

            if text:
                # Use real key events for ASCII so React/Meta controlled inputs always update state.
                if all(32 <= ord(ch) <= 126 for ch in text):
                    await page.keyboard.type(text, delay=32)
                else:
                    await page.keyboard.insert_text(text)

            if enter:
                await asyncio.sleep(0.08)
                await page.keyboard.press("Enter")

            await asyncio.sleep(0.45)
            page = await self._ensure_page_unlocked()
            return await self._capture_unlocked(page, quality)

    async def press_key(
        self,
        key: Literal["Backspace", "Enter", "Tab", "Escape", "ClearAll"],
        quality: int = 65,
    ) -> FrameResult:
        async with self._lock:
            page = await self._ensure_page_unlocked()
            if key == "ClearAll":
                await page.keyboard.press("Control+A")
                await page.keyboard.press("Backspace")
            else:
                await page.keyboard.press(key)
            await asyncio.sleep(0.3)
            page = await self._ensure_page_unlocked()
            return await self._capture_unlocked(page, quality)

    async def navigate(
        self,
        action: Literal["back", "forward", "reload", "home"],
        quality: int = 65,
    ) -> FrameResult:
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


app = FastAPI(title="TabFace Cloud Browser", version="1.1.0", lifespan=lifespan)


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


def _jpeg_response(result: FrameResult) -> Response:
    return Response(
        content=result.jpeg_bytes,
        media_type="image/jpeg",
        headers={
            "Cache-Control": "no-store, no-cache, must-revalidate, max-age=0",
            "Pragma": "no-cache",
            "X-Viewport-Width": str(result.width),
            "X-Viewport-Height": str(result.height),
            "X-Input-Focused": "true" if result.input_focused else "false",
            "X-Input-Password": "true" if result.input_password else "false",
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
        "viewport": {
            "width": session_manager._viewport_width,
            "height": session_manager._viewport_height,
        },
    }


@app.get("/frame")
async def get_frame(
    quality: int = Query(default=65, ge=15, le=95),
    w: Optional[int] = Query(default=None, ge=MIN_VIEWPORT_WIDTH, le=MAX_VIEWPORT_WIDTH),
    h: Optional[int] = Query(default=None, ge=MIN_VIEWPORT_HEIGHT, le=MAX_VIEWPORT_HEIGHT),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.capture_frame(quality=quality, w=w, h=h)
    return _jpeg_response(result)


@app.post("/resize")
async def post_resize(
    w: int = Query(..., ge=MIN_VIEWPORT_WIDTH, le=MAX_VIEWPORT_WIDTH),
    h: int = Query(..., ge=MIN_VIEWPORT_HEIGHT, le=MAX_VIEWPORT_HEIGHT),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.resize(w=w, h=h, quality=quality)
    return _jpeg_response(result)


@app.post("/tap")
async def post_tap(
    x: int = Query(..., ge=0, le=MAX_VIEWPORT_WIDTH),
    y: int = Query(..., ge=0, le=MAX_VIEWPORT_HEIGHT),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.tap(x=x, y=y, quality=quality)
    return _jpeg_response(result)


@app.post("/scroll")
async def post_scroll(
    dy: int = Query(..., ge=-3000, le=3000),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.scroll(dy=dy, quality=quality)
    return _jpeg_response(result)


@app.post("/type")
async def post_type(
    text: str = Query(default=""),
    enter: bool = Query(default=False),
    clear: bool = Query(default=False),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.type_text(text=text, enter=enter, clear=clear, quality=quality)
    return _jpeg_response(result)


@app.post("/key")
async def post_key(
    key: Literal["Backspace", "Enter", "Tab", "Escape", "ClearAll"] = Query(...),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.press_key(key=key, quality=quality)
    return _jpeg_response(result)


@app.post("/nav")
async def post_nav(
    action: Literal["back", "forward", "reload", "home"] = Query(...),
    quality: int = Query(default=65, ge=15, le=95),
    _auth: None = Depends(verify_app_token),
) -> Response:
    result = await session_manager.navigate(action=action, quality=quality)
    return _jpeg_response(result)
