"""Exercise the packaged Wave Cove web client locally with two real browser sessions.

Requires Python 3.10+, Playwright for Python, Java 21+, and Edge or Chromium.
Build the server jar first. Use --screenshots DIR to save the verified screens.
"""

import argparse
import base64
from contextlib import contextmanager
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import tempfile
import time
from urllib.parse import urlsplit

from playwright.sync_api import Page, expect, sync_playwright


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_JAR = ROOT / "server" / "target" / "server-1.0.0.jar"


def java_launcher():
    executable = "java.exe" if os.name == "nt" else "java"
    roots = []
    if os.environ.get("LOCALAPPDATA"):
        cache = Path(os.environ["LOCALAPPDATA"]) / "WaveCove" / "build-tools"
        roots.extend(sorted(cache.glob("jdk-21*"), reverse=True))
    if os.environ.get("JAVA_HOME"):
        roots.append(Path(os.environ["JAVA_HOME"]))
    for root in roots:
        candidate = root / "bin" / executable
        if candidate.is_file():
            return str(candidate)
    path = shutil.which(executable)
    if path:
        return path
    raise RuntimeError("Java 21 não encontrado. Configure JAVA_HOME ou execute o bootstrap do projeto.")


@contextmanager
def local_server(jar):
    if not jar.is_file():
        raise FileNotFoundError(f"Empacote o servidor antes de testar. JAR esperado em {jar}")
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as port_reservation:
        port_reservation.bind(("127.0.0.1", 0))
        port = port_reservation.getsockname()[1]
    with tempfile.TemporaryDirectory(prefix="wavecove-web-") as scratch:
        directory = Path(scratch)
        env = dict(os.environ)
        for name in ("DATABASE_URL", "RENDER", "TURN_KEY_ID", "TURN_API_TOKEN"):
            env.pop(name, None)
        env.update(PORT=str(port), WAVECOVE_BIND_ADDRESS="127.0.0.1",
                   WAVECOVE_ACCOUNT_FILE=str(directory / "accounts"))
        log_path = directory / "server.log"
        with log_path.open("wb") as log:
            process = subprocess.Popen([java_launcher(), "-Dfile.encoding=UTF-8", "-jar", str(jar.resolve())],
                                       cwd=directory, env=env, stdout=log, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 90
                while time.monotonic() < deadline:
                    output = log_path.read_text(encoding="utf-8", errors="replace")
                    if process.poll() is not None:
                        raise RuntimeError(f"O servidor de teste encerrou na inicialização.\n{output[-3000:]}")
                    if f"Listening on http://127.0.0.1:{port}/" in output:
                        break
                    time.sleep(.2)
                else:
                    raise RuntimeError("O servidor de teste não confirmou a inicialização em 90 segundos.")
                yield f"http://127.0.0.1:{port}"
            finally:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=10)


def launch_browser(engine, explicit_path):
    options = {"headless": True, "args": ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream",
                                         "--autoplay-policy=no-user-gesture-required"]}
    if explicit_path:
        return engine.launch(executable_path=str(explicit_path.resolve()), **options)
    for env_var in ("PROGRAMFILES(X86)", "PROGRAMFILES", "LOCALAPPDATA"):
        base = os.getenv(env_var)
        if base:
            edge = Path(base) / "Microsoft" / "Edge" / "Application" / "msedge.exe"
            if edge.is_file():
                return engine.launch(executable_path=str(edge), **options)
    return engine.launch(**options)


def account(page, user, password, *, register=False):
    page.locator("#register-tab" if register else "#login-tab").click()
    page.locator("#auth-username").fill(user)
    page.locator("#auth-password").fill(password)
    with page.expect_response(lambda response: urlsplit(response.url).path == "/accounts/" + ("register" if register else "login")) as auth:
        page.locator("#auth-submit").click()
    expect(page.locator("#connection-status")).to_have_text("Conectado", timeout=45000)
    expect(page.locator("#self-name")).to_have_text("@" + user)
    return auth.value.json()["token"]


def group_button(page, name):
    return page.locator("#group-list").get_by_role("button", name=name, exact=True)


def portrait(page, warm):
    data = page.evaluate("""warm => {
      const c = document.createElement('canvas');
      c.width = c.height = 96;
      const g = c.getContext('2d');
      function rect(x,y,w,h,color) { g.fillStyle=color; g.fillRect(x*4,y*4,w*4,h*4); }
      const skin = warm ? '#a96e50' : '#dfac8c', light = warm ? '#d39871' : '#f5c6a2';
      const hair = warm ? '#30232d' : '#5c3e30';
      rect(0,0,24,24,warm ? '#997a53' : '#68878a');
      rect(0,14,24,10,warm ? '#ba8c68' : '#88a5a4');
      rect(5,5,14,14,hair); rect(7,3,10,3,hair); rect(6,8,12,9,skin);
      rect(7,8,10,7,light); rect(7,6,9,3,hair); rect(6,7,3,4,hair);
      rect(7,11,2,1,hair); rect(14,11,2,1,hair); rect(11,13,2,1,skin);
      rect(9,15,5,1,'#955f52'); rect(9,17,6,4,skin);
      rect(5,20,14,4,warm ? '#425e55' : '#495982');
      rect(3,22,18,2,warm ? '#425e55' : '#495982');
      if(warm) { rect(4,8,2,10,hair); rect(18,9,2,10,hair); }
      return c.toDataURL('image/png').split(',')[1];
    }""", warm)
    return base64.b64decode(data)


