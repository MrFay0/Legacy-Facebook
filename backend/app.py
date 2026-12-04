import os

# Disable Gradio's Node SSR proxy so it does not collide with Uvicorn on port 7860.
os.environ["GRADIO_SSR_MODE"] = "false"
# Store Playwright Chromium binary in writable /tmp directory on Hugging Face Spaces.
os.environ.setdefault("PLAYWRIGHT_BROWSERS_PATH", "/tmp/ms-playwright")

import gradio as gr
import spaces
import uvicorn

from main import app as fastapi_app


@spaces.GPU
def check_backend_status() -> str:
    return "TabFace Cloud Renderer is online."


with gr.Blocks(title="TabFace Cloud Renderer") as demo:
    gr.Markdown(
        "## TabFace Cloud Renderer\n"
        "Backend API is online. All browser endpoints (`/frame`, `/tap`, `/scroll`, `/type`, `/nav`) "
        "require the `X-App-Token` header matching `APP_SECRET`."
    )
    status_output = gr.Textbox(label="Status", value="Ready", interactive=False)
    ping_button = gr.Button("Check Status")
    ping_button.click(fn=check_backend_status, outputs=status_output)

app = gr.mount_gradio_app(fastapi_app, demo, path="/")

if __name__ == "__main__":
    port = int(os.environ.get("GRADIO_SERVER_PORT") or os.environ.get("PORT") or "7860")
    uvicorn.run(app, host="0.0.0.0", port=port, workers=1)