def send_channel(page, text):
    page.locator("#message-input").fill(text)
    page.locator("#send-button").click()
    expect(page.locator("#messages .own").get_by_text(text, exact=True)).to_be_visible()
    expect(page.locator("#message-input")).to_have_value("")


def no_horizontal_overflow(page):
    width, scroll = page.evaluate("() => [innerWidth, document.documentElement.scrollWidth]")
    assert scroll <= width + 1, f"A página tem {scroll}px para uma janela de {width}px."


def visible_drawer(page, identifier):
    drawer = page.locator(identifier)
    if not drawer.evaluate("(details) => details.open"):
        drawer.locator(":scope > summary").click()


def capture(page, directory, name):
    if directory:
        directory.mkdir(parents=True, exist_ok=True)
        page.evaluate("() => document.fonts.ready")
        page.screenshot(path=str(directory / name), full_page=True, animations="disabled")


def check_harbor_scene(page, mode):
    """Check the painted dusk/dawn scene, including the striped tower, against HarborBackdrop.java."""
    expect(page.locator("#auth-view")).to_have_attribute("data-mode", mode)
    expect(page.locator("#login-tab" if mode == "login" else "#register-tab")).to_have_attribute("aria-selected", "true")
    expect(page.locator("#registration-harbor")).to_be_visible()
    sky, sun = (0x23334D, 0xF2CE9B) if mode == "login" else (0x608D9B, 0xFFF0BF)
    page.wait_for_function("""([sky, sun]) => {
        const canvas = document.querySelector("#registration-harbor");
        const ctx = canvas.getContext("2d");
        const rgb = (pixels, i) => (pixels[i] << 16) | (pixels[i + 1] << 8) | pixels[i + 2];
        if (!canvas.clientHeight || rgb(ctx.getImageData(0, 0, 1, 1).data, 0) !== sky) return false;
        // The sun and the lighthouse occupy the right half of the headland.
        const x = Math.floor(canvas.width / 2);
        const pixels = ctx.getImageData(x, 0, canvas.width - x, Math.ceil(canvas.height * .60)).data;
        let sunlight = false, brick = false, wall = false;
        for (let i = 0; i < pixels.length; i += 4) {
            const color = rgb(pixels, i);
            sunlight ||= color === sun;
            brick ||= color === 0xB65E50;
            wall ||= color === 0xE6D4BA;
            if (sunlight && brick && wall) return true;
        }
        return false;
    }""", arg=[sky, sun], timeout=6000)
    no_horizontal_overflow(page)


def expect_harbor_moving(page):
    harbor = page.locator("#registration-harbor")
    # Two successive changes distinguish continuous motion from a single layout redraw.
    for _ in range(2):
        page.wait_for_function(
            "first => document.querySelector('#registration-harbor').toDataURL() !== first",
            arg=harbor.evaluate("canvas => canvas.toDataURL()"), timeout=6000)


def expect_harbor_still(page):
    harbor = page.locator("#registration-harbor")
    # Let media, dialog and resize notifications settle before sampling several normal frame intervals.
    page.evaluate("() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
    still = harbor.evaluate("canvas => canvas.toDataURL()")
    page.wait_for_timeout(400)
    assert still == harbor.evaluate("canvas => canvas.toDataURL()"), "O porto continuou animado enquanto deveria estar pausado."


def check_access_flow(page, url, screenshots, *, mobile):
    waterfall_requests = []
    health_requests = []

    def track(request):
        if urlsplit(request.url).path in ("/waterfall.png", "/waterfall-atlas.png"):
            waterfall_requests.append(urlsplit(request.url).path)
        if urlsplit(request.url).path == "/health":
            health_requests.append(request.url)

    page.on("request", track)
    try:
        page.bring_to_front()
        page.goto(url, wait_until="load")
        expect(page.locator("#auth-submit")).to_be_enabled()
        suffix = "-mobile" if mobile else ""
        for mode, filename in (("login", "web-entrada"), ("register", "web-cadastro-amanhecer")):
            if mode == "register":
                page.locator("#register-tab").click()
            check_harbor_scene(page, mode)
            access = page.locator("#auth-view")
            for text in ("servidor", "convite", url):
                expect(access).not_to_contain_text(text, ignore_case=True)
            expect(access.locator("input:not([type=hidden])")).to_have_count(2)
            page.emulate_media(reduced_motion="no-preference")
            expect_harbor_moving(page)
            page.emulate_media(reduced_motion="reduce")
            expect_harbor_still(page)
            capture(page, screenshots, filename + suffix + ".png")
        page.locator("#login-tab").click()
        check_harbor_scene(page, "login")
        expect(page.locator("#auth-password")).to_have_attribute("autocomplete", "current-password")
        assert not waterfall_requests, f"O acesso carregou a arte da cachoeira: {waterfall_requests}"
        assert not health_requests, "As telas de acesso consultaram o diagnóstico de conexão."
    finally:
        page.remove_listener("request", track)
        page.emulate_media(reduced_motion="no-preference")
    # Anonymous chat replaces the login screen and releases its animation.
    expect_harbor_moving(page)
    page.locator("#open-secret-room").click()
    expect(page.locator("#secret-room")).to_be_visible()
    expect(page.locator("#room-join")).to_be_visible()
    expect(page.locator("#auth-view")).to_be_hidden()
    expect(page.locator("dialog[open]")).to_have_count(0)
    expect_harbor_still(page)
    page.locator("#room-close").click()
    expect(page.locator("#secret-room")).to_have_count(0)
    check_harbor_scene(page, "login")
    expect_harbor_moving(page)


def bind_checks(context, url, errors):
    base = urlsplit(url)

    def allow_local(route):
        target = urlsplit(route.request.url)
        if target.scheme == base.scheme and target.netloc == base.netloc:
            route.continue_()
        else:
            errors.append(f"Requisição fora do servidor local: {target.hostname}")
            route.abort()

    def watch(page: Page):
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.on("response", lambda response: errors.append(f"HTTP {response.status} em {urlsplit(response.url).path}")
                if response.status >= 400 else None)
        page.on("requestfailed", lambda req: errors.append(f"{req.failure} em {urlsplit(req.url).path}")
                if req.failure not in ("net::ERR_ABORTED", "NS_BINDING_ABORTED") else None)
        page.on("websocket", lambda ws: errors.append("WebSocket fora do servidor local.")
                if urlsplit(ws.url).netloc != base.netloc else None)

    context.route("**/*", allow_local)
    context.on("page", watch)


def check_collective_screen(browser, url, a, b, errors, screenshots):
    def select_channel(page, label):
        visible_drawer(page, "#channel-drawer")
        page.locator("#channels").get_by_role("button", name=label, exact=True).click()

    def share_screen(page):
        page.get_by_role("button", name="Compartilhar tela", exact=True).click()
        dialog = page.get_by_role("dialog", name="Compartilhar tela na chamada do grupo")
        expect(dialog).to_contain_text("inclusive quem entrar depois")
        dialog.get_by_role("button", name="Escolher tela", exact=True).click()
        expect(page.locator(".conference-audience")).to_be_visible()

    def video_received(page, owner):
        selector = f'.conference-screens figure[data-owner="{owner}"] video'
        expect(page.locator(selector)).to_be_visible()
        page.wait_for_function("""selector => {
          const video = document.querySelector(selector);
          return video?.videoWidth > 0 && video.getVideoPlaybackQuality().totalVideoFrames > 1;
        }""", arg=selector, timeout=25000)

    with browser.new_context(locale="pt-BR", permissions=["microphone"]) as third:
        bind_checks(third, url, errors)
        c = third.new_page()
        c.goto(url)
        account(c, "Lara", secrets.token_urlsafe(25), register=True)
        a.locator("#member-name").fill("Lara")
        a.locator("#member-form button").click()
        group_button(c, "Turma da trilha").click()
        a.locator("details.create-channel > summary").click()
        a.locator("#channel-name").fill("Encontro")
        a.locator("#channel-type").select_option("voice")
        a.locator("#channel-create").click()
        expect(a.locator("#channel-title")).to_have_text("Voz · Encontro")
        for page in (b, c):
            select_channel(page, "Voz · Encontro")
        for page in (a, b, c):
            expect(page.locator("#text-compose")).to_be_hidden()
            expect(page.locator(".conference-people li")).to_have_count(0)
            expect(page.locator("#group-members li")).to_have_text(["@Caio", "@Lara", "@Marina"])
            page.context.grant_permissions(["microphone"])
            # A deterministic display source replaces only the OS picker. The normal
            # WebRTC stack still negotiates, encrypts, transports and decodes the frames.
            page.evaluate("""() => {
              const setParameters = RTCRtpSender.prototype.setParameters;
              RTCRtpSender.prototype.setParameters = function (params) {
                if (this.track?.kind === 'video') window.displayPreference = params.degradationPreference;
                return setParameters.call(this, params);
              };
              Object.defineProperty(navigator.mediaDevices, 'getDisplayMedia', {value: async options => {
                window.displayOptions = options;
                window.refreshRates = [];
                const canvas = document.createElement('canvas');
                canvas.width = 240; canvas.height = 160;
                const ctx = canvas.getContext('2d');
                let count = 0;
                const paint = () => {
                  ctx.fillStyle = ++count % 2 ? 'green' : 'blue';
                  ctx.fillRect(0, 0, canvas.width, canvas.height);
                };
                paint();
                const stream = canvas.captureStream(12);
                const track = stream.getVideoTracks()[0];
                const apply = track.applyConstraints.bind(track);
                track.applyConstraints = async constraints => {
                  window.refreshRates.push(constraints.frameRate);
                  if (window.rejectRefresh) throw new DOMException('Unavailable', 'OverconstrainedError');
                  await apply(constraints);
                };
                const timer = setInterval(() => {
                  if (track.readyState === 'ended') clearInterval(timer);
                  else paint();
                }, 90);
                window.testDisplayTrack = track;
                return stream;
              }});
            }""")
        a.get_by_role("button", name="Entrar na chamada", exact=True).click()
        a.get_by_role("button", name="Compartilhar tela", exact=True).click()
        a.locator(".conference-confirm").get_by_role("button", name="Cancelar", exact=True).click()
        assert a.evaluate("!window.testDisplayTrack")
        share_screen(a)
        video_received(a, "Marina")
        assert a.evaluate("displayOptions.audio === false && displayOptions.video.frameRate.ideal === 30")
        assert a.evaluate("testDisplayTrack.contentHint === 'detail'")
        assert a.evaluate("refreshRates.length === 0")
        expect(a.locator(".conference-people li")).to_have_count(1)
        for page in (b, c):
            expect(page.locator(".conference-people li")).to_have_count(0)
            page.get_by_role("button", name="Entrar na chamada", exact=True).click()
            video_received(page, "Marina")
            name = "Caio" if page == b else "Lara"
            expect(a.locator(".conference-audience")).to_contain_text(f"@{name} entrou na chamada")
            expect(page.locator(".conference-audience")).to_have_count(0)
        # A new viewer starts a short refresh burst, even when the presenter joined alone.
        a.wait_for_function("() => refreshRates.some(rate => rate.min === 24)")
        assert a.evaluate("displayPreference === 'maintain-resolution'")
        a.wait_for_function("() => refreshRates.at(-1)?.ideal === 30 && !('min' in refreshRates.at(-1))", timeout=9000)
        # A browser that rejects the optional refresh must still send video and allow restarts.
        b.evaluate("window.rejectRefresh = true")
        share_screen(b)
        for page in (a, c):
            video_received(page, "Caio")
        b.get_by_role("button", name="Parar compartilhamento", exact=True).click()
        expect(b.locator(".conference-audience")).to_have_count(0)
        assert b.evaluate("testDisplayTrack.readyState === 'ended'")
        for page in (a, c):
            expect(page.get_by_label("Tela de @Caio")).to_have_count(0)
        share_screen(b)
        video_received(c, "Caio")
        assert b.evaluate("refreshRates.some(rate => rate.min === 24)")
        b.evaluate("() => { testDisplayTrack.stop(); testDisplayTrack.dispatchEvent(new Event('ended')); }")
        expect(c.get_by_label("Tela de @Caio")).to_have_count(0)
        a.get_by_role("button", name="Parar compartilhamento", exact=True).click()
        for page in (a, b):
            expect(page.locator(".conference-people li")).to_have_count(3)
            expect(page.locator(".conference-people img")).to_have_count(2)
            expect(page.locator(".conference-people [data-peer=Lara] .wave-avatar")).to_have_attribute("data-initials", "L")
            expect(page.locator(".conference-screens figure")).to_have_count(0)
            no_horizontal_overflow(page)
            capture(page, screenshots, "web-chamada.png" if page == a else "web-chamada-mobile.png")
        share_screen(a)
        video_received(c, "Marina")
        for page in (b, c):
            page.get_by_role("button", name="Sair da chamada", exact=True).click()
            expect(page.get_by_label("Tela de @Marina")).to_have_count(0)
        expect(a.locator(".conference-people li")).to_have_count(1)
        video_received(a, "Marina")
        assert a.evaluate("testDisplayTrack.readyState === 'live'")
        # Verify continuing solo playback through the server's three-second rejoin interval.
        solo = a.locator('.conference-screens figure[data-owner="Marina"] video')
        before = solo.evaluate("video => video.currentTime")
        a.wait_for_function("""before => document.querySelector('.conference-screens video').currentTime > before + 3.2""",
                            arg=before)
        b.get_by_role("button", name="Entrar na chamada", exact=True).click()
        video_received(b, "Marina")
        select_channel(a, "# trilhas")
        expect(b.get_by_label("Tela de @Marina")).to_have_count(0)
        assert a.evaluate("testDisplayTrack.readyState === 'ended'")
        b.get_by_role("button", name="Sair da chamada", exact=True).click()
        select_channel(b, "# trilhas")
        expect(a.locator("#text-compose")).to_be_visible()
        expect(a.get_by_role("button", name="Entrar na chamada", exact=True)).to_have_count(0)


def check_logout(browser, url):
    """Local sign-out is immediate. Delayed failures must not affect the next account."""
    page = browser.new_page()
    count = 0
    delayed = []

    def logout(route):
        nonlocal count
        count += 1
        if count in (1, 3, 5):
            route.abort("connectionfailed")
        elif count == 4:
            route.fulfill(status=503)
        elif count == 6:
            delayed.append(route)
        else:
            route.continue_()

    try:
        page.route("**/accounts/logout", logout)
        page.goto(url)
        password = secrets.token_urlsafe(25)
        account(page, "SaidaUm", password, register=True)
        with page.expect_response("**/accounts/logout") as confirmation:
            page.locator("#logout-button").click()
        assert confirmation.value.status == 204 and count == 2
        expect(page.locator("#auth-error")).to_be_empty()

        account(page, "SaidaDois", password, register=True)
        page.locator("#logout-button").click()
        expect(page.locator("#auth-submit")).to_be_enabled()
        expect(page.locator("#auth-username")).to_have_value("")
        expect(page.locator("#auth-password")).to_have_value("")
        expect(page.locator("#chat-view")).to_be_hidden()
        expect(page.locator("#auth-error")).to_contain_text("O servidor não confirmou o encerramento da sessão.")
        assert count == 4

        account(page, "SaidaTres", password, register=True)
        with page.expect_request(lambda request: urlsplit(request.url).path == "/accounts/logout" and count == 5):
            page.locator("#logout-button").click()
        account(page, "SaidaQuatro", password, register=True)
        assert count == 6 and len(delayed) == 1
        with page.expect_response("**/accounts/logout"):
            delayed.pop().fulfill(status=503)
        page.evaluate("() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
        expect(page.locator("#auth-error")).to_be_empty()
        expect(page.locator("#self-name")).to_have_text("@SaidaQuatro")
        with page.expect_response("**/accounts/logout") as last:
            page.locator("#logout-button").click()
        assert last.value.status == 204 and count == 7
    finally:
        page.close()


def exercise(browser, url, screenshots):
    first = browser.new_context(viewport={"width": 1320, "height": 830}, locale="pt-BR")
    second = browser.new_context(viewport={"width": 390, "height": 844}, locale="pt-BR", has_touch=True)
    errors = []
    try:
        for context in (first, second):
            bind_checks(context, url, errors)
        a, b = first.new_page(), second.new_page()
        a.set_viewport_size({"width": 1080, "height": 760})
        check_access_flow(a, url, screenshots, mobile=False)
        check_access_flow(b, url, screenshots, mobile=True)
        a.set_viewport_size({"width": 1320, "height": 830})
        password = secrets.token_urlsafe(25)
        for page, name in [(a, "Marina"), (b, "Caio")]:
            token = account(page, name, password, register=True)
            result = page.request.put(url + "/profile/avatar", data=portrait(page, name == "Marina"),
                                      headers={"Authorization": "Bearer " + token, "Content-Type": "image/png"})
            assert result.status == 204
        for page in (a, b):
            expect(page.locator("#group-members li")).to_have_count(1)
            expect(page.locator("#group-list button")).to_have_count(1)
            expect(page.locator("#channel-title")).to_have_text("#geral")
            expect(page.locator("#channel-voice")).to_be_hidden()
            expect(page.locator("#text-compose")).not_to_contain_text("Shift")
            expect(page.locator("#group-members").get_by_role("img", name="Online", exact=True)).to_be_visible()
        personal_note = "Anotação da Marina\nno espaço pessoal."
        a.locator("#message-input").fill("Anotação da Marina")
        a.locator("#message-input").press("Shift+Enter")
        a.locator("#message-input").press_sequentially("no espaço pessoal.")
        expect(a.locator("#message-input")).to_have_value(personal_note)
        a.locator("#message-input").press("Enter")
        expect(a.locator("#messages .own").get_by_text(personal_note, exact=True)).to_be_visible()
        expect(b.locator("#messages").get_by_text(personal_note, exact=True)).to_have_count(0)
        a.locator(".group-create > summary").click()
        a.locator("#group-name").fill("Turma da trilha")
        a.locator("#group-form button").click()
        expect(a.locator("#channel-context")).to_contain_text("Turma da trilha")
        expect(a.locator("#messages").get_by_text(personal_note, exact=True)).to_have_count(0)
        expect(b.locator("#group-list button")).to_have_count(1)
        a.locator("#member-name").fill("@Caio")
        a.locator("#member-form button").click()
        expect(a.locator("#group-members")).to_contain_text("@Caio")
        expect(b.locator("#group-list button")).to_have_count(2)
        # Caio is connected to his personal group. His presence is still visible to this group.
        expect(a.locator(".member-presence[data-user=Caio]")).to_have_attribute("aria-label", "Online", timeout=20000)
        group_button(b, "Turma da trilha").click()
        expect(b.locator("#channel-context")).to_contain_text("Turma da trilha")
        for page in (a, b):
            expect(group_button(page, "Turma da trilha")).to_have_attribute("aria-current", "page")
            expect(page.locator("#group-members li")).to_have_text(["@Caio", "@Marina"])
            expect(page.get_by_text("Online no canal")).to_have_count(0)
        expect(b.locator("#group-settings")).to_be_hidden()
        expect(b.locator("#channel-settings")).to_be_hidden()
        expect(b.locator("#group-members li", has_text="@Marina").locator("img")).to_have_count(1)
        # Simulate a late response that arrives despite cancellation after switching groups.
        personal = group_button(a, "Meu espaço")
        a.evaluate("""id => {
          const original = window.fetch;
          window.fetch = (url, options) => {
            if (url !== '/groups/' + id + '/presence') return original(url, options);
            window.fetch = original;
            return new Promise(resolve => { window.finishOldPresence = () => resolve(Response.json({online: []})); });
          };
        }""", personal.get_attribute("data-group"))
        personal.click()
        a.wait_for_function("typeof window.finishOldPresence === 'function'")
        group_button(a, "Turma da trilha").click()
        caio_presence = a.locator(".member-presence[data-user=Caio]")
        expect(caio_presence).to_have_attribute("aria-label", "Online")
        a.evaluate("async () => { finishOldPresence(); await new Promise(resolve => setTimeout(resolve, 0)); }")
        expect(caio_presence).to_have_attribute("aria-label", "Online")
        a.locator("#group-settings summary").click()
        long_name = "Turma da trilha que compartilha os mapas"
        a.locator("#group-new-name").fill(long_name)
        a.locator("#group-rename-form button").click()
        expect(group_button(b, long_name)).to_have_attribute("aria-current", "page")
        group_button(a, long_name).hover()
        expect(a.get_by_role("tooltip")).to_have_text(long_name)
        a.mouse.move(2, 2)
        group_button(a, long_name).focus()
        expect(a.get_by_role("tooltip")).to_have_text(long_name)
        group_button(a, long_name).press("Escape")
        expect(a.get_by_role("tooltip")).to_be_hidden()
        a.locator("#group-new-name").fill("Turma da trilha")
        a.locator("#group-rename-form button").click()
        expect(group_button(b, "Turma da trilha")).to_be_visible()
        source = ROOT / "server/src/main/resources/web/waterfall.png"
        a.locator("#group-photo-file").set_input_files(source)
        for page in (a, b):
            expect(group_button(page, "Turma da trilha").locator("img")).to_be_visible()
            assert group_button(page, "Turma da trilha").locator("img").evaluate("img => img.naturalWidth === 96")
        a.locator("#group-photo-remove").click()
        for page in (a, b):
            expect(group_button(page, "Turma da trilha").locator("img")).to_have_count(0)
        jpeg = a.evaluate("""async () => {
          const img = new Image(); img.src = '/waterfall.png'; await img.decode();
          const c = document.createElement('canvas'); c.width=192; c.height=144;
          c.getContext('2d').drawImage(img,0,0,192,144); return c.toDataURL('image/jpeg').split(',')[1];
        }""")
        a.locator("#group-photo-file").set_input_files({"name":"grupo.jpg", "mimeType":"image/jpeg", "buffer":base64.b64decode(jpeg)})
        expect(group_button(b, "Turma da trilha").locator("img")).to_be_visible()
        capture(a, screenshots, "web-configuracoes-grupo.png")
        a.locator("#group-settings summary").click()
        hello = "Alguém já passou pela trilha da cachoeira?"
        reply = "Passei ontem. A vista lá de cima vale a caminhada!"
        send_channel(a, hello)
        expect(b.locator("#messages").get_by_text(hello, exact=True)).to_be_visible()
        send_channel(b, reply)
        expect(a.locator("#messages").get_by_text(reply, exact=True)).to_be_visible()
        capture(a, screenshots, "web-geral.png")

        a.locator("details.create-channel > summary").click()
        a.locator("#channel-name").fill("percursos")
        a.locator("#channel-create").click()
        expect(a.locator("#channel-title")).to_have_text("#percursos")
        a.locator("#channel-settings summary").click()
        a.locator("#channel-new-name").fill("trilhas")
        a.locator("#channel-rename-form button").click()
        expect(a.locator("#channel-title")).to_have_text("#trilhas")
        capture(a, screenshots, "web-configuracoes-canal.png")
        a.locator("#channel-settings summary").click()
        expect(a.locator(".member-presence[data-user=Caio]")).to_have_attribute("aria-label", "Online", timeout=20000)
        expect(b.locator("#group-members li")).to_have_text(["@Caio", "@Marina"])
        restricted = "Podemos combinar a caminhada por aqui."
        send_channel(a, restricted)
        general_only = "Vou deixar o convite no canal de trilhas."
        send_channel(b, general_only)
        expect(b.locator("#messages").get_by_text(restricted, exact=True)).to_have_count(0)
        expect(a.locator("#messages").get_by_text(general_only, exact=True)).to_have_count(0)
        visible_drawer(b, "#channel-drawer")
        b.locator("#channels").get_by_role("button", name="# trilhas", exact=True).click()
        expect(b.locator("#channel-title")).to_have_text("#trilhas")
        plan = "Conheço um mirante perto da queda. Vamos no sábado?"
        send_channel(b, plan)
        expect(a.locator("#messages").get_by_text(plan, exact=True)).to_be_visible()
        saturday = "Combinado! Levo o mapa e encontro vocês no início da trilha."
        send_channel(a, saturday)
        expect(b.locator("#messages").get_by_text(saturday, exact=True)).to_be_visible()
        a.locator("#chat-secret-room").click()
        expect(a.locator("#chat-view")).to_be_hidden()
        expect(a.locator("#secret-room")).to_be_visible()
        expect(a.locator("dialog[open]")).to_have_count(0)
        a.locator("#room-close").click()
        expect(a.locator("#channel-title")).to_have_text("#trilhas")
        expect(a.locator("#messages").get_by_text(saturday, exact=True)).to_be_visible()
        if a.locator("details.create-channel").evaluate("(node) => node.open"):
            a.locator("details.create-channel > summary").click()
        no_horizontal_overflow(b)
        scene = a.locator("#conversation-scene")
        expect(scene).to_be_visible()
        frame = scene.evaluate("(canvas) => canvas.toDataURL()")
        a.wait_for_function("(first) => document.querySelector('#conversation-scene').toDataURL() !== first", arg=frame)
        capture(a, screenshots, "web-canal.png")
        capture(b, screenshots, "web-canal-mobile.png")
        check_collective_screen(browser, url, a, b, errors, screenshots)

        b.locator("#logout-button").click()
        expect(b.locator("#auth-view")).to_be_visible()
        expect(a.locator("#group-members")).to_contain_text("@Caio")
        expect(a.locator(".member-presence[data-user=Caio]")).to_have_attribute("aria-label", "Offline", timeout=20000)
        a.locator("#add-friend").click()
        expect(a.locator("#channel-workspace")).to_be_hidden()
        expect(a.locator("dialog[open]")).to_have_count(0)
        expect(a.locator(".dm-account-id")).to_have_text("Seu ID: @Marina")
        a.locator("#dm-peer").fill("@caio")
        a.locator(".dm-open-form button").click()
        expect(a.locator(".dm-person strong")).to_have_text("@Caio")
        a.locator(".dm-person").get_by_role("button", name="Adicionar", exact=True).click()
        a.locator(".dm-friends").get_by_role("button", name="@Caio", exact=True).click()
        private = "Caio, te mandei o ponto de encontro por aqui."
        a.locator("#dm-text").fill(private)
        a.locator("#dm-text").press("Enter")
        expect(a.locator(".dm-history").get_by_text(private, exact=True)).to_be_visible()
        cave = a.locator(".dm-feed canvas")
        expect(cave).to_have_attribute("data-scene", "cave")
        frame = cave.evaluate("(canvas) => canvas.toDataURL()")
        a.wait_for_function("(first) => document.querySelector('.dm-feed canvas').toDataURL() !== first", arg=frame)
        capture(a, screenshots, "web-caverna.png")
        a.emulate_media(reduced_motion="reduce")
        assert cave.evaluate("""async canvas => {
          await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
          const still = canvas.toDataURL();
          await new Promise(resolve => setTimeout(resolve, 240));
          return canvas.toDataURL() === still;
        }"""), "A caverna deve ficar estática com movimento reduzido."
        a.emulate_media(reduced_motion="no-preference")
        png = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aV5sAAAAASUVORK5CYII=")
        for once in (False, True):
            a.locator(".dm-file").set_input_files({"name": "foto.png", "mimeType": "image/png", "buffer": png})
            if once:
                a.locator(".dm-once").check()
            a.get_by_role("button", name="Enviar imagem", exact=True).click()
            expect(a.locator(".dm-selected-image")).to_be_hidden()
        account(b, "Caio", password)
        expect(b.locator("#channel-context")).to_contain_text("Grupo pessoal")
        expect(b.locator("#group-list button")).to_have_text(["Meu espaço", "Turma da trilha"])
        b.locator("#open-dms").click()
        b.locator('.dm-threads button[data-peer="Marina"]').click()
        expect(b.locator(".dm-history").get_by_text(private, exact=True)).to_be_visible()
        for name in ("Ver imagem", "Ver imagem", "Abrir imagem uma vez"):
            b.get_by_role("button", name=name, exact=True).click()
            if name == "Abrir imagem uma vez":
                expect(b.locator(".dm-once-warning")).to_contain_text("Se a conexão cair")
                expect(b.locator(".dm-image-viewer img")).to_have_count(0)
                b.locator(".dm-image-viewer").get_by_role("button", name="Cancelar").click()
                expect(b.locator(".dm-image-viewer")).to_have_count(0)
                b.get_by_role("button", name=name, exact=True).click()
                b.get_by_role("button", name="Confirmar abertura", exact=True).click()
            b.wait_for_function("() => document.querySelector('.dm-image-viewer img')?.naturalWidth === 1")
            b.get_by_role("button", name="Fechar imagem").click()
        expect(b.locator(".dm-history").get_by_text("Imagem já visualizada", exact=True)).to_be_visible()
        b.locator(".dm-close").click()
        b.locator("#open-dms").click()
        b.locator('.dm-threads button[data-peer="Marina"]').click()
        expect(b.locator(".dm-history").get_by_text("Imagem já visualizada", exact=True)).to_be_visible()
        expect(b.get_by_role("button", name="Abrir imagem uma vez")).to_have_count(0)
        no_horizontal_overflow(b)
        capture(b, screenshots, "web-caverna-mobile.png")
        answer = "Recebi! Até sábado."
        b.locator("#dm-text").fill(answer)
        b.locator(".dm-compose button[type=submit]").click()
        expect(b.locator(".dm-history").get_by_text(answer, exact=True)).to_be_visible()
        a.bring_to_front()
        expect(a.locator(".dm-history").get_by_text(answer, exact=True)).to_be_visible(timeout=25000)
        # A continuous stream must display committed text without a second history request.
        history_reads = []
        def observe_history(req):
            if req.method == "GET" and "/direct/messages/" in req.url:
                history_reads.append(req.method)
        for page in (a, b):
            page.on("request", observe_history)
        live = "Recebida sem consultar o histórico"
        b.locator("#dm-text").fill(live)
        b.locator("#dm-text").press("Enter")
        for page in (a, b):
            expect(page.locator(".dm-history").get_by_text(live, exact=True)).to_be_visible()
            page.remove_listener("request", observe_history)
        assert not history_reads, "O texto confirmado deve chegar pelo WebSocket"

        # Simulate a missed event. The subsequent cursor must recover both messages in order.
        a.evaluate("""() => {
          const original = window.WavecoveDirect;
          window.WavecoveDirect = {...original, changed() { window.WavecoveDirect = original; }};
        }""")
        for text in ("Evento perdido", "Logo depois"):
            b.locator("#dm-text").fill(text)
            b.locator("#dm-text").press("Enter")
            expect(b.locator(".dm-history").get_by_text(text, exact=True)).to_be_visible()
        expect(a.locator(".dm-history p").last).to_have_text("Logo depois")
        assert a.locator(".dm-history p").all_text_contents()[-2:] == ["Evento perdido", "Logo depois"]
        for page in (a, b):
            page.locator(".dm-close").click()
            expect(page.locator("#channel-workspace")).to_be_visible()
            expect(page.locator("#channel-title")).to_have_text("#trilhas" if page == a else "#geral")
            expect(page.locator("#messages").get_by_text(private, exact=True)).to_have_count(0)
            avatar_src = group_button(page, "Turma da trilha").locator("img").get_attribute("src")
            page.evaluate("""() => {
              const release = URL.revokeObjectURL.bind(URL);
              window.testReleasedPhotos = [];
              URL.revokeObjectURL = url => { window.testReleasedPhotos.push(url); release(url); };
            }""")
            page.locator("#logout-button").click()
            expect(page.locator("#auth-view")).to_be_visible()
            expect(page.locator("#messages li")).to_have_count(0)
            expect(page.locator(".wave-avatar")).to_have_count(0)
            assert page.evaluate("url => testReleasedPhotos.includes(url)", avatar_src)
        account(a, "Caio", password)
        expect(a.locator("#group-members li")).to_have_text(["@Caio"])
        expect(group_button(a, "Meu espaço")).to_have_attribute("aria-current", "page")
        a.locator("#logout-button").click()
        if errors:
            raise AssertionError("Falhas observadas no navegador:\n" + "\n".join(errors))
    finally:
        second.close()
        first.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--browser-executable", type=Path)
    parser.add_argument("--screenshots", type=Path)
    parser.add_argument("--desktop-jar", type=Path, help="Testar também salas anônimas com o cliente Windows.")
    options = parser.parse_args()
    expect.set_options(timeout=15000)
    with local_server(options.jar) as url, sync_playwright() as engine:
        browser = launch_browser(engine.chromium, options.browser_executable)
        try:
            exercise(browser, url, options.screenshots)
            check_logout(browser, url)
            if options.desktop_jar:
                from room_interop import exercise_interop
                exercise_interop(browser, url, options.desktop_jar, java_launcher())
                print("OK: salas sem conta criadas no navegador e no Windows, mensagens nos dois sentidos e encerramento.")
        finally:
            browser.close()
    print("OK: cadastro, login, grupos privados, membros por ID, canais de texto e voz, duas telas compartilhadas em uma chamada de três pessoas, DMs, imagens, logout e layout móvel.")


if __name__ == "__main__":
    main()
